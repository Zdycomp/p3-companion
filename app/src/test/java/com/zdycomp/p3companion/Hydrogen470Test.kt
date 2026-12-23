package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.7.0 (Rick, Dec 22): the app's Gemini text model is gemini-4-hydrogen. App only. */
class Hydrogen470Test {

    private fun m(vararg ids: String) = ids.map { GeminiVoice.Model(it, listOf("generateContent")) }

    @Test fun defaultModelIsHydrogen() {
        assertEquals("gemini-4-hydrogen", AiWire.HYDROGEN)
        assertEquals(AiWire.HYDROGEN, AiProvider.GEMINI.defaultModel)
        // Before any model list is read, a new install asks hydrogen.
        assertEquals(AiWire.HYDROGEN, Prefs(FakeSharedPreferences()).aiModel(AiProvider.GEMINI))
        val r = AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY1234567", AiProvider.GEMINI.defaultModel, "S", listOf(AiTurn(true, "hi")))
        assertEquals(AiWire.GEMINI_BASE + "gemini-4-hydrogen:streamGenerateContent?alt=sse", r.url)
    }

    @Test fun hydrogenThinksLowNeverMinimal() {
        for (id in listOf("gemini-4-hydrogen", "models/gemini-4-hydrogen", " Gemini-4-Hydrogen ")) {
            assertEquals(id, mapOf("thinkingLevel" to "low"), Thinking.config(id))
            assertEquals(id, mapOf("thinkingLevel" to "low"), Thinking.config(id, Thinking.LOW))
            assertNull(id, Thinking.config(id, Thinking.MODEL_DEFAULT))
        }
        // Whatever Fine-tuning A5 says, hydrogen is never sent "minimal" and never a thinkingBudget.
        for (choice in listOf(Thinking.LOWEST, Thinking.LOW, Thinking.MODEL_DEFAULT)) {
            val c = Thinking.config(AiWire.HYDROGEN, choice)
            assertTrue(c == null || (c["thinkingLevel"] == "low" && "thinkingBudget" !in c))
        }
        // After a refusal of "low", nothing is sent (the model's own level), never "minimal".
        assertNull(Thinking.fallback(Thinking.config(AiWire.HYDROGEN)))
        // A voice turn's request body carries "low".
        val body = Json.write(Json.parse(AiWire.geminiBody("S", listOf(AiTurn(true, "hi")), null, thinking = Thinking.config(AiWire.HYDROGEN))) as Map<*, *>)
        assertTrue(body, "\"thinkingLevel\":\"low\"" in body)
        assertFalse(body, "minimal" in body || "thinkingBudget" in body)
        // The per-model logic for other ids is unchanged.
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3.5-flash-lite"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-3.8-flash"))
        assertEquals(mapOf("thinkingBudget" to 0), Thinking.config("gemini-2.5-flash-lite"))
    }

    @Test fun pickTextPrefersHydrogen() {
        assertEquals(AiWire.HYDROGEN, GeminiVoice.pickText(m("gemini-3.8-flash", "gemini-4-hydrogen", "gemini-4.1-flash", "gemini-3.5-flash-lite")))
        assertEquals(AiWire.HYDROGEN, GeminiVoice.pickText(m("gemini-4-hydrogen")))
        // Without hydrogen: the newest current Flash, as before.
        assertEquals("gemini-3.8-flash", GeminiVoice.pickText(m("gemini-3.8-flash", "gemini-3.5-flash", "gemini-4-helium")))
        // Hydrogen that can't generateContent isn't picked.
        assertEquals("gemini-3.8-flash", GeminiVoice.pickText(listOf(GeminiVoice.Model("gemini-4-hydrogen", listOf("countTokens"))) + m("gemini-3.8-flash")))
        // A deprecated Flash is never picked: with only retired ones there is no automatic model (the default is hydrogen).
        assertNull(GeminiVoice.pickText(m("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash")))
        assertEquals("gemini-3.0-flash", GeminiVoice.pickText(m("gemini-2.5-flash", "gemini-3.0-flash")))
    }

    @Test fun deprecatedModelsAreNeverPicked() {
        for (id in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.5-pro", "gemini-2.0-flash-001", "gemini-1.5-pro",
            "gemini-2.5-flash-preview-tts", "models/gemini-4-argon", "gemini-4-argon")) assertTrue(id, GeminiVoice.deprecated(id))
        for (id in listOf("gemini-4-hydrogen", "gemini-3.5-flash-lite", "gemini-3.8-flash-tts", "gemini-transcribe-1", "gemini-3.5-transcribe",
            "gemini-4-helium", "gemini-flash-latest", null)) assertFalse("$id", GeminiVoice.deprecated(id))
        assertNull(GeminiVoice.pickLite(m("gemini-2.5-flash-lite")))
        assertEquals("gemini-3.5-flash-lite", GeminiVoice.pickLite(m("gemini-2.5-flash-lite", "gemini-3.5-flash-lite")))
        assertEquals("gemini-3.8-flash-tts", GeminiVoice.pickTts(m("gemini-2.5-flash-preview-tts", "gemini-3.8-flash-tts")))
        assertNull(GeminiVoice.pickTts(m("gemini-2.5-flash-preview-tts")))
        // Gemini's own transcription model still comes first for writing down speech.
        assertEquals("gemini-transcribe-1", GeminiVoice.pickTranscribe(m("gemini-transcribe-1", "gemini-4-hydrogen")))
    }

    @Test fun transcriptionFallbackIsCurrent() {
        assertFalse(GeminiVoice.deprecated(AiWire.TRANSCRIBE_MODEL))
        assertEquals(AiWire.HYDROGEN, AiWire.TRANSCRIBE_MODEL)
        assertEquals(AiWire.TRANSCRIBE_MODEL, SttPlan.model(null, null))
        assertEquals("gemini-3.5-flash-lite", SttPlan.model("gemini-3.5-flash-lite", AiWire.HYDROGEN))
        assertEquals(AiWire.HYDROGEN, SttPlan.model(null, AiWire.HYDROGEN))
        // The built-in speech model stays a current 3.8 Flash speech model.
        assertFalse(GeminiVoice.deprecated(GeminiVoice.TTS_FALLBACK_MODEL))
        // Transcribing with hydrogen: "low" thinking, no temperature (Gemini 4), and room for the thinking on top of the words.
        val req = AiWire.geminiTranscribe("AIzaKEY1234567", byteArrayOf(1, 2, 3), "English", AiWire.HYDROGEN, OggOpus.MIME)
        val gc = (Json.parse(req.body) as Map<*, *>)["generationConfig"] as Map<*, *>
        assertEquals(mapOf("thinkingLevel" to "low"), gc["thinkingConfig"])
        assertFalse("temperature" in gc)
        assertEquals(SttPlan.maxOutputTokens(0) + SttPlan.LOW_THINKING_ROOM, (gc["maxOutputTokens"] as Number).toInt())
    }

    @Test fun thinkingRoomFitsTheLevel() {
        assertEquals(0, SttPlan.thinkingRoom(mapOf("thinkingBudget" to 0)))
        assertEquals(SttPlan.THINKING_ROOM, SttPlan.thinkingRoom(mapOf("thinkingLevel" to "minimal")))
        assertEquals(SttPlan.LOW_THINKING_ROOM, SttPlan.thinkingRoom(mapOf("thinkingLevel" to "low")))
        // No setting (refused, or Fine-tuning "model's own"): a Gemini 4 model thinks at its default, so the larger room.
        assertEquals(SttPlan.LOW_THINKING_ROOM, SttPlan.thinkingRoom(null, AiWire.HYDROGEN))
        assertEquals(SttPlan.THINKING_ROOM, SttPlan.thinkingRoom(null, "gemini-3.8-flash-lite"))
        assertEquals(SttPlan.THINKING_ROOM, SttPlan.thinkingRoom(null))
        assertTrue(SttPlan.LOW_THINKING_ROOM > SttPlan.THINKING_ROOM)
        // Still far under hydrogen's 65,536 output tokens.
        assertTrue(SttPlan.transcriptCap(60_000, Thinking.config(AiWire.HYDROGEN), AiWire.HYDROGEN) < 65_536)
    }

    @Test fun migrationMovesAutoPickToHydrogenAndKeepsATypedModel() {
        val sp = FakeSharedPreferences(mapOf(
            "gemini_text_auto" to "gemini-3.8-flash", "gemini_stt_auto" to "gemini-2.5-flash-lite",
            "gemini_tts_auto" to "gemini-2.5-flash-preview-tts", "gemini_models_at" to 1_700_000_000_000L,
            "ai_model_GEMINI" to "gemini-3.5-flash"))
        val p = Prefs(sp)
        assertTrue(p.migrateHydrogen470())
        assertEquals(AiWire.HYDROGEN, p.geminiTextAuto)
        assertNull(p.geminiSttAuto)
        assertEquals(GeminiVoice.TTS_FALLBACK_MODEL, p.geminiTtsModel)
        assertEquals(0L, p.geminiModelsAt)
        // The model Rick typed stays, and is still the one asked.
        assertEquals("gemini-3.5-flash", p.aiModelTyped(AiProvider.GEMINI))
        assertEquals("gemini-3.5-flash", p.aiModel(AiProvider.GEMINI))
        // Once only.
        p.geminiTextAuto = "gemini-3.8-flash"
        assertFalse(p.migrateHydrogen470())
        assertEquals("gemini-3.8-flash", p.geminiTextAuto)
    }

    @Test fun migrationLeavesCurrentPicksAndFreshInstallsAlone() {
        val p = Prefs(FakeSharedPreferences(mapOf("gemini_text_auto" to "gemini-4-hydrogen", "gemini_stt_auto" to "gemini-3.5-flash-lite")))
        assertFalse(p.migrateHydrogen470())
        assertEquals("gemini-3.5-flash-lite", p.geminiSttAuto)
        val fresh = Prefs(FakeSharedPreferences())
        assertFalse(fresh.migrateHydrogen470())
        assertNull(fresh.geminiTextAuto)
        assertEquals(AiWire.HYDROGEN, fresh.aiModel(AiProvider.GEMINI))
    }

    @Test fun modelListIsReadAgainWhenStaleOrDeprecated() {
        val now = 1_800_000_000_000L
        val fresh = now - 60_000
        assertFalse(AiClient.modelsStale("gemini-4-hydrogen", "gemini-3.5-flash-lite", true, fresh, now))
        assertTrue(AiClient.modelsStale("gemini-4-hydrogen", "gemini-3.5-flash-lite", true, 0L, now)) // after the 4.7.0 migration
        assertTrue(AiClient.modelsStale("gemini-2.5-flash", "gemini-3.5-flash-lite", true, fresh, now))
        assertTrue(AiClient.modelsStale("gemini-4-hydrogen", "gemini-2.5-flash-lite", true, fresh, now))
        assertTrue(AiClient.modelsStale(null, "gemini-3.5-flash-lite", true, fresh, now))
        assertTrue(AiClient.modelsStale("gemini-4-hydrogen", "gemini-3.5-flash-lite", false, fresh, now))
        assertTrue(AiClient.modelsStale("gemini-4-hydrogen", "gemini-3.5-flash-lite", true, now - 8L * 24 * 3600 * 1000, now))
    }

    @Test fun keyTestModelIsHydrogenByDefault() {
        // K1 ("Test both keys") asks prefs.aiModel(GEMINI) and transcribes with SttPlan.model(A4, ...): on a key whose
        // list has hydrogen and no transcription or current Flash-Lite model, both are hydrogen.
        val p = Prefs(FakeSharedPreferences(mapOf("gemini_text_auto" to AiWire.HYDROGEN)))
        assertEquals(AiWire.HYDROGEN, p.aiModel(AiProvider.GEMINI))
        assertEquals(AiWire.HYDROGEN, SttPlan.model(0, null, p.geminiSttAuto, p.geminiTextAuto, p.aiModel(AiProvider.GEMINI), false))
        assertEquals(AiWire.HYDROGEN, SttPlan.model(2, "gemini-transcribe-1", null, null, p.aiModel(AiProvider.GEMINI), false))
    }

    @Test fun whatsNewAndVersion() {
        assertEquals("4.7.0", WhatsNew.VERSION)
        assertEquals("4.7.0", WhatsNew.details.first().first)
        assertTrue(WhatsNew.headlines.any { "hydrogen" in it })
    }
}
