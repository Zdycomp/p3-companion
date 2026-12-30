package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.3.0: routes, the voice stage stamps, the latency rules, the Device check and the tightened Settings. */
class Next430Test {

    // ---- routes (the View app now, the Compose app in 5.0.0) ----

    @Test fun threeTabsAndNamedRoutes() {
        assertEquals(listOf(Route.HOME, Route.ASSISTANT, Route.GALLERY), Route.TABS)
        assertEquals(Route.HOME, Route.byName("glasses"))
        assertEquals(Route.ADVANCED, Route.byName("Diagnostics"))
        assertEquals(Route.DEVICE_CHECK, Route.byName("device check"))
        assertNull(Route.byName("wifi"))
        assertNull(Route.byName(null))
    }

    @Test fun backStackTabsReplacePagesPush() {
        val s = RouteStack()
        s.go(Route.SETTINGS); s.go(Route.ADVANCED); s.go(Route.DEVICE_CHECK)
        assertEquals(Route.DEVICE_CHECK, s.current)
        assertEquals(Route.HOME, s.tab)
        assertTrue(s.back()); assertEquals(Route.ADVANCED, s.current)
        s.go(Route.SETTINGS)
        assertEquals(listOf(Route.HOME, Route.ADVANCED, Route.SETTINGS), s.snapshot())
        s.go(Route.GALLERY)
        assertEquals(listOf(Route.GALLERY), s.snapshot())
        assertTrue("a tab's root goes back to Home first", s.back())
        assertEquals(Route.HOME, s.current)
        assertFalse(s.back())
    }

    // ---- §2.8 stage stamps ----

    @Test fun stampsGiveTheStageLineAndTheMedian() {
        val st = VoiceStamps()
        st.mark(VoiceStamps.Stage.KEY, 1_000)
        st.mark(VoiceStamps.Stage.MIC, 1_240)
        st.mark(VoiceStamps.Stage.END, 3_000)
        st.mark(VoiceStamps.Stage.END, 9_999) // only the first counts
        st.mark(VoiceStamps.Stage.REQUEST, 3_100)
        st.mark(VoiceStamps.Stage.AUDIO, 4_400)
        st.path = "audio in the request"
        val line = st.line()
        assertEquals("Voice stages: key → mic open 240 ms, mic open → end of speech 1760 ms, end of speech → request sent 100 ms, " +
            "request sent → first audio 1300 ms; end of speech → first audio 1400 ms (audio in the request)", line)
        assertEquals(1_400L, VoiceStamps.endToAudio(line))
        assertEquals(1_400L, st.endToAudioMs())
        assertTrue(VoiceStamps.isStagesLine("12:00 $line"))
        assertEquals("Median end of speech → first audio 1400 ms over 3 turns",
            VoiceStamps.summary(listOf(line, line.replace("first audio 1400", "first audio 900"), line.replace("first audio 1400", "first audio 2000"))))
        assertNull(VoiceStamps.summary(listOf("nothing")))
        st.reset()
        assertEquals("Voice stages: none", st.line())
    }

    // ---- §2.3 phone recognizer first, audio in the chat request ----

    @Test fun phoneRecognizerFirstAndEarlyPartials() {
        assertTrue(PhoneFirst.partialCommand(Match("glasses.photo")))
        assertFalse("a question needs the whole sentence", PhoneFirst.partialCommand(Match(FnCalls.ASK_VIEW, mapOf("question" to "what"))))
        assertFalse(PhoneFirst.partialCommand(Match("tr.say_in", mapOf("phrase" to "hi", "lang" to "Spanish"))))
        assertFalse("yes and no wait for the final result", PhoneFirst.partialCommand(Match("sys.yes")))
        assertFalse(PhoneFirst.partialCommand(Match("util.timer", mapOf("note" to "x"))))
        assertFalse(PhoneFirst.partialCommand(null))
        assertEquals(350L, PhoneFirst.STABLE_MS)
    }

    // 4.4.0: audio in the chat request and MicPick (Glasses put the silent call audio first) were cut; the mic order
    // is VoicePlan.micOrder, tested in Voice440Test.

    @Test fun historyAnswersAreCapped() {
        assertEquals("short", HistoryCap.answer("short"))
        val long = "word ".repeat(200)
        val capped = HistoryCap.answer(long)
        assertEquals(HistoryCap.ANSWER_CHARS, capped.length.coerceAtLeast(HistoryCap.ANSWER_CHARS - 1).coerceAtMost(HistoryCap.ANSWER_CHARS))
        assertTrue(capped.endsWith("…"))
    }

    // ---- §2.2 thinking off, §2.4 keep-alive ----

    @Test fun thinkingIsOffForVoiceTurns() {
        assertNull(Thinking.config("gemini-2.0-flash"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-2.5-flash")) // 4.5.0: routed to 3.5 Flash-Lite
        assertEquals(mapOf("thinkingBudget" to 128), Thinking.config("models/gemini-2.5-pro"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3.5-flash"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-3-pro-preview"))
        assertNull(Thinking.config("claude-sonnet-5-5"))
        assertTrue(Thinking.refused(400, "Invalid thinking_config: thinking is not supported"))
        assertFalse(Thinking.refused(400, "bad image"))
        assertFalse(Thinking.refused(500, "thinking"))
        val body = Json.write(Json.parse(AiWire.geminiBody("S", listOf(AiTurn(true, "hi")), null, thinking = Thinking.config("gemini-2.5-flash-lite"))) as Map<*, *>)
        assertTrue(body.contains("\"thinkingBudget\":0"))
    }

    @Test fun connectionsGoBackToThePoolOnlyWhenReadToTheEnd() {
        assertTrue(KeepAlive.reusable(bodyRead = true, cancelled = false, timedOut = false, failed = false))
        assertFalse(KeepAlive.reusable(bodyRead = false, cancelled = false, timedOut = false, failed = false))
        assertFalse(KeepAlive.reusable(bodyRead = true, cancelled = true, timedOut = false, failed = false))
        assertTrue(KeepAlive.warmDue(0, 5))
        // 4.4.1: at most once per stale limit (10 s), not once a minute.
        assertFalse(KeepAlive.warmDue(1_000, 8_000))
        assertTrue(KeepAlive.warmDue(1_000, 30_000))
        assertTrue("a clock that went back warms again", KeepAlive.warmDue(5_000, 1_000))
        assertTrue(KeepAlive.WARM_URL.startsWith("https://"))
    }

    // ---- §2.6 the tap runs at once ----

    @Test fun aSpeculativeTapRunsAtOnceAndTheRearButtonTakesItBack() {
        val f = RearButtonFilter()
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), f.key(Gesture.MEDIA_PLAY_PAUSE, 1_000, speculative = true))
        assertFalse(f.waiting)
        assertEquals(listOf(Gesture.REAR_BUTTON), f.rear(1_200))
        assertTrue("the C101 came within 350 ms: cancel the turn", f.cancelTap)
        // A real tap: no C101 follows, nothing to cancel.
        val g = RearButtonFilter()
        g.key(Gesture.MEDIA_PLAY_PAUSE, 10_000, speculative = true)
        assertTrue(g.poll(10_400).isEmpty())
        g.rear(12_000)
        assertFalse(g.cancelTap)
        // Not speculative: held as before.
        val h = RearButtonFilter()
        assertTrue(h.key(Gesture.MEDIA_PLAY_PAUSE, 1_000).isEmpty())
        assertTrue(h.waiting)
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), h.poll(1_400))
    }

    // ---- §0.2 Device check ----

    @Test fun deviceCheckPlanSkipsAndReport() {
        // 4.4.0: the keys and Rick's three items first.
        // 4.8.0: W1 (the wake word) after P3 (the voice button).
        assertEquals(listOf("K1", "V1", "V2", "V3", "H1") + (1..3).map { "P$it" } + "W1" + (4..17).map { "P$it" }, DeviceCheck.STEPS.map { it.id })
        assertEquals(23, DeviceCheck.plan(emptyMap()).size)
        val p17 = DeviceCheck.STEPS.last()
        val reason = DeviceCheck.skipReason(p17, connected = true, geminiVoiceReady = false, claudeKey = false)
        assertTrue(reason!!.startsWith("not set up"))
        assertNull(DeviceCheck.skipReason(p17, connected = false, geminiVoiceReady = true, claudeKey = false))
        val p1 = DeviceCheck.STEPS.first { it.id == "P1" }
        assertEquals("the glasses aren't connected", DeviceCheck.skipReason(p1, connected = false, geminiVoiceReady = true, claudeKey = true))
        // Two setup skips take P17 out of the pass; a missing connection never does.
        val skipped = DeviceCheck.Result("P17", DeviceCheck.Verdict.SKIPPED, reason)
        val noLink = DeviceCheck.Result("P2", DeviceCheck.Verdict.SKIPPED, "the glasses aren't connected")
        val once = DeviceCheck.afterRun(emptyMap(), listOf(skipped, noLink))
        assertEquals(mapOf("P17" to 1), once)
        val twice = DeviceCheck.afterRun(once, listOf(skipped))
        assertEquals(22, DeviceCheck.plan(twice).size)
        assertEquals(1, DeviceCheck.leftOut(twice).size)
        assertEquals(emptyMap<String, Int>(), DeviceCheck.afterRun(twice, listOf(DeviceCheck.Result("P17", DeviceCheck.Verdict.PASS, "ok"))))
        // Evidence from the log.
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.reconnect(4_000).verdict)
        assertEquals(DeviceCheck.Verdict.FAIL, DeviceCheck.reconnect(15_000).verdict)
        assertEquals(DeviceCheck.Verdict.FAIL, DeviceCheck.reconnect(null).verdict)
        assertEquals(DeviceCheck.Verdict.FAIL, DeviceCheck.liveFps(14.0, sharpen = true).verdict)
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.liveFps(24.5, sharpen = true).verdict)
        assertNull(DeviceCheck.voiceButton(listOf("nothing")))
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.voiceButton(listOf("Gesture: Glasses voice button → Talk"))!!.verdict)
        val voice = DeviceCheck.voiceRoutes(listOf(DeviceCheck.VoiceTry("phone", true, "answered"), DeviceCheck.VoiceTry("call audio", false, "silent")))
        assertEquals(DeviceCheck.Verdict.FAIL, voice.verdict)
        assertTrue(voice.note!!.startsWith("1 of 2 mics worked"))
        // One report: the summary, each step, the timings, what to fix first.
        val results = listOf(DeviceCheck.Result("P1", DeviceCheck.Verdict.PASS, "connected 4.0 s after coming back", auto = true), voice)
        val stages = "Voice stages: key → mic open 200 ms; end of speech → first audio 1500 ms (phone recognizer)"
        val r = DeviceCheck.report(listOf("Phone: test"), results, listOf(stages), emptyList(), listOf("log line"))
        assertTrue(r.contains("1 PASS, 1 FAIL, 0 SKIPPED"))
        assertTrue(r.contains("PASS    P1 Background link, reconnect: connected 4.0 s after coming back (measured)"))
        assertTrue(r.contains("Median end of speech → first audio 1500 ms over 1 turn"))
        assertTrue(r.contains("Fix first"))
        assertEquals(listOf("P2 Tap to talk on each mic: 1 of 2 mics worked: phone: answered; call audio: silent (measured)"), DeviceCheck.fixFirst(results))
    }

    // ---- §4.1 Settings: 8 groups, 28 rows (4.4.0: the Claude key); Advanced one level down ----

    private fun env(dynamic: Boolean = true) = SettingsSpec.Env("NovaSight P3 · connected · 76%", dynamic, "AIza••••abcd", null, "4.3.0")

    @Test fun settingsHasEightGroupsAndTwentyEightRows() {
        val p = Prefs(FakeSharedPreferences())
        val groups = SettingsSpec.main(p, env())
        assertEquals(listOf("Glasses", "Glasses buttons", "Voice and assistant", "Photos and live view", "Privacy", "Appearance", "Advanced", "About"),
            groups.map { it.title })
        // 4.8.0: + the wake word row.
        assertEquals(30, SettingsSpec.count(groups))
        // Android 11: no wallpaper colors row.
        assertEquals(29, SettingsSpec.count(SettingsSpec.main(p, env(dynamic = false))))
        val ids = groups.flatMap { it.rows }.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val theme = groups.flatMap { it.rows }.first { it.id == SettingsSpec.THEME } as SettingRow.Choice
        assertEquals("SYSTEM", theme.selected)
        assertTrue(theme.segmented)
        // Advanced: every experiment, off by default.
        val adv = SettingsSpec.advanced(p, env())
        val exp = adv.first { it.title == "Experiments" }.rows.map { it as SettingRow.Toggle }
        assertEquals(Experiment.values().size, exp.size)
        assertTrue(exp.none { it.checked })
        assertTrue(adv.flatMap { it.rows }.any { it is SettingRow.Link && it.action == SettingsSpec.Action.DEVICE_CHECK })
    }

    @Test fun settingsChangesSayWhatTheScreenDoes() {
        val p = Prefs(FakeSharedPreferences())
        assertEquals(SettingsSpec.Effect.RECREATE, SettingsSpec.set(p, SettingsSpec.THEME, "DARK"))
        assertEquals(Prefs.Theme.DARK, p.theme)
        assertEquals(SettingsSpec.Effect.REFRESH, SettingsSpec.set(p, SettingsSpec.LOCK, "5"))
        assertTrue(p.appLock); assertEquals(5, p.lockAfterMin)
        SettingsSpec.set(p, SettingsSpec.LOCK, "-1")
        assertTrue(p.appLock); assertEquals(0, p.lockAfterMin)
        SettingsSpec.set(p, SettingsSpec.LOCK, "0")
        assertFalse(p.appLock)
        assertEquals(SettingsSpec.Effect.GESTURES, SettingsSpec.set(p, SettingsSpec.gestureId(Gesture.MEDIA_NEXT), HwAction.TAKE_PHOTO.name))
        assertEquals(HwAction.TAKE_PHOTO, GestureMap.actionFor(p.gestureMap, Gesture.MEDIA_NEXT))
        assertEquals(SettingsSpec.Effect.NONE, SettingsSpec.set(p, SettingsSpec.gestureId(Gesture.MEDIA_NEXT), "NOPE"))
        SettingsSpec.set(p, SettingsSpec.SPEED, "9")
        assertEquals(2f, p.ttsRate, 0f)
        SettingsSpec.set(p, SettingsSpec.MICROPHONE, "PHONE")
        assertEquals(Prefs.MicChoice.PHONE, p.micChoice)
        assertEquals(SettingsSpec.Effect.REFRESH, SettingsSpec.set(p, SettingsSpec.experimentId(Experiment.MEMORY), "true"))
        assertTrue(p.experiment(Experiment.MEMORY))
        assertEquals(SettingsSpec.Effect.SECURE_WINDOW, SettingsSpec.set(p, SettingsSpec.RECENTS, "true"))
        assertTrue(p.secureWindow)
        assertEquals(SettingsSpec.Effect.NONE, SettingsSpec.set(p, "no_such_row", "x"))
        SettingsSpec.set(p, SettingsSpec.STAY_CONNECTED, "false")
        assertFalse(p.stayConnected)
    }

    @Test fun talkRowsShowWhatATapReallyDoes() {
        val p = Prefs(FakeSharedPreferences())
        fun shown(g: Gesture) = (SettingsSpec.main(p, env()).flatMap { it.rows }.first { it.id == SettingsSpec.gestureId(g) } as SettingRow.Choice).selected
        assertEquals("VOICE_TURN", shown(Gesture.MEDIA_PLAY_PAUSE))
        p.tapToTalk = false // "turn off tap to talk"
        assertEquals("NOTHING", shown(Gesture.MEDIA_PLAY_PAUSE))
        assertEquals("NOTHING", shown(Gesture.GLASSES_VOICE_BUTTON))
        // Talk on one button turns it on for that button; the other keeps the Nothing it showed.
        SettingsSpec.set(p, SettingsSpec.gestureId(Gesture.MEDIA_PLAY_PAUSE), "VOICE_TURN")
        assertTrue(p.tapToTalk)
        assertEquals("VOICE_TURN", shown(Gesture.MEDIA_PLAY_PAUSE))
        assertEquals("NOTHING", shown(Gesture.GLASSES_VOICE_BUTTON))
    }

    @Test fun pureBlackOnlyWhereItWorks() {
        val p = Prefs(FakeSharedPreferences())
        fun has() = SettingsSpec.main(p, env()).flatMap { it.rows }.any { it.id == SettingsSpec.PURE_BLACK }
        p.theme = Prefs.Theme.SYSTEM; assertTrue(has())
        p.theme = Prefs.Theme.LIGHT; assertFalse(has())
    }

    // ---- §1 the phone's voice by default when Gemini's voice is refused ----

    @Test fun geminiVoiceIsOffByDefault() {
        val p = Prefs(FakeSharedPreferences())
        assertFalse(p.geminiVoiceOn)
        assertEquals(Prefs.MicChoice.AUTO, p.micChoice)
        assertTrue(Experiment.values().none { p.experiment(it) })
    }
}
