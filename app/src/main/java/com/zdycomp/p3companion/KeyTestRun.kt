package com.zdycomp.p3companion

/**
 * 4.4.0: "Test both keys" (AI setup, Settings › Advanced) and the Device check's key step. Blocking: call it off the
 * main thread. Each saved key gets a tiny text request; Claude also gets the voice assistant's tool request ("Open the
 * gallery" with the app's 12 functions, which must come back as open_screen); Gemini also gets a 2 s clip on the
 * transcription path (the same model, cap, time limit and stage log as a voice turn). Keys are never logged.
 */
object KeyTestRun {
    /**
     * 4.5.0: [ogg] is the last glasses question's own Ogg Opus ([VoiceClips.lastOgg]); with none, a 2 s tone is encoded
     * to Ogg Opus on the phone. Voice turns send Ogg Opus, so K1 checks Gemini takes it, not only WAV.
     */
    fun run(prefs: Prefs, log: (String) -> Unit = {}, ogg: ByteArray? = null): List<KeyTest.Check> {
        val out = ArrayList<KeyTest.Check>()
        val claude = prefs.aiKey(AiProvider.CLAUDE)
        val gem = prefs.aiKey(AiProvider.GEMINI)

        fun timed(item: String, model: String?, key: String, block: () -> String): KeyTest.Check {
            val t0 = System.currentTimeMillis()
            val r = runCatching(block)
            val ms = System.currentTimeMillis() - t0
            return r.fold(
                { KeyTest.Check(item, model, true, ms, AiWire.redact(it, key)) },
                { e ->
                    val code = (e as? AiException)?.httpCode?.takeIf { it != 0 }
                    val detail = (e as? AiException)?.detail
                    KeyTest.Check(item, model, false, ms, AiWire.redact(
                        (code?.let { if (it == GeminiStt.TIMEOUT_CODE) "app time limit: " else "HTTP $it: " } ?: "") + (e.message ?: e.javaClass.simpleName) +
                            (detail?.let { " [$it]" } ?: ""), key))
                },
            )
        }

        if (claude != null) {
            val m = prefs.aiModel(AiProvider.CLAUDE)
            out += timed(KeyTest.CLAUDE_TEXT, m, claude) {
                val a = AiClient.ask(AiProvider.CLAUDE, claude, m, "Reply with the single word OK.", listOf(AiTurn(true, "Say OK.")), fast = true)
                "answered \"${a.take(40)}\""
            }
            out += timed(KeyTest.CLAUDE_TOOLS, m, claude) {
                val ans = AiClient.askWithTools(claude, m, FnCalls.toolsPrompt(prefs.replyLanguage), listOf(AiTurn(true, KeyTest.TOOL_QUESTION)),
                    functions = FnCalls.FUNCTIONS, provider = AiProvider.CLAUDE) {}
                if (!KeyTest.toolOk(ans.calls)) throw AiException("Claude didn't call open_screen(name=gallery): " +
                    ans.calls.joinToString { FnCalls.describe(it) }.ifEmpty { "it answered \"${ans.text.take(60)}\"" })
                "chose " + ans.calls.joinToString { FnCalls.describe(it).removePrefix("AI chose: ") }
            }
        }
        if (gem != null) {
            runCatching { AiClient.refreshGeminiModels(prefs) }
            val m = prefs.aiModel(AiProvider.GEMINI)
            out += timed(KeyTest.GEMINI_TEXT, m, gem) {
                val a = AiClient.ask(AiProvider.GEMINI, gem, m, "Reply with the single word OK.", listOf(AiTurn(true, "Say OK.")), fast = true)
                "answered \"${a.take(40)}\""
            }
            val sm = SttPlan.model(Tuning.now[Knob.A4], prefs.geminiTranscribeAuto, prefs.geminiSttAuto, prefs.geminiTextAuto, m, false)
            val stages = java.util.Collections.synchronizedList(ArrayList<String>())
            val c = timed(KeyTest.GEMINI_AUDIO, sm, gem) {
                val t = AiClient.transcribe(gem, KeyTest.toneWav(), "English", sm, "audio/wav", Tuning.ms(Knob.A1), 2_000) { stages += it }
                "2 s tone as WAV, heard " + (t?.let { "\"$it\"" } ?: "no speech")
            }
            out += c.copy(detail = c.detail + stages.joinToString("") { "; stages: $it" })
            // 4.5.0: the same path with Ogg Opus (what every glasses voice turn sends).
            val (oggBytes, what) = ogg?.let { it to "your last glasses question" } ?: (OpusSynth.toneOgg(2_000)?.let { it to "a 2 s tone" } ?: (null to ""))
            if (oggBytes == null) out += KeyTest.Check(KeyTest.GEMINI_OGG, sm, false, 0, "this phone can't make an Ogg Opus clip and no glasses question was recorded yet")
            else {
                val st2 = java.util.Collections.synchronizedList(ArrayList<String>())
                val o = timed(KeyTest.GEMINI_OGG, sm, gem) {
                    val t = AiClient.transcribe(gem, oggBytes, prefs.replyLanguage, sm, OggOpus.MIME, Tuning.ms(Knob.A1), 2_000) { st2 += it }
                    "$what as Ogg Opus (${(oggBytes.size + 1023) / 1024} KB), heard " + (t?.let { "\"${it.take(60)}\"" } ?: "no speech")
                }
                out += o.copy(detail = o.detail + st2.joinToString("") { "; stages: $it" })
            }
        }
        out.forEach { log("Test both keys: " + KeyTest.line(it)) }
        return out
    }
}
