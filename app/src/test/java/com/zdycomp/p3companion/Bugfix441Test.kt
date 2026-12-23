package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.4.1: one regression test per bug of the Dec 7, 2026 bug hunt that the JVM can reach, named by the report's number.
 * (EvidenceRegressionTest has the four that failed on 4.4.0 as written by the experimental physicist.)
 */
class Bugfix441Test {

    // ---------------- 1-6: the voice path ----------------

    @Test fun bug01_liveViewClose5710_02_isNotBusy() {
        // The glasses answer the app's close with 5710 = 02: after a close it changes nothing.
        assertEquals(XkGlasses.Preview.OFF, LivePreviewState.onPush(XkGlasses.Preview.OFF, 2))
        assertEquals(XkGlasses.Preview.OFF, LivePreviewState.onPush(XkGlasses.Preview.OFF, 1))
        // While live view is opening or open, the pushes still count.
        assertEquals(XkGlasses.Preview.BUSY, LivePreviewState.onPush(XkGlasses.Preview.OPENING, 2))
        assertEquals(XkGlasses.Preview.ON, LivePreviewState.onPush(XkGlasses.Preview.BUSY, 1))
    }

    @Test fun bug03_google429IsBusyNeverBilling() {
        fun body(limit: Int) = """{"error":{"code":429,"message":"You exceeded your current quota, please check your plan and billing details. """ +
            """For more information on this error, head to: https://ai.google.dev/gemini-api/docs/rate-limits.\n""" +
            """* Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: $limit\n""" +
            """Please retry in 33.6s.","status":"RESOURCE_EXHAUSTED"}}"""
        val msg = AiWire.errorMessage(AiProvider.GEMINI, 429, body(10))
        val detail = AiWire.errorDetail(body(10))
        assertFalse("the answer must not ask for billing after a 429: $msg", msg.contains("billing", ignoreCase = true))
        assertTrue(msg.contains("limit for now"))
        assertTrue("the quota part is kept for the check: $detail", detail!!.contains("limit: 10"))
        assertFalse(TtsBilling.isBilling(429, msg, detail))
        assertTrue(TtsBilling.isBusy(429, msg, detail))
        // Words alone never make a 429 billing; only a quota of 0 (the model isn't in the key's tier) does.
        assertFalse(TtsBilling.isBilling(429, "x", "RESOURCE_EXHAUSTED: billing is not enabled for this project"))
        val zero = AiWire.errorDetail(body(0))
        assertTrue(TtsBilling.isBilling(429, AiWire.errorMessage(AiProvider.GEMINI, 429, body(0)), zero))
        assertFalse(TtsBilling.isBusy(429, "x", zero))
        // A true billing refusal (403/400 with a billing reason) still locks.
        assertTrue(TtsBilling.isBilling(403, "x", "PERMISSION_DENIED: This model requires billing to be enabled"))
        // Busy pauses Gemini's voice for 15 s only.
        val failedAt = TtsBilling.busyFailedAt(100_000, 60_000)
        assertTrue(100_000 + TtsBilling.BUSY_PAUSE_MS - failedAt == 60_000L)
    }

    @Test fun bug04_glassesMicScoreRecovers() {
        val skip = VoiceChoice.SKIP_AT
        // Two failures a moment ago on this link: it rests.
        assertTrue(MicCooldown.coolingDown(skip, failedAt = 50_000, readySince = 10_000, now = 60_000))
        // After the rest, on the next connect, or after a restart (no failure in this run): tried again.
        assertFalse(MicCooldown.coolingDown(skip, 50_000, 10_000, 50_000 + MicCooldown.MS))
        assertFalse(MicCooldown.coolingDown(skip, 50_000, readySince = 55_000, now = 60_000))
        assertFalse(MicCooldown.coolingDown(skip, failedAt = 0, readySince = 10_000, now = 60_000))
        // One failure (-1) never rests.
        assertFalse(MicCooldown.coolingDown(-1, 50_000, 10_000, 60_000))
        fun decide(cooling: Boolean) = RoutePolicy.decide(RoutePolicy.Inputs(
            linked = true, useGlasses = true, linkAgeMs = 60_000, liveViewOn = false, photoTransfer = false, battery = 80, charging = false,
            noiseDb = null, scores = mapOf(MicRoute.GLASSES_SPP to skip, MicRoute.GLASSES_SCO to skip), sppUsable = true, session = false,
            streamWarm = false, sppCoolingDown = cooling))
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), decide(false).order)
        val resting = decide(true)
        assertEquals(listOf(MicRoute.PHONE), resting.order)
        assertEquals(MicCooldown.WHY, resting.why)
    }

    @Test fun bug05_headerGuardCountsFromUploadEndAndNeverCutsTheFirstRequest() {
        val g = KeepAlive.headerGuardMs(SttPlan.BUDGET_MS)
        assertTrue(g > 0)
        // Upload not finished: never.
        assertFalse(KeepAlive.hedgeNow(sentAt = -1, headersAt = -1, nowAt = 5_000, guardMs = g))
        // A slow connect and upload (1.2 s) doesn't count against the guard.
        assertFalse(KeepAlive.hedgeNow(sentAt = 1_200, headersAt = -1, nowAt = 1_200 + g - 1, guardMs = g))
        assertTrue(KeepAlive.hedgeNow(sentAt = 1_200, headersAt = -1, nowAt = 1_200 + g, guardMs = g))
        // Headers came: no second request.
        assertFalse(KeepAlive.hedgeNow(sentAt = 300, headersAt = 2_000, nowAt = 4_000, guardMs = g))
        // A typical upload plus the guard leaves the second request its minimum inside the 6 s.
        assertTrue(500 + g + KeepAlive.HEDGE_MIN_LEFT_MS <= SttPlan.BUDGET_MS)
    }

    @Test fun bug05_transcriptionCapLeavesRoomForThinking() {
        // "MAX_TOKENS, 0 out": a Gemini 3 Flash-Lite still thinks at "minimal", so its cap has room on top of the words.
        val g3 = Thinking.config("gemini-3.8-flash-lite")
        assertEquals(SttPlan.maxOutputTokens(2_000) + SttPlan.THINKING_ROOM, SttPlan.transcriptCap(2_000, g3))
        // Gemini 2.5 Flash-Lite with thinking off: the words' cap only.
        assertEquals(mapOf("thinkingBudget" to 0), Thinking.config("gemini-2.5-flash-lite"))
        assertEquals(SttPlan.maxOutputTokens(2_000), SttPlan.transcriptCap(2_000, Thinking.config("gemini-2.5-flash-lite")))
        // 4.7.0: the built-in transcription model is hydrogen, which thinks at "low": the larger room.
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config(AiWire.TRANSCRIBE_MODEL))
        assertEquals(SttPlan.maxOutputTokens(2_000) + SttPlan.LOW_THINKING_ROOM,
            SttPlan.transcriptCap(2_000, Thinking.config(AiWire.TRANSCRIBE_MODEL), AiWire.TRANSCRIBE_MODEL))
        // A model that refused the thinking setting (null) may think by default: room too.
        assertEquals(SttPlan.maxOutputTokens(0) + SttPlan.THINKING_ROOM, SttPlan.transcriptCap(0, null))
    }

    @Test fun bug06_refusedOrEmptyOggGetsTheWavOnceThenThePhone() {
        fun run(hasOgg: Boolean, answer: (GeminiStt.Format) -> Result<String?>): Pair<List<GeminiStt.Format>, GeminiStt.Run> {
            var now = 0L
            val sent = ArrayList<GeminiStt.Format>()
            val r = GeminiStt.run(hasOgg, { now }, { now += it }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { f, _ -> sent += f; now += 600; answer(f) }
            return sent to r
        }
        // Gemini gave no words for the Ogg: the WAV once.
        val (a, ra) = run(true) { f -> if (f == GeminiStt.Format.OGG) Result.success(null) else Result.success("what time is it") }
        assertEquals(listOf(GeminiStt.Format.OGG, GeminiStt.Format.WAV), a)
        assertEquals("what time is it", ra.text)
        // Both empty: the phone's recognizer next.
        val (_, rb) = run(true) { Result.success(null) }
        assertEquals(SttPlan.Next.PHONE_RECOGNIZER, SttPlan.after(rb.text))
        // A saved refusal sends the WAV first, and a busy WAV is asked once more.
        assertFalse(AudioUpload.useOgg(AudioUpload.OGG_REFUSED, true))
        val (c, _) = run(false) { Result.failure(AiException("busy", 503)) }
        assertEquals(listOf(GeminiStt.Format.WAV, GeminiStt.Format.WAV), c)
        // Out of time: no second try.
        var now = 0L
        val sent = ArrayList<GeminiStt.Format>()
        GeminiStt.run(true, { now }, { now += it }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { f, limit ->
            sent += f; now += limit; Result.failure(AiException("too slow", GeminiStt.TIMEOUT_CODE))
        }
        assertEquals(listOf(GeminiStt.Format.OGG), sent)
        // The outcome is remembered: words keep Ogg, a refusal moves to WAV.
        assertEquals(AudioUpload.OGG_REFUSED, AudioUpload.after(AudioUpload.UNKNOWN, ok = false, refused = true))
    }

    // ---------------- 7-13: Device check verdicts ----------------

    @Test fun bug07_v1AsksTheAiAndCountsEveryAnswer() {
        assertNull(VoiceCommands.match(DeviceCheck.V1_FIRST))
        assertNull(VoiceCommands.match(DeviceCheck.V1_SECOND))
        val v1 = DeviceCheck.STEPS.first { it.id == "V1" }
        assertTrue(v1.prompt.contains(DeviceCheck.V1_FIRST) && v1.prompt.contains(DeviceCheck.V1_SECOND))
        assertFalse(v1.prompt.contains("what time"))
        // A measured step that saw nothing gets a FAIL with what it looked for instead of waiting for ever.
        for (s in DeviceCheck.STEPS.filter { it.auto in setOf(DeviceCheck.Auto.VOICE_CHAT, DeviceCheck.Auto.VOICE_ASSISTANT,
                DeviceCheck.Auto.MEMO, DeviceCheck.Auto.TONE, DeviceCheck.Auto.CLIPS, DeviceCheck.Auto.RECONNECT) }) {
            val ms = DeviceCheck.waitMs(s.auto)
            assertTrue(s.id, ms > 0)
            val r = DeviceCheck.timedOut(s.id, s.auto, ms)
            assertEquals(DeviceCheck.Verdict.FAIL, r.verdict)
            assertTrue(r.note!!, r.note!!.contains("looked for"))
        }
        // P17 measures itself too: it plays Gemini's voice line and says what went wrong.
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.geminiVoice(null).verdict)
        val bad = DeviceCheck.geminiVoice("Gemini's voice didn't work: HTTP 403")
        assertEquals(DeviceCheck.Verdict.FAIL, bad.verdict)
        assertTrue(bad.note!!.contains("403"))
    }

    @Test fun bug08_aMeasuredVerdictCountsOnlyForItsOwnStep() {
        val v1 = DeviceCheck.Result("V1", DeviceCheck.Verdict.PASS, "2 turns answered", auto = true)
        // V1's measured PASS is still waiting when Rick marks V2: V2 gets its own line.
        val r = DeviceCheck.marked("V2", DeviceCheck.Verdict.PASS, null, v1, measured = true)
        assertEquals("V2", r.id)
        assertFalse(r.auto)
        assertEquals("marked by you (nothing measured yet)", r.note)
        // The measured verdict is kept when it's for this step and Rick agrees; otherwise both are in the line.
        assertEquals(v1, DeviceCheck.marked("V1", DeviceCheck.Verdict.PASS, null, v1, measured = true))
        val disagree = DeviceCheck.marked("V1", DeviceCheck.Verdict.FAIL, null, v1, measured = true)
        assertEquals(DeviceCheck.Verdict.FAIL, disagree.verdict)
        assertTrue(disagree.note!!.contains("measured: PASS"))
        assertEquals("skipped by you", DeviceCheck.marked("P6", DeviceCheck.Verdict.SKIPPED, null, null, measured = false).note)
    }

    @Test fun bug09_answersFromGeminiIsNotAFailure() {
        val lines = listOf(
            "Voice chat on: Voice chat on · phone mic",
            "AI: Google Gemini (gemini-3.8-flash) answered in 700 ms, with the app's 12 functions",
            "AI: Google Gemini (gemini-3.8-flash) answered in 650 ms, with the app's 12 functions",
        )
        // Answers from: Gemini (Claude isn't the one that answers): V1 passes.
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.voiceChat(lines, claudeKey = false)!!.verdict)
        val chose = listOf("AI: Google Gemini (gemini-3.8-flash) chose app_status in 800 ms, with the app's 12 functions")
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.voiceAssistant(chose, claudeKey = false)!!.verdict)
        val checks = listOf(KeyTest.Check(KeyTest.CLAUDE_TEXT, "claude-haiku-5-5", true, 400, ""),
            KeyTest.Check(KeyTest.CLAUDE_TOOLS, "claude-haiku-5-5", true, 500, ""))
        val v3 = DeviceCheck.claudeLink(checks, hasClaude = true, lines = lines, expectClaude = false)
        assertEquals(DeviceCheck.Verdict.PASS, v3.verdict)
        assertTrue(v3.note!!.contains("Answers from: Gemini"))
        // With Claude answering, a Gemini turn is still a FAIL.
        assertEquals(DeviceCheck.Verdict.FAIL, DeviceCheck.claudeLink(checks, true, lines, expectClaude = true).verdict)
    }

    @Test fun bug12_p10CountsPicturesShownAndSaysHowSharpenRan() {
        assertTrue(DeviceCheck.sharpenNote(true, 31, true).contains("plain stretch"))
        assertTrue(DeviceCheck.sharpenNote(true, 34, false).contains("turned off"))
        assertEquals("with sharpen on", DeviceCheck.sharpenNote(true, 34, true))
        assertEquals("with sharpen off", DeviceCheck.sharpenNote(false, 34, false))
        val ok = DeviceCheck.liveFps(28.0, "with sharpen on")
        assertEquals(DeviceCheck.Verdict.PASS, ok.verdict)
        assertTrue(ok.note!!.contains("shown"))
        assertEquals(DeviceCheck.Verdict.FAIL, DeviceCheck.liveFps(12.0, "with sharpen on").verdict)
        // The window is measured after the first picture, 10 s long.
        assertEquals(10_000L, DeviceCheck.LIVE_WINDOW_MS)
    }

    @Test fun bug13_p9p11p15FindTheLinesTheAppWrites() {
        assertTrue(DeviceCheck.memoSaved(listOf("12:00:01 " + DeviceCheck.LOG_MEMO + " (P3_MEMO_1.m4a)")))
        assertEquals(2, DeviceCheck.clipsSaved(listOf(DeviceCheck.LOG_RECORDING + " to Movies › P3", DeviceCheck.LOG_CLIP + " (30 s)")))
        assertTrue(DeviceCheck.tonePlayed(listOf(DeviceCheck.LOG_TONE + " for a minute")))
        assertTrue(DeviceCheck.tonePlayed(listOf(DeviceCheck.LOG_FOUND)))
        // Spoken words alone (what 4.4.0 looked for) are not log lines.
        assertFalse(DeviceCheck.memoSaved(listOf("Command: Stop memo → Memo saved.")))
    }

    // ---------------- 14-37 ----------------

    @Test fun bug15_aSilentGlassesStreamMovesVoiceChatOn() {
        // Sound keeps coming: not stalled.
        assertFalse(ChatStall.stalled(stopped = false, linked = true, lastPcmAt = 10_000, listenedSince = 8_000, now = 11_000))
        // The link dropped, the stream stopped, or no sound for 4 s: stalled.
        assertTrue(ChatStall.stalled(stopped = false, linked = false, lastPcmAt = 10_000, listenedSince = 8_000, now = 10_100))
        assertTrue(ChatStall.stalled(stopped = true, linked = true, lastPcmAt = 10_000, listenedSince = 8_000, now = 10_100))
        assertTrue(ChatStall.stalled(stopped = false, linked = true, lastPcmAt = 10_000, listenedSince = 8_000, now = 10_000 + ChatStall.MS + 1))
        // A turn that just started gets the full time even if the last sound was earlier.
        assertFalse(ChatStall.stalled(stopped = false, linked = true, lastPcmAt = 1_000, listenedSince = 20_000, now = 21_000))
    }

    private fun mediaFrame(fragment: Int, index: Int, data: ByteArray): Xk.Frame {
        val p = ByteArray(4 + data.size)
        p[0] = index.toByte(); p[1] = (index shr 8).toByte()
        System.arraycopy(data, 0, p, 4, data.size)
        return Xk.Frame(Xk.HEAD_MEDIA, 1, 0x8001, fragment, p)
    }

    @Test fun bug17_aPhotoPartRetryIsNotSpoiledByTheHalfElement() {
        val elements = ArrayList<ByteArray>()
        val broken = ArrayList<String>()
        val demux = Xk.MediaDemux(onElement = { _, e -> elements += e }, onBroken = { _, why -> broken += why })
        val part = byteArrayOf(Xk.MEDIA_PHOTO.toByte(), 1, 2, 3)
        // Fragments 1 and 2 of an element arrive; its last one is lost. The retry resets the demux first.
        demux.feed(mediaFrame(1, 0, part)); demux.feed(mediaFrame(2, 1, part))
        demux.reset()
        // The glasses send the whole element again: it comes through, nothing is reported broken.
        demux.feed(mediaFrame(1, 0, part)); demux.feed(mediaFrame(2, 1, part)); demux.feed(mediaFrame(3, 2, part))
        assertEquals(emptyList<String>(), broken)
        assertEquals(1, elements.size)
        assertEquals(12, elements[0].size)
    }

    @Test fun bug19_bug34_unitsSinceTheKeyPictureAreKept() {
        val s = SinceEntry<String>(5)
        s.add(1, "p1", entry = false)
        assertTrue("nothing before the first key picture", s.snapshot().isEmpty())
        s.add(2, "IDR", entry = true); s.add(3, "p3", entry = false); s.add(4, "p4", entry = false)
        assertEquals(listOf(2L, 3L, 4L), s.snapshot().map { it.first })
        assertEquals("IDR", s.snapshot().first().second)
        // A new key picture starts the list again.
        s.add(5, "IDR2", entry = true)
        assertEquals(listOf("IDR2"), s.snapshot().map { it.second })
        // Too long since the key picture: dropped (the decoder then waits 2 s at most).
        for (i in 6L..10L) s.add(i, "p$i", entry = false)
        assertTrue(s.snapshot().isEmpty())
        assertTrue(SinceEntry.MAX_REPLAY <= SinceEntry.MAX_UNITS)
    }

    @Test fun bug20_theTwoSecondWaitCountsFromTheFirstDrop() {
        var gapAt = 0L
        // A drop every 500 ms (4.4.0 restarted the clock each time, so the picture froze for good).
        for (t in listOf(1_000L, 1_500L, 2_000L, 2_500L, 3_000L)) gapAt = LiveResync.gapStart(gapAt, t)
        assertEquals(1_000L, gapAt)
        assertTrue(LiveResync.mayDecode(waitingForKey = true, entry = false, gapAgeMs = 3_000 - gapAt))
        assertFalse(LiveResync.mayDecode(waitingForKey = true, entry = false, gapAgeMs = null))
    }

    @Test fun bug21_aBusyOpenIsDecidedByItsReply() {
        assertEquals(XkGlasses.Preview.ON, LivePreviewState.verdict(0))
        assertEquals(XkGlasses.Preview.ON, LivePreviewState.verdict(null))
        assertEquals(XkGlasses.Preview.BUSY, LivePreviewState.verdict(2))
        assertEquals(XkGlasses.Preview.UNSUPPORTED, LivePreviewState.verdict(4))
        assertTrue(XkGlasses.BUSY_LINE.contains("busy"))
    }

    @Test fun bug22_inTheBackgroundTheRearAndVoiceButtonsDontRunTheTap() {
        // The rear button: play/pause, then its C101 within 350 ms: only the rear button.
        val vb = VoiceButton()
        val f = BackgroundKeyFilter(vb)
        assertTrue(f.key(Gesture.MEDIA_PLAY_PAUSE, 10_000).isEmpty())
        assertEquals(listOf(Gesture.REAR_BUTTON), f.c101(10_100))
        assertTrue(f.poll(10_000 + f.holdMs + 20).isEmpty())
        // The C101 first, then its play/pause: dropped.
        val g = BackgroundKeyFilter(VoiceButton())
        g.c101(20_000)
        assertTrue(g.key(Gesture.MEDIA_PLAY_PAUSE, 20_050).isEmpty())
        assertTrue(g.poll(20_050 + g.holdMs + 20).isEmpty())
        // The voice button's press (5760) and its media key: dropped.
        val vb2 = VoiceButton()
        assertEquals(VoiceButton.Verdict.GESTURE, vb2.on5760(1, 30_000))
        assertTrue(BackgroundKeyFilter(vb2).key(Gesture.MEDIA_PLAY_PAUSE, 30_200).isEmpty())
        // A real tap: runs once its hold is over.
        val h = BackgroundKeyFilter(VoiceButton())
        assertTrue(h.key(Gesture.MEDIA_PLAY_PAUSE, 40_000).isEmpty())
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), h.poll(40_000 + h.holdMs))
    }

    @Test fun bug24_holdToTalkKeepsEveryPart() {
        assertEquals("set a timer for twelve minutes", HoldText.join(listOf("set a timer", " for twelve"), "minutes"))
        assertEquals("open the gallery", HoldText.join(listOf("open the gallery"), null))
        assertEquals("", HoldText.join(emptyList(), " "))
        assertTrue(HoldText.MAX_MS >= 30_000)
    }

    @Test fun bug25_anOlderStopDoesNotKillANewMicStream() {
        val gate = MicStreamGate()
        gate.started() // the single question's stream
        val ticket = gate.gen // stop() queues a stop for it
        gate.started() // voice chat starts a new stream at once
        assertFalse("the queued stop must not stop the new stream", gate.stillCurrent(ticket))
        // A stop with nothing newer goes ahead.
        assertTrue(gate.stillCurrent(gate.gen))
    }

    @Test fun bug26_appActionsAreNotSentToSearch() {
        for (t in listOf("set a timer for the pizza right now, 12 minutes", "take a picture of the snow", "turn it up, the music's too loud right now"))
            assertFalse(t, WebSearchGate.wanted(hasGemini = true, webOn = true, text = t, withPicture = false))
        assertTrue(WebSearchGate.wanted(true, true, "what's the weather today", false))
        assertTrue(WebSearchGate.wanted(true, true, "who won the game tonight", false))
        assertFalse(WebSearchGate.wanted(false, true, "what's the weather today", false))
    }

    @Test fun bug27_aDropIsSeenInTheBackgroundToo() {
        assertTrue(LastSeen.dropped(XkGlasses.State.READY, XkGlasses.State.IDLE))
        assertTrue(LastSeen.dropped(XkGlasses.State.BUSY, XkGlasses.State.IDLE))
        assertFalse(LastSeen.dropped(XkGlasses.State.CONNECTING, XkGlasses.State.IDLE))
        assertFalse(LastSeen.dropped(null, XkGlasses.State.IDLE))
        assertFalse(LastSeen.dropped(XkGlasses.State.READY, XkGlasses.State.BUSY))
    }

    @Test fun bug30_eachHostHasItsOwnIdleClock() {
        val gemini = KeepAlive.HostClock()
        val claude = KeepAlive.HostClock()
        // Claude's connection was used at 0; Gemini keeps being used; Claude's is still stale at 15 s.
        assertTrue(claude.renew(1_000)) // the first request makes a fresh connection
        gemini.renew(1_000); gemini.used(9_000); gemini.used(14_000)
        assertTrue("Gemini's traffic must not keep Claude's connection fresh", claude.isStale(16_000))
        assertFalse(gemini.isStale(16_000))
        // The warm-up's read stamps its host, so a request 8 s later reuses it.
        val warm = KeepAlive.HostClock()
        warm.used(20_000)
        assertFalse(warm.renew(28_000))
    }

    @Test fun bug31_theWarmUpIsDueAsOftenAsConnectionsGoStale() {
        assertEquals(KeepAlive.STALE_MS, KeepAlive.WARM_EVERY_MS)
        assertTrue(KeepAlive.warmDue(1_000, 1_000 + KeepAlive.STALE_MS))
        assertFalse(KeepAlive.warmDue(1_000, 1_000 + KeepAlive.STALE_MS - 1))
    }

    @Test fun bug33_reconnectRetriesStopAfterThreeMinutesEvenWhileSettling() {
        val cap = 180_000L
        assertEquals(ReconnectCap.Step.SETTLE, ReconnectCap.step(now = 60_000, retryStart = 0, settling = true, capMs = cap))
        assertEquals(ReconnectCap.Step.WAIT_FOR_WAKE, ReconnectCap.step(now = cap + 1, retryStart = 0, settling = true, capMs = cap))
        assertEquals(ReconnectCap.Step.BACKOFF, ReconnectCap.step(60_000, 0, false, cap))
        // A link that died within 5 s doesn't reset the retry count; one that stayed up does.
        assertFalse(ReconnectCap.stayedUp(true, 3_000))
        assertTrue(ReconnectCap.stayedUp(true, DropRecovery.EARLY_DEATH_MS + 1))
        assertFalse(ReconnectCap.stayedUp(false, 60_000))
    }

    @Test fun bug36_compassUsesTrueNorth() {
        // Rhode Island: about 14 degrees west. A phone pointing at magnetic north faces 346 true.
        assertEquals(346.0, Compass.trueHeading(0.0, -14.0), 1e-9)
        assertEquals(6.0, Compass.trueHeading(350.0, 16.0), 1e-9)
        // The car at a true bearing of 20 degrees; the phone faces true north, so its compass reads magnetic 14.
        // 4.4.0 used the magnetic 14 and said 12 o'clock; from true north it's 1 o'clock.
        assertEquals(12, Geo.clock(20.0, 14.0))
        assertEquals(1, Geo.clock(20.0, Compass.trueHeading(14.0, -14.0)))
    }
}
