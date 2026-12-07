package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.2.5: the Full glasses test's guided steps (waiting, late keys), the glasses' voice button (5760), Gemini
 * speech-to-text's retry and time limit, and Gemini's voice refused for billing.
 */
class Glasses425Test {

    // ---------------- guided steps: waiting and attribution ----------------

    @Test fun aKeyUpToASecondLateCountsForTheStepThatClosed() {
        // 4.2.4: the tap step closed with nothing; its PAUSE came 213 ms into the double-tap step.
        // Now the tap step waited, closed at 9_000, and the next step starts after the late window.
        val w = listOf(
            GuidedSteps.Window(FullStep.TAP, 1_000, 9_000),
            GuidedSteps.Window(FullStep.DOUBLE, 10_850, 20_000),
            GuidedSteps.Window(FullStep.LONG, 21_850),
        )
        assertEquals(FullStep.TAP, GuidedSteps.stepFor(w, 4_000))
        assertEquals(FullStep.TAP, GuidedSteps.stepFor(w, 9_000))
        assertEquals(FullStep.TAP, GuidedSteps.stepFor(w, 9_800))
        assertEquals(FullStep.TAP, GuidedSteps.stepFor(w, 10_000))
        assertNull(GuidedSteps.stepFor(w, 10_200)) // more than a second late, and no step showing
        assertEquals(FullStep.DOUBLE, GuidedSteps.stepFor(w, 11_063))
        assertEquals(FullStep.DOUBLE, GuidedSteps.stepFor(w, 20_900))
        assertEquals(FullStep.LONG, GuidedSteps.stepFor(w, 60_000)) // still showing
        assertNull(GuidedSteps.stepFor(w, 500))

        // By the time of the DOWN: a key held across the close still belongs to the step it started in.
        val caps = listOf(
            Capture("key", "KEYCODE_MEDIA_NEXT", 16_000, 493),
            Capture("key", "KEYCODE_MEDIA_PAUSE", 9_600, 179),
            Capture("spp", "5760:00", 9_700),
            Capture("key", "KEYCODE_MEDIA_PAUSE", 10_500, 120),
        )
        val by = GuidedSteps.attribute(w, caps)
        assertEquals(listOf("KEYCODE_MEDIA_PAUSE", "5760:00"), by[FullStep.TAP]!!.map { it.code })
        assertEquals(listOf("KEYCODE_MEDIA_NEXT"), by[FullStep.DOUBLE]!!.map { it.code })
        assertTrue(by[FullStep.LONG]!!.isEmpty())
        assertEquals(3, by.size) // the stray key at 10_500 belongs to no step
    }

    @Test fun aStepWaitsForItsGestureThenListensAMomentMore() {
        // Nothing yet: up to 10 s (the photo button keeps its 12 s).
        assertEquals(11_000L, GuidedSteps.closeAt(FullStep.TAP, 1_000, emptyList()))
        assertEquals(13_000L, GuidedSteps.closeAt(FullStep.PHOTO_BUTTON, 1_000, emptyList()))
        // A key with its up: 1.5 s after it.
        assertEquals(5_500L, GuidedSteps.closeAt(FullStep.TAP, 1_000, listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 4_000, 179))))
        // A key still held (long press): up to 4 s after its down.
        assertEquals(8_000L, GuidedSteps.closeAt(FullStep.LONG, 1_000, listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 4_000))))
        // Never past the wait plus the hold limit.
        assertEquals(15_000L, GuidedSteps.closeAt(FullStep.LONG, 1_000, listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 11_500))))
        assertEquals("Now: Tap once. Waiting… 7 s left", GuidedSteps.waitingText(FullStep.TAP, 6_200, got = false))
        assertTrue(GuidedSteps.waitingText(FullStep.TAP, 900, got = true).startsWith("Now: Tap once. Got it"))
    }

    @Test fun eachStepReportsItsKeysHeldTimesAnd5760() {
        val caps = listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 1_213, 179), Capture("spp", "5760:01", 1_400), Capture("spp", "C101", 1_250))
        val r = GuidedSteps.line(FullStep.TAP, caps, 1_000, 3_000)
        assertEquals(FullTest.Status.PASS, r.status)
        assertEquals("keys: KEYCODE_MEDIA_PAUSE @213 ms, held 179 ms; 5760: seen 01 @400 ms; pushes: C101 @250 ms", r.text)
        val late = GuidedSteps.line(FullStep.TAP, listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 3_400)), 1_000, 3_000)
        assertEquals("keys: KEYCODE_MEDIA_PAUSE @2400 ms (400 ms after the step closed), no up; 5760: none", late.text)
        val none = GuidedSteps.line(FullStep.LONG, emptyList(), 0, 10_000)
        assertEquals(FullTest.Status.NONE, none.status)
        assertTrue(none.text.contains("in 10 s") && none.text.endsWith("5760: none"))
    }

    @Test fun mediaKeyStepPassesWhenTheGuidedStepsProvedTheKeys() {
        val earlier = listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 100, 179), Capture("key", "KEYCODE_MEDIA_NEXT", 9_000, 493))
        val r = FullTest.mediaKeyVerdict(emptyList(), earlier = earlier, holding = true, provenPasses = true, held = "owned")
        assertEquals(FullTest.Status.PASS, r.status)
        assertTrue(r.text.startsWith("taps reach the app's media session: the guided steps caught 2 media keys"))
        assertTrue(r.text.endsWith("; keys owned"))
        // Without the guided keys it still says nothing arrived.
        assertEquals(FullTest.Status.NONE, FullTest.mediaKeyVerdict(emptyList(), provenPasses = true).status)
        // It says what to do, and asks for one tap only once the keys are proven.
        assertTrue(FullTest.mediaKeysPrompt(true).contains("once more"))
        assertTrue(FullTest.mediaKeysPrompt(false).contains("five times"))
        assertEquals(1, FullTest.mediaKeysWanted(true))
        assertEquals(5, FullTest.mediaKeysWanted(false))
    }

    // ---------------- the glasses' voice button (5760) ----------------

    @Test fun a5760TheAppDidntCauseIsTheVoiceButton() {
        val b = VoiceButton()
        // The app starts its mic stream: 5760 01 about 3.5 s later is the app's own.
        b.appCommand(10_000)
        assertEquals(VoiceButton.Verdict.APP_CAUSED, b.on5760(1, 13_500))
        assertEquals(3_500L, b.sinceApp(13_500))
        // The app stops it: 5760 00 within 5 s is the app's too.
        b.appCommand(30_000)
        assertEquals(VoiceButton.Verdict.APP_CAUSED, b.on5760(0, 30_400))
        // Long after: a change is the button; the same state again is not.
        assertEquals(VoiceButton.Verdict.GESTURE, b.on5760(1, 60_000))
        assertEquals(VoiceButton.Verdict.SAME_STATE, b.on5760(1, 61_000))
        assertEquals(VoiceButton.Verdict.GESTURE, b.on5760(0, 80_000))
        // The first push ever, with no 5750 sent, is the button.
        val fresh = VoiceButton()
        assertNull(fresh.sinceApp(0))
        assertEquals(VoiceButton.Verdict.GESTURE, fresh.on5760(0, 5_000))
    }

    @Test fun oneReleaseNeverRunsTwice() {
        val b = VoiceButton()
        // The voice button first: the media key of the same press (within 1 s) is dropped, a later one runs.
        assertEquals(VoiceButton.Verdict.GESTURE, b.on5760(1, 100_000))
        assertFalse(b.mediaKey(100_400))
        assertFalse(b.mediaKey(101_000))
        assertTrue(b.mediaKey(101_200))
        // The media key first: the 5760 within 1 s is the same press.
        assertTrue(b.mediaKey(200_000))
        assertEquals(VoiceButton.Verdict.DEBOUNCED, b.on5760(0, 200_700))
        assertEquals(VoiceButton.Verdict.GESTURE, b.on5760(1, 202_000))
        // A voice button set to do nothing doesn't swallow the key.
        b.unmark()
        assertTrue(b.mediaKey(202_300))
    }

    @Test fun theVoiceButtonIsAnInputYouCanChange() {
        assertEquals(HwAction.VOICE_TURN, GestureMap.actionFor(GestureMap.parse(null), Gesture.GLASSES_VOICE_BUTTON))
        assertTrue(Gesture.GLASSES_VOICE_BUTTON in GlassesInputs.MORE)
        val m = GestureMap.parse("GLASSES_VOICE_BUTTON:TAKE_PHOTO")
        assertEquals(HwAction.TAKE_PHOTO, m[Gesture.GLASSES_VOICE_BUTTON])
        assertEquals(m, GestureMap.parse(GestureMap.format(m)))
        assertEquals("Glasses voice button", Gesture.GLASSES_VOICE_BUTTON.label)
    }

    // ---------------- Gemini speech-to-text: retry and time limit ----------------

    private fun busy() = AiException("Google Gemini is busy right now. Try again in a moment.", 503)

    @Test fun outcomesFromAnswers() {
        assertEquals(GeminiStt.Outcome.WORDS, GeminiStt.outcome("hello", null))
        assertEquals(GeminiStt.Outcome.NOTHING, GeminiStt.outcome(" ", null))
        assertEquals(GeminiStt.Outcome.BUSY, GeminiStt.outcome(null, busy()))
        assertEquals(GeminiStt.Outcome.BUSY, GeminiStt.outcome(null, AiException("limit", 429)))
        assertEquals(GeminiStt.Outcome.TIMEOUT, GeminiStt.outcome(null, AiException("slow", GeminiStt.TIMEOUT_CODE)))
        assertEquals(GeminiStt.Outcome.REFUSED, GeminiStt.outcome(null, AiException("Unsupported MIME type audio/ogg", 400)))
        assertEquals(GeminiStt.Outcome.FAILED, GeminiStt.outcome(null, AiException("key not accepted", 401)))
        assertEquals(GeminiStt.Outcome.FAILED, GeminiStt.outcome(null, RuntimeException("x")))
    }

    @Test fun busyOggIsAskedAgainOnceThenSentAsWav() {
        val o = GeminiStt.Format.OGG; val w = GeminiStt.Format.WAV; val B = GeminiStt.Outcome.BUSY
        assertEquals(GeminiStt.Try(o, 0, 15_000), GeminiStt.next(true, emptyList(), 0))
        assertEquals(GeminiStt.Try(o, 1_000, 13_500), GeminiStt.next(true, listOf(o to B), 500))
        assertEquals(GeminiStt.Try(w, 1_000, 12_000), GeminiStt.next(true, listOf(o to B, o to B), 2_000))
        assertNull(GeminiStt.next(true, listOf(o to B, o to B, w to B), 4_000))
        // Refused or heard nothing: WAV at once (as before); words or another error: stop.
        assertEquals(GeminiStt.Try(w, 0, 14_000), GeminiStt.next(true, listOf(o to GeminiStt.Outcome.REFUSED), 1_000))
        assertEquals(GeminiStt.Try(w, 0, 14_000), GeminiStt.next(true, listOf(o to GeminiStt.Outcome.NOTHING), 1_000))
        assertNull(GeminiStt.next(true, listOf(o to GeminiStt.Outcome.WORDS), 1_000))
        assertNull(GeminiStt.next(true, listOf(o to GeminiStt.Outcome.FAILED), 1_000))
        assertNull(GeminiStt.next(false, listOf(w to GeminiStt.Outcome.NOTHING), 1_000))
        // WAV only: a busy answer is asked again once.
        assertEquals(GeminiStt.Try(w, 0, 15_000), GeminiStt.next(false, emptyList(), 0))
        assertEquals(GeminiStt.Try(w, 1_000, 13_000), GeminiStt.next(false, listOf(w to B), 1_000))
        assertNull(GeminiStt.next(false, listOf(w to B, w to B), 3_000))
        // No try is started with under 2 s left.
        assertNull(GeminiStt.next(true, listOf(o to B), 12_100))
    }

    @Test fun aSlowGeminiIsCutOffAtFifteenSeconds() {
        // 4.2.4: Ogg 503, then the WAV took 51 s. Now the WAV gets what's left of 15 s and is closed there.
        var now = 0L
        val sent = ArrayList<Pair<GeminiStt.Format, Long>>()
        val run = GeminiStt.run(true, { now }, { now += it }) { f, limit ->
            sent += f to limit
            if (f == GeminiStt.Format.OGG) { now += 300; Result.failure(busy()) }
            else { now += limit; Result.failure(AiException("too slow", GeminiStt.TIMEOUT_CODE)) }
        }
        assertEquals(listOf(GeminiStt.Format.OGG, GeminiStt.Format.OGG, GeminiStt.Format.WAV), sent.map { it.first })
        assertEquals(15_000L, sent[0].second)
        assertEquals(15_000L - 300 - 1_000, sent[1].second)
        assertTrue(run.totalMs <= GeminiStt.TOTAL_MS)
        assertTrue(run.gaveUpBusy)
        assertNull(run.text)
        assertTrue(run.log.startsWith("Ogg Opus busy in 300 ms (503 "))
        assertTrue(run.log.contains("WAV timeout in"))
        assertTrue(run.had(GeminiStt.Format.OGG, GeminiStt.Outcome.BUSY))
        assertFalse(run.had(GeminiStt.Format.OGG, GeminiStt.Outcome.REFUSED))
        // Nothing captured by the phone's recognizer: the turn says Gemini is busy.
        assertNull(GeminiStt.fallback(null))
        assertEquals("ok then", GeminiStt.fallback(" ok then "))
        assertEquals("Gemini is busy, try again.", GeminiStt.BUSY_LINE)
    }

    @Test fun aBusyFirstAnswerStillGivesTheWords() {
        var now = 0L
        var calls = 0
        val run = GeminiStt.run(true, { now }, { now += it }) { _, _ ->
            calls++; now += 800
            if (calls == 1) Result.failure(busy()) else Result.success("is there a function to see")
        }
        assertEquals(2, calls)
        assertEquals("is there a function to see", run.text)
        assertEquals(GeminiStt.Format.OGG, run.format)
        assertFalse(run.gaveUpBusy)
        assertEquals(2_600L, run.totalMs)
        // A key error isn't retried, and isn't "busy".
        val bad = GeminiStt.run(false, { 0L }, { }) { _, _ -> Result.failure(AiException("key", 401)) }
        assertEquals(1, bad.tries.size)
        assertFalse(bad.gaveUpBusy)
    }

    // ---------------- Gemini's voice and billing ----------------

    @Test fun billingErrorsAreToldApart() {
        assertTrue(TtsBilling.isBilling(400, "Your Google Gemini account needs credit or billing set up before it can answer."))
        assertTrue(TtsBilling.isBilling(402, "anything"))
        // 4.4.0: a 429 is a rate limit (busy, the phone's voice this once) unless Google says billing or a quota of 0.
        assertFalse(TtsBilling.isBilling(429, "You've hit your Google Gemini limit for now. Wait a minute and try again, or check your plan's quota.",
            "RESOURCE_EXHAUSTED: You exceeded your current quota"))
        assertTrue(TtsBilling.isBusy(429, "limit", "RESOURCE_EXHAUSTED: You exceeded your current quota"))
        assertTrue(TtsBilling.isBilling(429, "limit", "RESOURCE_EXHAUSTED: Quota exceeded for metric: generate_content_free_tier_requests, limit: 0, model: gemini-tts"))
        // 4.4.1: a 429 is busy whatever its words say (Google's own 429 text always mentions billing); only limit 0 locks.
        assertFalse(TtsBilling.isBilling(429, "limit", "RESOURCE_EXHAUSTED: This model needs billing enabled"))
        assertFalse(TtsBilling.isBusy(429, "limit", "limit: 0"))
        assertTrue(TtsBilling.isBusy(503, "busy", null))
        assertTrue(TtsBilling.isBilling(403, "Your Google Gemini key isn't allowed to do this.", "PERMISSION_DENIED: This model requires billing to be enabled"))
        assertFalse(TtsBilling.isBilling(403, "Google Gemini didn't accept your key.", "API key not valid. Please pass a valid API key."))
        assertFalse(TtsBilling.isBilling(503, "busy", "billing"))
        assertFalse(TtsBilling.isBilling(400, "Google Gemini couldn't use that request: bad voice name"))
        assertFalse(TtsBilling.isBilling(0, "No internet connection."))
    }

    @Test fun billingKeepsThePhoneVoiceUntilTheKeyChanges() {
        // 4.3.0: a billing refusal blocks Gemini's voice for that key, with no expiry; another key tries again.
        val tag = TtsBilling.keyTag("AIza-first-key")
        assertEquals(12, tag.length)
        assertFalse(tag.contains("AIza"))
        assertTrue(TtsBilling.blocked(false, tag, "AIza-first-key"))
        assertFalse(TtsBilling.blocked(false, tag, "AIza-second-key"))
        assertFalse(TtsBilling.blocked(false, null, "AIza-first-key"))
        assertFalse(TtsBilling.blocked(false, tag, null))
        // The rest of the run, whatever the key.
        assertTrue(TtsBilling.blocked(true, null, "AIza-second-key"))
        assertEquals("Gemini's voice needs billing on your Google account; using the phone voice", TtsBilling.LINE)
    }

    @Test fun theServicesOwnErrorIsKeptForTheCheck() {
        val body = """{"error":{"code":429,"message":"You exceeded your current quota.","status":"RESOURCE_EXHAUSTED"}}"""
        assertEquals("RESOURCE_EXHAUSTED: You exceeded your current quota.", AiWire.errorDetail(body))
        assertNull(AiWire.errorDetail("not json"))
        val e = AiException("x", 429, AiWire.errorDetail(body))
        // 4.4.0: kept so the log shows it; a plain 429 quota message is a rate limit, not billing.
        assertFalse(TtsBilling.isBilling(e.httpCode, e.message, e.detail))
        assertTrue(TtsBilling.isBusy(e.httpCode, e.message, e.detail))
    }
}
