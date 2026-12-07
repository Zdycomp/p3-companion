package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bug-hunt 2026-12-07 (experimental): failing tests that pin regressions found in 4.4.0. */
class EvidenceRegressionTest {

    // E3: Google's own 429 text says "billing details", so a plain rate limit still locks Gemini's voice.
    @Test fun geminiVoiceStandard429IsBusyNotBilling() {
        val body = """{"error":{"code":429,"message":"You exceeded your current quota, please check your plan and billing details. """ +
            """For more information on this error, head to: https://ai.google.dev/gemini-api/docs/rate-limits.\n""" +
            """* Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 10\n""" +
            """Please retry in 33.6s.","status":"RESOURCE_EXHAUSTED"}}"""
        val msg = AiWire.errorMessage(AiProvider.GEMINI, 429, body)
        val detail = AiWire.errorDetail(body)
        assertFalse("a per-minute 429 (limit: 10) was read as billing: $detail", TtsBilling.isBilling(429, msg, detail))
        assertTrue(TtsBilling.isBusy(429, msg, detail))
    }

    // E2: the Device check's V1 asks two questions that the offline commands answer, so no "AI:" line is ever logged
    // and V1 can't pass even when voice chat worked.
    @Test fun deviceCheckV1ScriptedQuestionsReachTheAi() {
        val first = VoiceCommands.match("what time is it")
        assertEquals("util.time", first?.id) // the step's first question is an offline command
        // A voice chat that heard and answered both questions (offline, voice commands on by default):
        val lines = listOf(
            "Voice chat on: Voice chat on · phone mic (the phone's speech recognizer) · the phone's mic · answers: Anthropic Claude",
            "Voice timing: command util.time: first audio 900 ms after the words were recognised",
            "Voice timing: command util.date: first audio 850 ms after the words were recognised",
        )
        val v1 = DeviceCheck.voiceChat(lines, claudeKey = true)
        assertNotNull("V1 never gives a result for a voice chat that answered both scripted questions", v1)
        assertEquals(DeviceCheck.Verdict.PASS, v1!!.verdict)
    }

    // E5: old mic scores (Test voice writes -2 for a failed route; call audio was silent on every 4.3.0 try) still
    // gate the glasses' data-link mic through RoutePolicy, so 4.4.0 never tries it although nothing is wrong now.
    @Test fun oldScoresDontKeepTheGlassesMicOff() {
        for (session in listOf(false, true)) {
            val d = RoutePolicy.decide(RoutePolicy.Inputs(
                linked = true, useGlasses = true, linkAgeMs = 60_000, liveViewOn = false, photoTransfer = false,
                battery = 80, charging = false, noiseDb = null,
                scores = mapOf(MicRoute.GLASSES_SPP to VoiceChoice.SKIP_AT, MicRoute.GLASSES_SCO to VoiceChoice.SKIP_AT),
                sppUsable = true, session = session, streamWarm = false,
            ))
            // Assistant.micPlan: policyPhone = d.order == [PHONE] && !live
            val order = VoicePlan.micOrder(glassesReady = true, useGlasses = true, geminiKey = true, choice = Prefs.MicChoice.AUTO,
                phoneOnly = d.order == listOf(MicRoute.PHONE))
            assertEquals("session=$session, policy said: $d", listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), order)
        }
    }

    // E6: a refused Ogg Opus (415) ends the transcription with no WAV try although the decoded clip is in hand
    // (4.1-4.3 sent the WAV within the same budget; 4.4.0 ignores Prefs.geminiOggState = OGG_REFUSED too).
    @Test fun refusedOggStillGetsTheWavInsideTheBudget() {
        var now = 0L
        val sent = ArrayList<GeminiStt.Format>()
        val run = GeminiStt.run(true, { now }, { now += it }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { f, _ ->
            sent += f
            now += 400
            if (f == GeminiStt.Format.OGG) Result.failure(AiException("Google Gemini couldn't use that request: unsupported audio format", 415))
            else Result.success("take a photo")
        }
        assertEquals(listOf(GeminiStt.Format.OGG, GeminiStt.Format.WAV), sent)
        assertEquals("take a photo", run.text)
    }
}
