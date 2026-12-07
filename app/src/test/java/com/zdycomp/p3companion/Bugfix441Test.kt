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
        assertEquals(mapOf("thinkingBudget" to 0), Thinking.config(AiWire.TRANSCRIBE_MODEL))
        assertEquals(SttPlan.maxOutputTokens(2_000), SttPlan.transcriptCap(2_000, Thinking.config(AiWire.TRANSCRIBE_MODEL)))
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
        assertTrue(DeviceCheck.sharpenNote(true, 31, false).contains("unavailable"))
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
}
