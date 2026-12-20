package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Settings › Advanced › Fine-tuning: defaults, clamping, the 9 rows and the fixed values (4.6.0), backup and the line. */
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
        assertEquals(12_000, d[Knob.L6])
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
        assertEquals(400, Tuning.logLines(d))
        assertEquals(80, Tuning.reportLines(d))
        assertEquals(2_000, Tuning.logLines(d.with(Knob.G3, 2)))
        assertEquals(300, Tuning.reportLines(d.with(Knob.G3, 2)))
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
        assertEquals(2_000, Knob.V2.clamp(99_000))
        assertEquals(500, Knob.V2.clamp(-5))
        assertEquals(1_000, Knob.V2.clamp(960))
        assertEquals(30_000, Knob.A10.clamp(29_000)) // nearest option
        assertEquals(0, Knob.A10.clamp(4_000))
        assertEquals(1, Knob.B7.clamp(7))
        assertTrue(TuningValues(mapOf(Knob.V2 to 900)).changed.isEmpty())
        assertEquals(16, Knob.L14.clamp(15))
    }

    @Test fun nineRowsAndEverythingElseFixed() {
        // 4.6.0 (Rick: "make the settings count"): 9 rows; 4.5.0 had 74.
        assertEquals(listOf("V2", "V17", "V20", "L12", "L13", "L14", "A10", "B7", "G3"), Knob.rows.map { it.name })
        assertTrue(Knob.rows.size in 8..12)
        // A fixed value never moves: not through the values, not clamped, not through prefs.
        val fixed = Knob.values().filter { !it.user }
        assertTrue(fixed.size > 50)
        for (k in fixed) assertEquals(k.name, k.default, TuningValues(mapOf(k to k.default + 1_000)).get(k))
        assertEquals(TuningValues.DEFAULT, TuningValues(mapOf(Knob.V1 to 8_000, Knob.A1 to 10_000)))
        // The new defaults: a new photo for "what am I looking at", live view sharpened, 12 pictures in a Sharp shot.
        val d = TuningValues.DEFAULT
        assertEquals(1, d[Knob.L12]); assertTrue(d.on(Knob.L13)); assertEquals(12, d[Knob.L14])
        // Every row's default is inside its range and one of its options.
        for (k in Knob.rows) {
            assertEquals(k.name, k.default, k.clamp(k.default))
            if (k.isChoice) assertTrue(k.name, k.options.any { it.first == k.default })
            assertTrue(k.name, k.label.isNotBlank())
        }
    }

    @Test fun theLineNamesOnlyChangedRows() {
        assertEquals("Tuning: all defaults", Tuning.line(TuningValues.DEFAULT))
        val r = Tuning.line(TuningValues(mapOf(Knob.L13 to 0, Knob.L14 to 16)))
        assertEquals("Tuning: 2 changed from defaults: sharpen live view Off (On), sharp shot pictures 16 pictures (12 pictures)", r)
        assertEquals("Defaults", FineTuningSpec.summary(TuningValues.DEFAULT))
        assertEquals("1 changed", FineTuningSpec.summary(TuningValues(mapOf(Knob.V20 to 1))))
        assertEquals("Tuning: mic beep Off → On", FineTuningSpec.changeLine(Knob.V20, 0, 1))
        assertNull(FineTuningSpec.defaultNote(Knob.V2, 900))
        assertEquals("default 0.9 s", FineTuningSpec.defaultNote(Knob.V2, 1_200))
    }

    @Test fun prefsSaveClampAndReset() {
        val p = Prefs(FakeSharedPreferences())
        assertEquals(TuningValues.DEFAULT, p.tuning)
        p.setTune(Knob.V2, 50_000)
        assertEquals(2_000, p.tuning[Knob.V2])
        p.setTune(Knob.V1, 9_000) // fixed: ignored
        assertEquals(6_000, p.tuning[Knob.V1])
        p.setTune(Knob.L13, 0)
        assertFalse(p.tuning.on(Knob.L13))
        p.resetTuning()
        assertEquals(TuningValues.DEFAULT, p.tuning)
        assertEquals(4, p.burstCount)
    }

    @Test fun whatA450PhoneSavedForRowsThatAreGoneIsDropped() {
        val sp = FakeSharedPreferences()
        sp.edit().putInt("tune.V1", 8_000).putInt("tune.V2", 1_200).putString("tune.preset", "RELIABLE")
            .putBoolean("live_sharpen_live", true).putInt("burst_count", 6).putBoolean("theme_x", true).apply()
        val p = Prefs(sp)
        p.dropRemovedTuning()
        assertFalse(sp.contains("tune.V1")); assertFalse(sp.contains("tune.preset")); assertFalse(sp.contains("live_sharpen_live"))
        assertFalse(sp.contains("burst_count"))
        assertEquals(1_200, p.tuning[Knob.V2]) // a row keeps its value
        assertTrue(sp.contains("theme_x"))
    }

    @Test fun backupCarriesTheRowsAndOld450FilesStillRestore() {
        val p = Prefs(FakeSharedPreferences())
        p.setTune(Knob.V2, 1_200)
        p.setTune(Knob.A10, 30_000)
        val text = SettingsBackup.export(p.snapshot(), "4.6.0")
        assertTrue(text, "\"version\":2" in text)
        assertTrue(text, "\"tune.V2\":1200" in text)
        val q = Prefs(FakeSharedPreferences())
        q.restore(SettingsBackup.read(text).values)
        assertEquals(1_200, q.tuning[Knob.V2])
        assertEquals(30_000, q.tuning[Knob.A10])
        // A 4.5.0 file: its fixed values, preset and removed switches are ignored; its rows (pulled into range) restore.
        val old = "{\"format\":\"p3c-settings\",\"version\":2,\"prefs\":{\"theme\":\"DARK\",\"tune.V1\":8000,\"tune.preset\":\"RELIABLE\"," +
            "\"tune.V2\":123456,\"burst_count\":9,\"live_sharpen\":true,\"enhance_strength\":0.8,\"live_sharpen_live\":true,\"live_burst\":true}}"
        val read = SettingsBackup.read(old)
        assertEquals(7, read.ignored)
        val r = Prefs(FakeSharedPreferences())
        r.restore(read.values)
        assertEquals(Prefs.Theme.DARK, r.theme)
        assertEquals(2_000, r.tuning[Knob.V2])
        assertEquals(TuningValues.DEFAULT.with(Knob.V2, 2_000), r.tuning)
        // A version 1 file still restores.
        val v1 = "{\"format\":\"p3c-settings\",\"version\":1,\"prefs\":{\"theme\":\"LIGHT\",\"burst_count\":9}}"
        val s1 = Prefs(FakeSharedPreferences())
        s1.restore(SettingsBackup.read(v1).values)
        assertEquals(Prefs.Theme.LIGHT, s1.theme)
        assertFalse(SettingsBackup.isSecret("tune.V2"))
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
