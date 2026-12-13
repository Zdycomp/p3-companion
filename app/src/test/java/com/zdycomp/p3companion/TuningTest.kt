package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 4.5.0: Settings › Advanced › Fine-tuning: defaults, clamping, presets, the share code, backup and the line. */
class TuningTest {

    @Test fun everyDefaultEqualsThe441Constant() {
        val d = TuningValues.DEFAULT
        assertEquals(VoicePlan.FIRST_SOUND_MS, d.ms(Knob.V1))
        assertEquals(Vad.GEMINI_END_MS, d[Knob.V2])
        assertEquals(800, d[Knob.V3])
        assertEquals(8_000, d[Knob.V4])
        assertEquals(12_000, d[Knob.V5])
        assertEquals(Vad.GEMINI_MAX_MS, d[Knob.V6])
        assertEquals(700, d[Knob.V7])
        assertEquals(4_000, d[Knob.V8])
        assertEquals(Speech.COOLDOWN_MS, d.ms(Knob.V9))
        assertEquals(PhoneFirst.STABLE_MS, d.ms(Knob.V10))
        assertEquals(Assistant.SESSION_IDLE_MS, d.ms(Knob.V11))
        assertEquals(VoicePlan.CHAT_MISSES_TO_END, d[Knob.V12])
        assertEquals(ChatStall.MS, d.ms(Knob.V13))
        assertEquals(MicCooldown.MS, d.ms(Knob.V14))
        assertEquals(RoutePolicy.LOW_BATTERY, d[Knob.V15])
        assertEquals(0, d[Knob.V17])
        assertEquals(EchoGate.DEFAULT_TAIL_MS, d.ms(Knob.V19))
        assertEquals(0, d[Knob.V21]) // the data-link mic stays the default
        assertEquals(SttPlan.BUDGET_MS, d.ms(Knob.A1))
        assertEquals(GeminiStt.RETRY_DELAY_MS, d.ms(Knob.A2))
        assertEquals(KeepAlive.STALE_MS, d.ms(Knob.A7))
        assertEquals(KeepAlive.GUARD_MS, d.ms(Knob.A9))
        assertEquals(0, d[Knob.A10])
        assertEquals(60_000, d[Knob.A11])
        assertEquals(0, d[Knob.S2])
        assertEquals(200, d[Knob.S3])
        assertEquals(Speech.GEMINI_RETRY_MS, d.ms(Knob.S4))
        assertEquals(XkGlasses.NO_PICTURE_MS, d.ms(Knob.L1))
        assertEquals(9_000, d[Knob.L2]) // LiveViewScreen.NO_PICTURE_MS (private)
        assertEquals(XkGlasses.LIVE_DEBOUNCE_MS, d.ms(Knob.L3))
        assertEquals(25, d[Knob.L5])
        assertEquals(12_000, d[Knob.L6])
        assertEquals(4, d[Knob.L9])
        assertEquals(VideoClipRing.DEFAULT_SECONDS, d[Knob.L10])
        assertEquals(FeatureWire.LOOK_IDLE_MS, d.ms(Knob.L11))
        val rear = RearButtonFilter()
        assertEquals(rear.holdMs, d.ms(Knob.B1))
        assertEquals(rear.windowMs, d.ms(Knob.B2))
        assertEquals(rear.mergeMs, d.ms(Knob.B2M))
        val vb = VoiceButton()
        assertEquals(vb.appCauseMs, d.ms(Knob.B4))
        assertEquals(vb.debounceMs, d.ms(Knob.B4D))
        assertEquals(MediaKeys.CLAIM_MS, d[Knob.B5])
        assertEquals(XkGlasses.AUDIO_SETTLE_MS, d.ms(Knob.B6))
        assertEquals(RoutePolicy.SETTLE_MS, d.ms(Knob.B6))
        assertEquals(180_000, d[Knob.C1])
        assertEquals(DropRecovery.HANDS_FREE_MS, d.ms(Knob.C3))
        assertEquals(DropRecovery.SETTLE_EXTRA_MS, d.ms(Knob.C3E))
        assertEquals(400, d[Knob.G1])
        assertEquals(80, d[Knob.G2])
        assertEquals(DeviceCheck.waitMs(DeviceCheck.Auto.PHOTOS), d.ms(Knob.G4))
        assertEquals(DeviceCheck.MIN_FPS.toInt(), d[Knob.G5])
        assertEquals(DeviceCheck.LIVE_WINDOW_MS, d.ms(Knob.G5W))
        assertEquals(DeviceCheck.RECONNECT_MS, d.ms(Knob.G6))
        // Every default is inside its own range and is one of its options.
        for (k in Knob.values()) {
            assertEquals("${k.name} default clamps to itself", k.default, k.clamp(k.default))
            if (k.isChoice) assertTrue(k.name, k.options.any { it.first == k.default })
        }
    }

    @Test fun clampingPullsIntoRangeAndOntoSteps() {
        assertEquals(10_000, Knob.V1.clamp(99_000))
        assertEquals(3_000, Knob.V1.clamp(-5))
        assertEquals(6_500, Knob.V1.clamp(6_400))
        assertEquals(30_000, Knob.A10.clamp(29_000)) // nearest option
        assertEquals(0, Knob.A10.clamp(4_000))
        assertEquals(1, Knob.B3.clamp(7))
        assertEquals(6, Knob.L9.clamp(9))
        assertTrue(TuningValues(mapOf(Knob.V1 to 6_000)).changed.isEmpty())
    }

    @Test fun presetsStayInRangeAndAreRecognised() {
        for ((p, m) in Tuning.PRESETS) {
            m.forEach { (k, v) -> assertEquals("$p ${k.name}", v, k.clamp(v)) }
            assertEquals(p, Tuning.presetOf(Tuning.values(p)))
        }
        assertEquals(Tuning.Preset.DEFAULT, Tuning.presetOf(TuningValues.DEFAULT))
        assertEquals(8_000, Tuning.values(Tuning.Preset.RELIABLE)[Knob.V1])
        assertEquals(0, Tuning.values(Tuning.Preset.BATTERY)[Knob.A8])
        assertNull(Tuning.presetOf(Tuning.values(Tuning.Preset.FAST).with(Knob.V1, 9_000)))
    }

    @Test fun shareCodeRoundTrips() {
        for (p in Tuning.Preset.values()) {
            val v = Tuning.values(p)
            val back = Tuning.decode(Tuning.encode(v, p))
            assertEquals(v, back.values)
        }
        val custom = TuningValues(mapOf(Knob.V1 to 8_000, Knob.A10 to 30_000, Knob.G3 to 2))
        val code = Tuning.encode(custom, null)
        assertEquals("P3T1;V1=8000;A10=30000;G3=2", code)
        assertEquals(custom, Tuning.decode(code).values)
        assertEquals(custom, Tuning.decode(" p3t1; V1=8000 ;\nA10=30000;g3=2. ").values)
        // Out of range is pulled in, unknown keys are ignored, and a preset is the base.
        val d = Tuning.decode("P3T1;preset=RELIABLE;V1=99999;ZZ=1;A1=abc")
        assertEquals(10_000, d.values[Knob.V1])
        assertEquals(listOf(Knob.V1), d.clamped)
        assertEquals(listOf("ZZ=1", "A1=abc"), d.ignored)
        assertEquals(Tuning.values(Tuning.Preset.RELIABLE)[Knob.A1], d.values[Knob.A1])
        assertEquals(Tuning.Preset.RELIABLE, d.preset)
        try { Tuning.decode("hello"); fail() } catch (_: Tuning.BadCode) {}
        assertEquals(listOf("glasses' mic wait: 6.0 s → 8.0 s"), Tuning.diff(TuningValues.DEFAULT, TuningValues(mapOf(Knob.V1 to 8_000))))
    }

    @Test fun theLineNamesOnlyChangedRows() {
        assertEquals("Tuning: default (4.4.1 values)", Tuning.line(TuningValues.DEFAULT, null))
        val r = Tuning.line(Tuning.values(Tuning.Preset.RELIABLE), Tuning.Preset.RELIABLE)
        assertTrue(r, r.startsWith("Tuning: Reliable preset; "))
        assertTrue(r, "STT budget 10 s (6.0 s)" in r)
        val c = Tuning.line(Tuning.values(Tuning.Preset.FAST).with(Knob.V1, 9_000), Tuning.Preset.FAST)
        assertTrue(c, c.startsWith("Tuning: Custom (from Fast)"))
        assertEquals("Default", FineTuningSpec.summary(TuningValues.DEFAULT, null))
        assertEquals("Custom · 1 changed", FineTuningSpec.summary(TuningValues(mapOf(Knob.V1 to 8_000)), null))
        assertEquals("Tuning: STT budget 6.0 s → 9.0 s", FineTuningSpec.changeLine(Knob.A1, 6_000, 9_000))
        assertNull(FineTuningSpec.defaultNote(Knob.A1, 6_000))
        assertEquals("default 6.0 s", FineTuningSpec.defaultNote(Knob.A1, 9_000))
    }

    @Test fun prefsSaveClampResetAndApply() {
        val p = Prefs(FakeSharedPreferences())
        assertEquals(TuningValues.DEFAULT, p.tuning)
        p.setTune(Knob.V1, 50_000)
        assertEquals(10_000, p.tuning[Knob.V1])
        p.setTune(Knob.A1, 9_000)
        p.resetTuning(TuneGroup.VOICE)
        assertEquals(6_000, p.tuning[Knob.V1])
        assertEquals(9_000, p.tuning[Knob.A1])
        p.applyTuning(Tuning.values(Tuning.Preset.FAST), Tuning.Preset.FAST)
        assertEquals(Tuning.values(Tuning.Preset.FAST), p.tuning)
        assertEquals(Tuning.Preset.FAST, p.tunePreset)
        p.resetTuning()
        assertEquals(TuningValues.DEFAULT, p.tuning)
        // Burst photos keep their old key, so a 4.4.1 setting reads straight in.
        p.burstCount = 6
        assertEquals(6, p.tuning[Knob.L9])
    }

    @Test fun backupVersion2CarriesTuningAndVersion1StillRestores() {
        val p = Prefs(FakeSharedPreferences())
        p.setTune(Knob.V1, 8_000)
        p.setTune(Knob.A10, 30_000)
        p.applyTuning(p.tuning, Tuning.Preset.RELIABLE)
        val text = SettingsBackup.export(p.snapshot(), "4.5.0")
        assertTrue(text, "\"version\":2" in text)
        assertTrue(text, "\"tune.V1\":8000" in text)
        val q = Prefs(FakeSharedPreferences())
        q.restore(SettingsBackup.read(text).values)
        assertEquals(8_000, q.tuning[Knob.V1])
        assertEquals(30_000, q.tuning[Knob.A10])
        assertEquals(Tuning.Preset.RELIABLE, q.tunePreset)
        // A version 1 file restores as before (no tuning in it), and out-of-range values in a file are pulled in.
        val v1 = "{\"format\":\"p3c-settings\",\"version\":1,\"prefs\":{\"theme\":\"DARK\",\"burst_count\":9}}"
        val r = Prefs(FakeSharedPreferences())
        r.restore(SettingsBackup.read(v1).values)
        assertEquals(Prefs.Theme.DARK, r.theme)
        assertEquals(6, r.tuning[Knob.L9])
        assertEquals(TuningValues.DEFAULT.with(Knob.L9, 6), r.tuning)
        val big = "{\"format\":\"p3c-settings\",\"version\":2,\"prefs\":{\"tune.V1\":123456}}"
        val s = Prefs(FakeSharedPreferences())
        s.restore(SettingsBackup.read(big).values)
        assertEquals(10_000, s.tuning[Knob.V1])
        assertFalse(SettingsBackup.isSecret("tune.V1"))
    }

    @Test fun geminiThinkingIsWhatEachModelTakes() {
        // 3.x Flash-Lite and 3.0-3.6 Flash take "minimal"; 3.7+ Flash, Pro and Gemini 4 only "low" and up.
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3.5-flash-lite"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3.8-flash-lite"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3.6-flash"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3-flash-preview"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-3.8-flash"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-3.7-flash"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-4-flash"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-4.1-flash-lite"))
        // A budget only to ids that really are 2.5; gemini-2.5-flash is answered by 3.5 Flash-Lite now.
        assertEquals(mapOf("thinkingBudget" to 0), Thinking.config("gemini-2.5-flash-lite"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-2.5-flash"))
        // Never both fields, never a budget to 3+.
        for (m in listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-4-pro", "gemini-3-pro-preview")) {
            val c = Thinking.config(m)!!
            assertFalse(m, "thinkingBudget" in c)
            assertEquals(1, c.size)
        }
        // The transcription models don't think; Fine-tuning A5's other choices.
        assertNull(Thinking.config("gemini-3.5-transcribe"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-3.5-flash-lite", Thinking.LOW))
        assertNull(Thinking.config("gemini-3.8-flash", Thinking.MODEL_DEFAULT))
        // A refused level falls back to "low", then to nothing.
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.fallback(mapOf("thinkingLevel" to "minimal")))
        assertNull(Thinking.fallback(mapOf("thinkingLevel" to "low")))
        assertNull(Thinking.fallback(mapOf("thinkingBudget" to 0)))
    }

    @Test fun transcriptionTriesGeminisOwnModelThenFlashLite() {
        val models = listOf(
            GeminiVoice.Model("gemini-3.5-transcribe", listOf("generateContent")),
            GeminiVoice.Model("gemini-3.5-transcribe-live", listOf("bidiGenerateContent")),
            GeminiVoice.Model("gemini-3.8-flash-lite", listOf("generateContent")),
        )
        assertEquals("gemini-3.5-transcribe", GeminiVoice.pickTranscribe(models))
        assertNull(GeminiVoice.pickTranscribe(models.drop(1)))
        assertEquals("gemini-transcribe-1", GeminiVoice.pickTranscribe(listOf(GeminiVoice.Model("gemini-transcribe-1", listOf("generateContent")))))
        assertEquals("gemini-3.5-transcribe", SttPlan.model(0, "gemini-3.5-transcribe", "gemini-3.8-flash-lite", "gemini-3.8-flash", "x", false))
        assertEquals("gemini-3.8-flash-lite", SttPlan.model(0, "gemini-3.5-transcribe", "gemini-3.8-flash-lite", "gemini-3.8-flash", "x", true))
        assertEquals("gemini-3.8-flash-lite", SttPlan.model(1, "gemini-3.5-transcribe", "gemini-3.8-flash-lite", "gemini-3.8-flash", "x", false))
        assertEquals("gemini-3.8-flash", SttPlan.model(2, "gemini-3.5-transcribe", "gemini-3.8-flash-lite", null, "gemini-3.8-flash", false))
        assertEquals(AiWire.TRANSCRIBE_MODEL, SttPlan.model(0, null, null, null, "x", false))
        assertTrue(SttPlan.transcribeFailed(404)); assertTrue(SttPlan.transcribeFailed(400)); assertFalse(SttPlan.transcribeFailed(503))
        // Its request: the audio alone, language and command words as vocabulary, no prompt, no thinking, no cap.
        val req = AiWire.geminiTranscribe("AIzaKEY1234567", byteArrayOf(1, 2, 3), "English", "gemini-3.5-transcribe", OggOpus.MIME)
        assertTrue(req.url.endsWith("models/gemini-3.5-transcribe:generateContent"))
        val body = req.body
        assertTrue(body, "\"audioTranscriptionConfig\"" in body && "\"customVocabulary\"" in body && "\"languageCodes\":[\"en-US\"]" in body)
        assertFalse(body, "thinkingConfig" in body || "maxOutputTokens" in body || "Transcribe exactly" in body)
        // Flash-Lite keeps the 4.4.1 request.
        val lite = AiWire.geminiTranscribe("AIzaKEY1234567", byteArrayOf(1), "English", "gemini-3.8-flash-lite", OggOpus.MIME)
        assertTrue(lite.body, "Transcribe exactly" in lite.body && "thinkingConfig" in lite.body)
    }

    @Test fun claudeCachesToolsAndSystemAndCanTurnThinkingOff() {
        val tools = AiWire.claudeTools(FnCalls.FUNCTIONS)
        val body = Json.parse(AiWire.claudeBody("claude-haiku-5-5", "SYS", listOf(AiTurn(true, "hi")), null, tools = tools, effort = "low",
            cache = true, thinkingOff = true)) as Map<*, *>
        val sys = body["system"] as List<*>
        assertEquals(mapOf("type" to "ephemeral"), (sys[0] as Map<*, *>)["cache_control"])
        val t = body["tools"] as List<*>
        assertEquals(mapOf("type" to "ephemeral"), (t.last() as Map<*, *>)["cache_control"])
        assertNull((t.first() as Map<*, *>)["cache_control"])
        assertEquals(mapOf("type" to "disabled"), body["thinking"])
        val plain = Json.parse(AiWire.claudeBody("claude-haiku-5-5", "SYS", listOf(AiTurn(true, "hi")), null)) as Map<*, *>
        assertEquals("SYS", plain["system"])
        assertNull(plain["thinking"])
        assertEquals("cache read 3120 tokens, cached 12", AiWire.claudeCacheNote(mapOf("cache_read_input_tokens" to 3120, "cache_creation_input_tokens" to 12)))
        assertNull(AiWire.claudeCacheNote(mapOf("input_tokens" to 5)))
        val cs = ClaudeStream()
        cs.feed("{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":9,\"cache_read_input_tokens\":3000}}}")
        assertEquals("cache read 3000 tokens", AiWire.claudeCacheNote(cs.usage))
        assertEquals("low", ClaudeEffort.forVoice("claude-haiku-5-5", 0))
        assertEquals("medium", ClaudeEffort.forVoice("claude-haiku-5-5", 1))
        assertNull(ClaudeEffort.forVoice("claude-haiku-5-5", 2))
    }

    @Test fun keepAwakeTicksWhileTheMicStreams() {
        assertEquals(listOf(2_000L, 4_000L, 6_000L), KeepAwake.ticks(7_000, 2_000))
        assertTrue(KeepAwake.ticks(7_000, 0).isEmpty())
        assertTrue(KeepAwake.due(streaming = true, current = true, linked = true))
        assertFalse(KeepAwake.due(streaming = false, current = true, linked = true))
        assertFalse(KeepAwake.due(streaming = true, current = false, linked = true)) // a newer stream took over
        assertFalse(KeepAwake.due(streaming = true, current = true, linked = false))
        assertTrue(KeepAwake.skip(1)); assertFalse(KeepAwake.skip(0))
        assertEquals(2_000, Knob.C7.default)
    }

    @Test fun tunableRulesKeepTheir441BehaviourAtDefaults() {
        assertEquals(2_000L, GeminiStt.minTry(6_000))
        assertEquals(1_000L, GeminiStt.minTry(2_000))
        assertEquals(1_500, Vad.packetCap(20_000))
        assertFalse(MicCooldown.coolingDown(-2, 100, 50, 200, restMs = 0)) // Off tries it every time
        assertTrue(MicCooldown.coolingDown(-2, 100, 50, 200))
        assertTrue(ChatStall.stalled(false, true, 0, 0, 3_000, stallMs = 2_000))
        assertFalse(ChatStall.stalled(false, true, 0, 0, 3_000))
        assertEquals(2_000L, DropRecovery.backoffMs(0, 1))
        assertEquals(1_000L, DropRecovery.backoffMs(0, 0))
        assertEquals(120_000L, DropRecovery.backoffMs(9, 2))
        assertEquals(0L, KeepAlive.headerGuardMs(6_000, 0))
        assertEquals(KeepAlive.GUARD_MS, KeepAlive.headerGuardMs(6_000))
        assertTrue(KeepAlive.stale(1, 6_000, staleMs = 5_000))
        assertFalse(KeepAlive.stale(1, 6_000))
        val strict = BargeIn.tuned(3, 500)
        val sens = BargeIn.tuned(1, 500)
        // The same 9 dB-over-echo voice fires Sensitive and Normal but not Strict.
        fun fires(b: BargeIn): Boolean { repeat(30) { b.feed(-40.0, null, 0.1, 10.0) }; var f = false; repeat(12) { f = b.feed(-31.0, null, 0.1, 10.0) }; return f }
        assertTrue(fires(sens)); assertTrue(fires(BargeIn.tuned(2, 500))); assertFalse(fires(strict))
        assertEquals(700L, EchoGate(null, 700).tailMs)
        assertEquals(DeviceCheck.waitMs(DeviceCheck.Auto.RECONNECT), 180_000L)
        assertEquals(DeviceCheck.waitMs(DeviceCheck.Auto.RECONNECT, 60_000), 120_000L)
    }
}
