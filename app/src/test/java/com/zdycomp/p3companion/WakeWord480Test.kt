package com.zdycomp.p3companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.8.0: the glasses' wake word: C10A / C109 frames and answers, the switch, the wake routing, W1 and the safe list. */
class WakeWord480Test {

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun hexOf(b: ByteArray) = b.joinToString("") { "%02X".format(it) }

    /** A control frame from the glasses: [rid][FF×4][action][00 01][node][fmt][len LE2][data]. */
    private fun device(node: String, data: ByteArray, fmt: Int = Xk.FMT_BIN, action: Int = 0x8003, rid: Int = 0x0042): Xk.Frame {
        val p = ByteArray(17 + data.size)
        p[0] = rid.toByte(); p[1] = (rid shr 8).toByte()
        for (i in 2..5) p[i] = 0xFF.toByte()
        p[6] = action.toByte(); p[7] = (action shr 8).toByte()
        p[8] = 0; p[9] = 1
        node.toByteArray(Charsets.US_ASCII).copyInto(p, 10)
        p[14] = fmt.toByte(); p[15] = data.size.toByte(); p[16] = (data.size shr 8).toByte()
        data.copyInto(p, 17)
        // Through the parser, as the reader thread gets it.
        return Xk.Parser().feed(Xk.Frame(Xk.HEAD_CONTROL, 9, 0x8001, 0, p).encode()).single()
    }

    // ---------------- frames ----------------

    @Test fun c10aReadIsActionThreeWithNoData() {
        val f = WakeWord.readFrame(0x21, 0x0123)
        assertEquals(Xk.HEAD_CONTROL, f.head)
        assertEquals(0x0001, f.cmd)
        assertEquals("2301" + "FFFFFFFF" + "0300" + "0001" + "43313041" + "000000", hexOf(f.payload))
        // Round trip through the parser: same node, our id, action 3.
        val back = Xk.Parser().feed(f.encode()).single()
        assertEquals("C10A", back.node)
        assertEquals(0x0123, back.requestId)
        assertEquals(Xk.ACTION_EXECUTE, back.action)
    }

    @Test fun c109SetsWithOneByteInLensMoosHeader() {
        val on = WakeWord.setFrame(0x22, 0x0124, on = true)
        assertEquals("2401" + "FFFFFFFF" + "0300" + "0001" + "43313039" + "000100" + "01", hexOf(on.payload))
        val off = WakeWord.setFrame(0x23, 0x0125, on = false)
        assertEquals("000100" + "00", hexOf(off.payload.copyOfRange(14, 18)))
        // LensMoo writes [format 00][len LE2]: 00 01 00 for one byte, which is what our [len BE2][00] gives too.
        assertArrayEquals(hex("000100"), on.payload.copyOfRange(14, 17))
        assertArrayEquals(byteArrayOf(1), WakeWord.setData(true))
        assertArrayEquals(byteArrayOf(0), WakeWord.setData(false))
    }

    // ---------------- answers ----------------

    @Test fun c10aAnswerGivesTheSwitch() {
        assertEquals(true, WakeWord.state(device("C10A", byteArrayOf(1))))
        assertEquals(false, WakeWord.state(device("C10A", byteArrayOf(0))))
        // The echoed form (action 0x8064) reads the same.
        assertEquals(true, WakeWord.state(device("C10A", byteArrayOf(1), action = Xk.ACTION_REPLY)))
        assertNull(WakeWord.state(null))
        assertNull(WakeWord.state(device("C10A", byteArrayOf(2))))
        assertNull(WakeWord.state(device("C10A", ByteArray(0))))
        assertNull(WakeWord.state(device("C10A", byteArrayOf(4), fmt = Xk.FMT_ERRCODE)))
        assertNull(WakeWord.state(device("1003", byteArrayOf(1))))
        assertTrue(WakeWord.readLine(device("C10A", byteArrayOf(1)), "on connect").endsWith("on (on connect)"))
        assertTrue(WakeWord.readLine(null, "on connect").contains("no answer"))
        assertTrue(WakeWord.readLine(device("C10A", byteArrayOf(4), fmt = Xk.FMT_ERRCODE), "x").contains("refused"))
    }

    @Test fun c109AnswerZeroIsOk() {
        assertEquals(WakeWord.SetOutcome.OK, WakeWord.setOutcome(device("C109", byteArrayOf(0))))
        assertEquals(WakeWord.SetOutcome.OK, WakeWord.setOutcome(device("C109", byteArrayOf(0), fmt = Xk.FMT_ERRCODE)))
        assertEquals(WakeWord.SetOutcome.REFUSED, WakeWord.setOutcome(device("C109", byteArrayOf(4), fmt = Xk.FMT_ERRCODE)))
        assertEquals(WakeWord.SetOutcome.REFUSED, WakeWord.setOutcome(device("C109", byteArrayOf(1))))
        assertEquals(WakeWord.SetOutcome.NO_ANSWER, WakeWord.setOutcome(null))
    }

    @Test fun pushFormAnswerCompletesTheWaitingRead() {
        // The glasses answer C10A in the push form (0x8003, their own counter): it still completes our request by node.
        val f = device("C10A", byteArrayOf(1), action = 0x8003, rid = 0x0007)
        assertEquals(Xk.ReplyMatch.BY_NODE, Xk.matchReply(0x0123, f, null))
    }

    @Test fun glassesMicFramesParseWithoutTheSniffer() {
        val audio = byteArrayOf(2) + ByteArray(41) { if (it == 0) 0x28 else 0x11 }
        val f = Xk.Frame(Xk.HEAD_MIC, 3, Xk.CMD_MIC, 0x089B, audio).encode()
        val p = Xk.Parser()
        assertFalse(p.lenient)
        val got = p.feed(f).single()
        assertEquals(Xk.HEAD_MIC, got.head)
        assertArrayEquals(audio, got.payload)
        // Another head-1F cmd is still not a frame outside the sniffer.
        assertTrue(Xk.Parser().feed(Xk.Frame(Xk.HEAD_MIC, 3, 0x0001, 0, audio).encode()).isEmpty())
    }

    // ---------------- the switch: C109 only on the user's action ----------------

    private class FakeLink(var c10a: ByteArray? = byteArrayOf(1), var c109: ByteArray? = byteArrayOf(0)) {
        val sent = ArrayList<String>()
        val logs = ArrayList<String>()
        private val t = WakeWord480Test()
        val switch = WakeSwitch({ node, action, data, _ ->
            sent += "$node/$action/" + data.joinToString("") { "%02X".format(it) }
            when (node) {
                "C10A" -> c10a?.let { t.device("C10A", it) }
                "C109" -> c109?.let { t.device("C109", it) }
                else -> null
            }
        }, { logs += it })
    }

    @Test fun connectReadSendsOnlyC10A() {
        val l = FakeLink()
        assertEquals(true, l.switch.read("on connect"))
        assertEquals(listOf("C10A/3/"), l.sent)
        assertEquals(true, l.switch.state)
        assertTrue(l.logs.single().startsWith("Wake word on the glasses: on"))
        // A push from the glasses updates it and sends nothing.
        l.switch.pushed(byteArrayOf(0))
        assertEquals(false, l.switch.state)
        assertEquals(1, l.sent.size)
        assertTrue(l.sent.none { it.startsWith("C109") })
        l.switch.forget()
        assertNull(l.switch.state)
    }

    @Test fun noAnswerLeavesItUnknown() {
        val l = FakeLink(c10a = null)
        assertNull(l.switch.read("on connect"))
        assertNull(l.switch.state)
        assertTrue(l.logs.single().contains("no answer"))
    }

    @Test fun userToggleSendsC109ThenReadsBack() {
        val l = FakeLink(c10a = byteArrayOf(0))
        val line = l.switch.userSet(false)
        assertEquals(listOf("C109/3/00", "C10A/3/"), l.sent)
        assertEquals("Wake word on the glasses: off.", line)
        assertTrue(l.logs.first().contains("C109 00: OK"))
        l.c10a = byteArrayOf(1)
        assertEquals("Wake word on the glasses: on.", l.switch.userSet(true))
        assertEquals(listOf("C109/3/00", "C10A/3/", "C109/3/01", "C10A/3/"), l.sent)
        // Refused and still off.
        val r = FakeLink(c10a = byteArrayOf(0), c109 = byteArrayOf(4))
        assertTrue(r.switch.userSet(true).contains("refused"))
        // No answer to the read back.
        assertTrue(FakeLink(c10a = null).switch.userSet(true).contains("didn't say"))
    }

    @Test fun settingsRowNeverSendsAndOnlyItsChangeAsksTheScreenTo() {
        val fake = FakeSharedPreferences()
        val p = Prefs(fake)
        fun env(connected: Boolean, wake: Boolean?) = SettingsSpec.Env("NovaSight P3", true, null, null, "4.8.0", glassesConnected = connected, wakeWord = wake)
        fun row(e: SettingsSpec.Env) = SettingsSpec.main(p, e).first { it.title == "Glasses" }.rows.first { it.id == SettingsSpec.WAKE_WORD } as SettingRow.Toggle
        val off = row(env(false, null))
        assertEquals("Wake word on the glasses", off.title)
        assertFalse(off.enabled)
        assertFalse(off.checked)
        assertTrue(off.summary!!.startsWith("Connect the glasses"))
        val on = row(env(true, true))
        assertTrue(on.enabled && on.checked)
        assertTrue(on.summary!!.startsWith("On (read from the glasses)"))
        assertFalse(row(env(true, false)).checked)
        assertTrue(row(env(true, null)).summary!!.startsWith("Not known"))
        // Building the screen changes nothing; flipping the row saves nothing and asks the screen to send it.
        val before = fake.all
        assertEquals(SettingsSpec.Effect.WAKE_WORD, SettingsSpec.set(p, SettingsSpec.WAKE_WORD, "true"))
        assertEquals(SettingsSpec.Effect.WAKE_WORD, SettingsSpec.set(p, SettingsSpec.WAKE_WORD, "false"))
        assertEquals(before, fake.all)
        // No other row asks for it.
        val others = SettingsSpec.main(p, env(true, true)).flatMap { it.rows }.filter { it.id != SettingsSpec.WAKE_WORD }
        for (r in others) {
            val v = when (r) { is SettingRow.Toggle -> "true"; is SettingRow.Choice -> r.selected; is SettingRow.Slider -> r.value.toString(); else -> "" }
            assertFalse(r.id, SettingsSpec.set(Prefs(FakeSharedPreferences()), r.id, v) == SettingsSpec.Effect.WAKE_WORD)
        }
    }

    // ---------------- wake routing: one turn per wake, none during a turn ----------------

    @Test fun audioStartStartsOneTurn() {
        val w = WakeRouter(dedupeMs = 10_000)
        val first = w.on(WakeRouter.Source.AUDIO, "", 1_000, turnActive = false, switchState = true)
        assertTrue(first.note, first.start)
        assertTrue(first.note.contains("starting a voice turn"))
        // The same wake's next event (a C1xx push 200 ms later) doesn't start a second turn.
        val again = w.on(WakeRouter.Source.PUSH, "C10B 01", 1_200, turnActive = false, switchState = true)
        assertFalse(again.start)
        assertTrue(again.note.contains("same wake"))
        // A new wake after the window does.
        assertTrue(w.on(WakeRouter.Source.PUSH, "C10B 01", 12_000, turnActive = false, switchState = null).start)
    }

    @Test fun nothingStartsDuringATurn() {
        val w = WakeRouter()
        val d = w.on(WakeRouter.Source.AUDIO, "", 5_000, turnActive = true, switchState = true)
        assertFalse(d.start)
        assertTrue(d.note.contains("already running"))
        // ...and that didn't use up the wake: once the turn is over the next one starts.
        assertTrue(w.on(WakeRouter.Source.AUDIO, "", 5_100, turnActive = false, switchState = true).start)
    }

    @Test fun voiceButtonPathBlocksTheSecondTurn() {
        val w = WakeRouter()
        // 5760 = 1 ran the voice button's action (a turn) at 3,420 ms; its audio at 3,480 ms is the same wake.
        w.noteStarted(3_420)
        assertFalse(w.on(WakeRouter.Source.AUDIO, "", 3_480, turnActive = false, switchState = true).start)
    }

    @Test fun switchReadOffSkipsAudioAndPushes() {
        val w = WakeRouter()
        val d = w.on(WakeRouter.Source.AUDIO, "", 1_000, turnActive = false, switchState = false)
        assertFalse(d.start)
        assertTrue(d.note.contains("reads off"))
        assertFalse(w.on(WakeRouter.Source.PUSH, "C10B", 1_000, turnActive = false, switchState = false).start)
        // Unknown (no answer) still routes.
        assertTrue(w.on(WakeRouter.Source.PUSH, "C10B", 1_000, turnActive = false, switchState = null).start)
    }

    @Test fun wakeTestKeepsFramesOnlyWhileItRuns() {
        val w = WakeRouter()
        w.record("C10B push 01", 500)
        assertTrue(w.seen().isEmpty())
        w.startTest(1_000, 20_000)
        assertTrue(w.testing(1_000))
        w.record("5760 = 1 (the glasses' voice button)", 4_420)
        w.record("1F mic audio starts (42 B)", 4_480)
        w.record("too late", 21_001)
        assertEquals(listOf("+3.4 s 5760 = 1 (the glasses' voice button)", "+3.5 s 1F mic audio starts (42 B)"), w.seen())
        w.stopTest()
        assertFalse(w.testing(2_000))
        w.record("after stop", 2_000)
        assertEquals(2, w.seen().size)
        // A new test starts empty.
        w.startTest(30_000)
        assertTrue(w.seen().isEmpty())
    }

    // ---------------- Device check W1 ----------------

    @Test fun w1IsAStepWithATwentySecondWindow() {
        val w1 = DeviceCheck.STEPS.first { it.id == "W1" }
        assertEquals(DeviceCheck.Auto.WAKE, w1.auto)
        assertTrue(w1.glasses)
        // The guessed phrase is shown, never spoken (the phone's voice could wake the glasses).
        assertFalse(w1.prompt.contains(WakeWord.PHRASE_GUESS))
        assertEquals(20_000L, DeviceCheck.waitMs(DeviceCheck.Auto.WAKE, 120_000))
        assertFalse(DeviceCheck.lookedFor(DeviceCheck.Auto.WAKE) == "its evidence")
        assertEquals(DeviceCheck.STEPS.indexOfFirst { it.id == "P3" } + 1, DeviceCheck.STEPS.indexOfFirst { it.id == "W1" })
        assertEquals("P17", DeviceCheck.STEPS.last().id)
    }

    @Test fun w1PassesWhenTheWakeStartsATurn() {
        val lines = listOf(
            "12:00:01  Wake word: the glasses' mic audio (0x1F) starting by itself → starting a voice turn",
            "12:00:01  ${WakeWord.LOG_TURN} the glasses' mic audio (0x1F) starting by itself",
            "12:00:01  Voice: mics to try: glasses mic → phone mic; Gemini answers",
        )
        val r = DeviceCheck.wakeTest(lines, listOf("+3.5 s 1F mic audio starts (42 B)"), true)!!
        assertEquals(DeviceCheck.Verdict.PASS, r.verdict)
        assertTrue(r.auto)
        assertTrue(r.note!!, r.note!!.contains("from the glasses' mic audio (0x1F)"))
        assertTrue(r.note!!.contains("the switch reads on"))
        assertTrue(r.note!!.contains("+3.5 s 1F mic audio starts"))
        // Through 5760 = 1 (the voice button's action).
        val b = DeviceCheck.wakeTest(listOf("${WakeWord.LOG_MIC_STATE} (the voice button, or the wake word): the voice button's action runs",
            "Gesture: Glasses voice button → Talk", "Voice: mics to try: glasses mic"), emptyList(), null)!!
        assertEquals(DeviceCheck.Verdict.PASS, b.verdict)
        assertTrue(b.note!!.contains("5760 = 1"))
    }

    @Test fun w1WaitsThenFailsWithTheFramesSeen() {
        val seen = listOf("+2.1 s C10B push 01", "+2.2 s 2B 01 10 05 F0 60 00 00 (7 B)")
        assertNull(DeviceCheck.wakeTest(emptyList(), seen, true, final = false))
        val r = DeviceCheck.wakeTest(listOf("Wake word: a C1xx push C10B 01: a voice turn is already running, nothing started"), seen, true, final = true)!!
        assertEquals(DeviceCheck.Verdict.FAIL, r.verdict)
        assertTrue(r.note!!, r.note!!.contains("a wake event came but no turn started"))
        assertTrue(r.note!!.contains("frames seen: +2.1 s C10B push 01; +2.2 s 2B"))
        // Nothing at all, switch off: says so and where to turn it on.
        val none = DeviceCheck.wakeTest(emptyList(), emptyList(), false, final = true)!!
        assertEquals(DeviceCheck.Verdict.FAIL, none.verdict)
        assertTrue(none.note!!, none.note!!.contains("no voice turn from the glasses in 20 s"))
        assertTrue(none.note!!.contains("Settings › Glasses"))
        assertTrue(none.note!!.contains("no C1xx, 5760, 1F, 2B or other frame came from the glasses"))
        // A wake line with no turn after it isn't a PASS.
        val half = DeviceCheck.wakeTest(listOf("${WakeWord.LOG_TURN} a C1xx push"), emptyList(), null, final = true)!!
        assertEquals(DeviceCheck.Verdict.FAIL, half.verdict)
    }

    // ---------------- Full glasses test safe list, version ----------------

    @Test fun c10aIsASafeReadAndC109IsNever() {
        assertTrue(SafeNodes.allowed("C10A", SafeNodes.EXECUTE))
        assertFalse(SafeNodes.allowed("C10A", SafeNodes.WRITE, optedIn = true))
        for (act in 1..3) assertFalse("C109/$act", SafeNodes.allowed("C109", act, optedIn = true))
        assertTrue(FullStep.READS.prompt.contains("C10A"))
    }

    @Test fun versionAndWhatsNew() {
        assertEquals("4.8.0", WhatsNew.VERSION)
        assertEquals("4.8.0", WhatsNew.details.first().first)
        assertTrue(WhatsNew.headlines.any { "Wake word" in it })
        assertNotNull(WhatsNew.details.first().second.firstOrNull { "W1" in it })
    }
}
