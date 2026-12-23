package com.zdycomp.p3companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 4.4.0: voice with both keys. Rick's three items each have their own routing test (voice chat, the voice assistant,
 * the Claude link), plus provider routing, Claude tool use, the Ogg passthrough, the STT time limit and fallback, no
 * call audio in the voice route, the stale-connection guard, "Test both keys" and the Device check lines.
 */
class Voice440Test {

    private fun prefs(gemini: Boolean, claude: Boolean, from: AnswersFrom = AnswersFrom.AUTO) = Prefs(FakeSharedPreferences()).apply {
        if (gemini) setAiKey(AiProvider.GEMINI, "AIzaTESTKEY123456")
        if (claude) setAiKey(AiProvider.CLAUDE, "sk-ant-TESTKEY123456")
        answersFrom = from
    }

    // ---------------- provider routing ----------------

    @Test fun bothKeysClaudeAnswersGeminiTranscribes() {
        assertEquals(AiProvider.CLAUDE, AiRoute.answers(AnswersFrom.AUTO, hasGemini = true, hasClaude = true))
        assertTrue(AiRoute.geminiTranscribes(true))
        val p = prefs(gemini = true, claude = true)
        assertEquals(AiProvider.CLAUDE, p.aiProvider)
        assertEquals("sk-ant-TESTKEY123456", p.aiKey())
        assertTrue(AiRoute.line(p.answersFrom, true, true).startsWith("Claude answers"))
        assertTrue(AiRoute.line(p.answersFrom, true, true).contains("Gemini writes down the glasses' mic"))
    }

    @Test fun oneKeyDoesEverythingItCan() {
        assertEquals(AiProvider.GEMINI, AiRoute.answers(AnswersFrom.AUTO, hasGemini = true, hasClaude = false))
        assertEquals(AiProvider.CLAUDE, AiRoute.answers(AnswersFrom.AUTO, hasGemini = false, hasClaude = true))
        assertNull(AiRoute.answers(AnswersFrom.AUTO, hasGemini = false, hasClaude = false))
        assertFalse(AiRoute.geminiTranscribes(false))
        assertTrue(AiRoute.line(AnswersFrom.AUTO, false, true).contains("the phone's recognizer listens"))
        assertEquals(AiProvider.GEMINI, prefs(gemini = true, claude = false).aiProvider)
        assertEquals(AiProvider.CLAUDE, prefs(gemini = false, claude = true).aiProvider)
        // No key: Gemini is named (the key nudge), and no key is returned.
        val none = prefs(gemini = false, claude = false)
        assertEquals(AiProvider.GEMINI, none.aiProvider)
        assertNull(none.aiKey())
    }

    @Test fun answersFromOverride() {
        assertEquals(AiProvider.GEMINI, AiRoute.answers(AnswersFrom.GEMINI, hasGemini = true, hasClaude = true))
        assertEquals(AiProvider.CLAUDE, AiRoute.answers(AnswersFrom.CLAUDE, hasGemini = true, hasClaude = true))
        // The override needs its key; without it the other key answers.
        assertEquals(AiProvider.CLAUDE, AiRoute.answers(AnswersFrom.GEMINI, hasGemini = false, hasClaude = true))
        assertEquals(AiProvider.GEMINI, AiRoute.answers(AnswersFrom.CLAUDE, hasGemini = true, hasClaude = false))
        assertEquals(AiProvider.GEMINI, prefs(gemini = true, claude = true, from = AnswersFrom.GEMINI).aiProvider)
        // The old setter sets the override.
        val p = prefs(gemini = true, claude = true)
        p.aiProvider = AiProvider.GEMINI
        assertEquals(AnswersFrom.GEMINI, p.answersFrom)
        // Settings › Advanced row.
        assertEquals(SettingsSpec.Effect.REFRESH, SettingsSpec.set(p, SettingsSpec.ANSWERS_FROM, "AUTO"))
        assertEquals(AnswersFrom.AUTO, p.answersFrom)
        assertEquals(SettingsSpec.Effect.NONE, SettingsSpec.set(p, SettingsSpec.ANSWERS_FROM, "NOPE"))
        // Kept in a settings backup; the keys never are.
        val json = SettingsBackup.export(p.snapshot(), "4.4.0")
        assertTrue(json.contains("answers_from"))
        assertFalse(json.contains("sk-ant-TESTKEY123456"))
    }

    @Test fun webQuestionsGoToGeminiSearchWhenItsKeyIsSaved() {
        assertTrue(AiRoute.webSearch(hasGemini = true, webOn = true, looksCurrent = true, withPicture = false))
        assertFalse(AiRoute.webSearch(hasGemini = false, webOn = true, looksCurrent = true, withPicture = false))
        assertFalse(AiRoute.webSearch(hasGemini = true, webOn = false, looksCurrent = true, withPicture = false))
        assertFalse(AiRoute.webSearch(hasGemini = true, webOn = true, looksCurrent = false, withPicture = false))
        assertFalse(AiRoute.webSearch(hasGemini = true, webOn = true, looksCurrent = true, withPicture = true))
    }

    // ---------------- no call audio in the voice route ----------------

    @Test fun noScoInTheVoiceRoute() {
        for (ready in listOf(true, false)) for (use in listOf(true, false)) for (gem in listOf(true, false))
            for (choice in Prefs.MicChoice.values()) for (busy in listOf(true, false)) for (live in listOf(true, false))
                for (forced in listOf(null, MicRoute.PHONE, MicRoute.GLASSES_SPP, MicRoute.GLASSES_SCO)) {
                    val order = VoicePlan.micOrder(ready, use, gem, choice, busy, forced, live)
                    assertFalse("$ready $use $gem $choice $busy $live $forced: $order", MicRoute.GLASSES_SCO in order)
                    assertEquals(MicRoute.PHONE, order.last())
                }
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), VoicePlan.noSco(listOf(MicRoute.GLASSES_SCO, MicRoute.GLASSES_SPP, MicRoute.PHONE)))
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.noSco(listOf(MicRoute.GLASSES_SCO)))
        // The data-link mic waits long enough for the glasses' first sound (3.5-4.5 s in the 4.3.0 log).
        assertTrue(VoicePlan.FIRST_SOUND_MS > 4_500)
    }

    // ---------------- item 1: voice chat ----------------

    @Test fun voiceChatRouting() {
        // Glasses connected, Gemini key: the warm data-link stream, written down by Gemini as Ogg Opus.
        val order = VoicePlan.micOrder(glassesReady = true, useGlasses = true, geminiKey = true, choice = Prefs.MicChoice.AUTO, phoneOnly = false)
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), order)
        assertEquals(VoicePlan.ChatMode.GLASSES_STREAM, VoicePlan.chatMode(order.first()))
        // Its fallback, and Claude-only: the phone's recognizer, turn after turn (no WAV recording).
        assertEquals(VoicePlan.ChatMode.PHONE_RECOGNIZER, VoicePlan.chatMode(order.last()))
        val claudeOnly = VoicePlan.micOrder(true, true, geminiKey = false, choice = Prefs.MicChoice.AUTO, phoneOnly = false)
        assertEquals(listOf(MicRoute.PHONE), claudeOnly)
        assertEquals(VoicePlan.ChatMode.PHONE_RECOGNIZER, VoicePlan.chatMode(claudeOnly.first()))
        // Live view open: the phone's mic, and live view stays open.
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.GLASSES, false, liveView = true))
        assertTrue(VoicePlan.phoneWhy(true, true, true, Prefs.MicChoice.AUTO, liveView = true, policyWhy = null).contains("live view"))
        // With both keys every chat turn is answered by Claude.
        assertEquals(AiProvider.CLAUDE, AiRoute.answers(AnswersFrom.AUTO, true, true))
        assertEquals(3, VoicePlan.CHAT_MISSES_TO_END)
        // The Device check line: two answers in one chat pass; an early end fails with the reason.
        val lines = listOf(
            "Voice chat on: Voice chat on · glasses mic stream",
            "Voice: Gemini wrote down 1.8 s of the glasses' audio, sent as Ogg Opus (4 KB), in 900 ms: Ogg Opus words in 880 ms",
            "AI: Anthropic Claude (claude-haiku-5-5) answered in 700 ms, with the app's 12 functions",
            "Voice: Gemini wrote down 1.2 s of the glasses' audio, sent as Ogg Opus (3 KB), in 800 ms: Ogg Opus words in 790 ms",
            "AI: Anthropic Claude (claude-haiku-5-5) answered in 650 ms, with the app's 12 functions",
        )
        assertNull(DeviceCheck.voiceChat(lines.take(3), claudeKey = true))
        val pass = DeviceCheck.voiceChat(lines, claudeKey = true)!!
        assertEquals(DeviceCheck.Verdict.PASS, pass.verdict)
        assertTrue(pass.note!!, pass.note!!.contains("2 turns answered by Anthropic Claude") && pass.note!!.contains("glasses' mic, Gemini wrote it down"))
        val ended = DeviceCheck.voiceChat(lines.take(3) + "Voice chat ended (a minute without a question) after 1 turn(s)", claudeKey = true)!!
        assertEquals(DeviceCheck.Verdict.FAIL, ended.verdict)
        assertTrue(ended.note!!.contains("a minute without a question"))
        val wrong = DeviceCheck.voiceChat(lines.map { it.replace("Anthropic Claude (claude-haiku-5-5)", "Google Gemini (gemini-3.8-flash)") }, claudeKey = true)!!
        assertEquals(DeviceCheck.Verdict.FAIL, wrong.verdict)
    }

    // ---------------- item 2: the voice assistant ----------------

    @Test fun voiceAssistantRouting() {
        // A tap: the glasses' data-link mic first, then the phone; Phone in Settings: the phone only.
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.AUTO, false))
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.PHONE, false))
        // The route policy wants the radio free (a photo coming over): the phone, unless Glasses is chosen.
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.AUTO, phoneOnly = true))
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.GLASSES, phoneOnly = true))
        // Not connected: the phone.
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.micOrder(false, true, true, Prefs.MicChoice.GLASSES, false))
        // The Device check's forced mic.
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.PHONE, false, forced = MicRoute.GLASSES_SPP))
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.AUTO, false, forced = MicRoute.PHONE))
        // Offline commands first, except the Device check's assistant step.
        assertTrue(VoicePlan.offlineFirst(commandsOn = true, skipOffline = false))
        assertFalse(VoicePlan.offlineFirst(commandsOn = true, skipOffline = true))
        assertFalse(VoicePlan.offlineFirst(commandsOn = false, skipOffline = false))
        // Claude's tool call runs through the same command runner as Gemini's.
        val plan = FnCalls.plan(listOf(FnCall("open_screen", mapOf("name" to "gallery"))))
        assertEquals(listOf(Match("nav.tab", mapOf("tab" to "GALLERY"))), plan.matches)
        // An input that couldn't be read is asked back, never guessed.
        assertNull(FnCalls.toMatches(FnCall("set_timer", mapOf(ClaudeStream.BROKEN to true))))
        // The Device check line.
        val lines = listOf("Voice mic: glasses over the data link", "Voice: Gemini wrote down 1.0 s of the glasses' audio, sent as Ogg Opus (2 KB), in 700 ms: x",
            "AI: Anthropic Claude (claude-haiku-5-5) chose open_screen in 820 ms, with the app's 12 functions")
        assertNull(DeviceCheck.voiceAssistant(lines.take(2), claudeKey = true))
        val pass = DeviceCheck.voiceAssistant(lines, claudeKey = true)!!
        assertEquals(DeviceCheck.Verdict.PASS, pass.verdict)
        assertTrue(pass.note!!, pass.note!!.startsWith("Anthropic Claude (claude-haiku-5-5) chose open_screen in 820 ms"))
        val failed = DeviceCheck.voiceAssistant(listOf("AI: Anthropic Claude (claude-haiku-5-5) failed: Anthropic Claude didn't accept your key. in 300 ms"), true)!!
        assertEquals(DeviceCheck.Verdict.FAIL, failed.verdict)
    }

    // ---------------- item 3: the Claude link ----------------

    @Test fun claudeLinkRouting() {
        val p = prefs(gemini = true, claude = true)
        assertEquals(AiProvider.CLAUDE, p.aiProvider)
        // Default model: the fast current Haiku; a saved model wins.
        assertEquals("claude-haiku-5-5", p.aiModel(AiProvider.CLAUDE))
        p.setAiModel(AiProvider.CLAUDE, "claude-sonnet-5-5")
        assertEquals("claude-sonnet-5-5", p.aiModel(AiProvider.CLAUDE))
        // The voice turn's request: the Messages API with the app's 12 functions as tools, low effort, streamed.
        val req = AiWire.buildStream(AiProvider.CLAUDE, "sk-ant-TESTKEY123456", "claude-haiku-5-5", "S", listOf(AiTurn(true, "open the gallery")),
            tools = true, opts = AiOptions(functions = FnCalls.FUNCTIONS, effort = ClaudeEffort.forVoice("claude-haiku-5-5")))
        assertEquals(AiWire.CLAUDE_URL, req.url)
        assertTrue(req.headers.contains("x-api-key" to "sk-ant-TESTKEY123456"))
        assertFalse(req.body.contains("sk-ant-TESTKEY123456"))
        val body = Json.parse(req.body) as Map<*, *>
        assertEquals(true, body["stream"])
        assertEquals(mapOf("effort" to "low"), body["output_config"])
        val tools = body["tools"] as List<*>
        assertEquals(12, tools.size)
        val open = tools.map { it as Map<*, *> }.first { it["name"] == "open_screen" }
        assertEquals("object", (open["input_schema"] as Map<*, *>)["type"])
        assertNull(open["parameters"])
        assertNull(body["tool_choice"])
        // Key checks and the Device check line.
        val ok = listOf(KeyTest.Check(KeyTest.CLAUDE_TEXT, "claude-haiku-5-5", true, 600, "answered \"OK\""),
            KeyTest.Check(KeyTest.CLAUDE_TOOLS, "claude-haiku-5-5", true, 800, "chose open_screen name=gallery"))
        assertEquals(DeviceCheck.Verdict.PASS, DeviceCheck.claudeLink(ok, true, emptyList()).verdict)
        val voice = listOf("AI: Anthropic Claude (claude-haiku-5-5) answered in 700 ms", "AI: Google Gemini (gemini-3.8-flash) answered in 900 ms, with Google Search")
        assertTrue(DeviceCheck.claudeLink(ok, true, voice).note!!.contains("1 voice turn(s) answered by Claude"))
        assertEquals(DeviceCheck.Verdict.FAIL, DeviceCheck.claudeLink(ok, true, listOf("AI: Google Gemini (gemini-3.8-flash) answered in 900 ms")).verdict)
        val bad = ok.take(1) + KeyTest.Check(KeyTest.CLAUDE_TOOLS, "claude-haiku-5-5", false, 300, "HTTP 401: Anthropic Claude didn't accept your key.")
        val r = DeviceCheck.claudeLink(bad, true, emptyList())
        assertEquals(DeviceCheck.Verdict.FAIL, r.verdict)
        assertTrue(r.note!!.contains("HTTP 401"))
        assertEquals(DeviceCheck.Verdict.SKIPPED, DeviceCheck.claudeLink(emptyList(), false, emptyList()).verdict)
        val v3 = DeviceCheck.STEPS.first { it.id == "V3" }
        assertEquals("not set up (no Claude key)", DeviceCheck.skipReason(v3, connected = true, geminiVoiceReady = false, claudeKey = false))
        assertTrue(DeviceCheck.setupSkip(v3, "not set up (no Claude key)"))
    }

    // ---------------- Claude tool use: request and response ----------------

    @Test fun claudeToolsComeFromTheSameDeclarations() {
        val tools = AiWire.claudeTools(FnCalls.declarations(setOf(Experiment.FLASHLIGHT)))
        assertEquals(FnCalls.names + "set_flashlight", tools.map { it["name"] })
        tools.forEach { t -> assertTrue(t.keys == setOf("name", "description", "input_schema")) }
        // Plain (non-tool) Claude requests are unchanged: no tools, no effort.
        val plain = Json.parse(AiWire.build(AiProvider.CLAUDE, "sk-ant-KEY123456", "claude-haiku-5-5", "S", listOf(AiTurn(true, "q"))).body) as Map<*, *>
        assertNull(plain["tools"]); assertNull(plain["output_config"])
    }

    @Test fun claudeStreamWithToolUse() {
        val st = ClaudeStream()
        val ev = ArrayList<AiWire.StreamEvent>()
        listOf(
            """{"type":"message_start","message":{"id":"msg_1"}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Opening it."}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_1","name":"set_timer","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"sec"}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"onds\": 90}"}}""",
            """{"type":"content_block_stop","index":1}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
        ).forEach { ev += st.feed(it) }
        assertEquals(AiWire.StreamEvent.Text("Opening it."), ev[0])
        val call = (ev[1] as AiWire.StreamEvent.Call).call
        assertEquals("set_timer", call.name)
        assertEquals(90L, call.args["seconds"])
        assertEquals(listOf(Match("util.timer", mapOf("dur" to "90"))), FnCalls.toMatches(call))
        assertEquals(AiWire.StreamEvent.Stop("tool_use"), ev[2])
        // A tool call with no arguments, and one cut off mid-JSON (asked back, never run).
        val st2 = ClaudeStream()
        st2.feed("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t","name":"save_clip","input":{}}}""")
        assertEquals(FnCall("save_clip", emptyMap()), (st2.feed("""{"type":"content_block_stop","index":0}""").single() as AiWire.StreamEvent.Call).call)
        st2.feed("""{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"u","name":"set_timer","input":{}}}""")
        st2.feed("""{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"seconds\": 9"}}""")
        val cut = (st2.feed("""{"type":"content_block_stop","index":1}""").single() as AiWire.StreamEvent.Call).call
        assertNull(FnCalls.toMatches(cut))
        // Errors and refusals.
        assertEquals(AiWire.StreamEvent.Failed("Anthropic Claude is busy right now. Try again in a moment."),
            ClaudeStream().feed("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""").single())
        assertTrue(ClaudeStream().feed("""{"type":"message_delta","delta":{"stop_reason":"refusal"}}""").single() is AiWire.StreamEvent.Failed)
        // The stateless reader still gives text.
        assertEquals(listOf(AiWire.StreamEvent.Text("hi")),
            AiWire.parseStreamData(AiProvider.CLAUDE, """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}"""))
    }

    @Test fun claudeWholeAnswerWithToolUse() {
        val body = """{"content":[{"type":"text","text":"Sure."},{"type":"tool_use","id":"toolu_9","name":"open_screen","input":{"name":"gallery"}}],"stop_reason":"tool_use"}"""
        assertEquals(listOf(FnCall("open_screen", mapOf("name" to "gallery"))), AiWire.parseClaudeCalls(body))
        assertEquals("Sure.", AiWire.parseClaudeText(body))
        assertTrue(KeyTest.toolOk(AiWire.parseClaudeCalls(body)))
        assertFalse(KeyTest.toolOk(listOf(FnCall("open_screen", mapOf("name" to "settings")))))
        assertEquals(emptyList<FnCall>(), AiWire.parseClaudeCalls("""{"content":[{"type":"text","text":"Hi"}]}"""))
        assertEquals("", AiWire.parseClaudeText("""{"content":[{"type":"tool_use","id":"a","name":"x","input":{}}]}"""))
    }

    @Test fun claudeEffortOnlyWhereTheModelTakesIt() {
        assertEquals("low", ClaudeEffort.forVoice("claude-haiku-5-5"))
        assertEquals("low", ClaudeEffort.forVoice("claude-sonnet-5-5"))
        assertEquals("low", ClaudeEffort.forVoice("claude-opus-4-8"))
        assertEquals("low", ClaudeEffort.forVoice("claude-sonnet-4-6"))
        assertNull(ClaudeEffort.forVoice("claude-haiku-4-5"))
        assertNull(ClaudeEffort.forVoice("claude-sonnet-4-5"))
        assertNull(ClaudeEffort.forVoice("something-else"))
        assertTrue(ClaudeEffort.refused(400, """{"error":{"message":"output_config.effort: not supported"}}"""))
        assertFalse(ClaudeEffort.refused(400, "bad image"))
        assertFalse(ClaudeEffort.refused(500, "effort"))
    }

    // ---------------- Ogg passthrough ----------------

    @Test fun oggPassthroughFramingAndRequest() {
        // 150 of the glasses' own 40-byte SILK-WB packets (3 s): pages of 50, CRCs right, BOS then EOS, granules at 48 kHz.
        val packets = (0 until 150).map { i -> ByteArray(40) { j -> (if (j == 0) 0x4B else (i * 7 + j)).toByte() } }
        val ogg = OggOpus.build(packets)
        val pages = OggOpus.parse(ogg)
        assertEquals(5, pages.size)
        assertTrue(pages.all { it.crcOk })
        assertEquals(0x02, pages[0].flags)
        assertEquals("OpusHead", String(pages[0].packets[0].copyOfRange(0, 8), Charsets.US_ASCII))
        assertEquals("OpusTags", String(pages[1].packets[0].copyOfRange(0, 8), Charsets.US_ASCII))
        assertEquals(0x04, pages.last().flags and 0x04)
        assertEquals(150L * 960, pages.last().granule)
        assertEquals((0..4).toList(), pages.map { it.sequence })
        val back = pages.drop(2).flatMap { it.packets }
        assertEquals(150, back.size)
        back.zip(packets).forEach { (a, b) -> assertArrayEquals("the exact bits the glasses made", b, a) }
        // The request carries those bytes as audio/ogg, never re-encoded to WAV.
        val req = AiWire.geminiTranscribe("AIzaKEY1234567", ogg, "English", "gemini-3.5-flash-lite", OggOpus.MIME, Thinking.config("gemini-3.5-flash-lite"),
            SttPlan.maxOutputTokens(3_000))
        val root = Json.parse(req.body) as Map<*, *>
        val parts = ((root["contents"] as List<*>)[0] as Map<*, *>)["parts"] as List<*>
        val inline = (parts[0] as Map<*, *>)["inline_data"] as Map<*, *>
        assertEquals("audio/ogg", inline["mime_type"])
        assertArrayEquals(ogg, Base64.getDecoder().decode(inline["data"] as String))
        assertFalse(req.body.contains("audio/wav"))
    }

    // ---------------- transcription: request shape, time limit and fallback ----------------

    @Test fun transcriptionRequestIsCappedAndQuick() {
        // Gemini 3: no temperature 0 (it can loop below its default), thinking minimal, a small answer cap.
        val g3 = SttPlan.generationConfig("gemini-3.8-flash-lite", Thinking.config("gemini-3.8-flash-lite"), SttPlan.maxOutputTokens(2_000))
        assertNull(g3["temperature"])
        assertEquals(96, g3["maxOutputTokens"])
        assertEquals(mapOf("thinkingLevel" to "minimal"), g3["thinkingConfig"])
        // Gemini 2.5: temperature 0 and no thinking budget.
        val g25 = SttPlan.generationConfig("gemini-2.5-flash-lite", Thinking.config("gemini-2.5-flash-lite"), 64)
        assertEquals(0, g25["temperature"])
        assertEquals(mapOf("thinkingBudget" to 0), g25["thinkingConfig"])
        assertEquals(64, SttPlan.maxOutputTokens(0))
        assertEquals(400, SttPlan.maxOutputTokens(60_000))
        // The fastest suitable model: Flash-Lite from discovery, else the chat model, else the built-in one (4.7.0: hydrogen).
        val models = listOf(GeminiVoice.Model("gemini-3.8-flash", listOf("generateContent")), GeminiVoice.Model("gemini-3.8-flash-lite", listOf("generateContent")),
            GeminiVoice.Model("gemini-3.9-flash-lite-preview", listOf("generateContent")), GeminiVoice.Model("gemini-3.8-flash-lite-tts", listOf("generateContent")))
        assertEquals("gemini-3.8-flash-lite", GeminiVoice.pickLite(models))
        assertEquals("gemini-3.8-flash", GeminiVoice.pickText(models))
        assertNull(GeminiVoice.pickLite(models.take(1)))
        assertEquals("gemini-3.8-flash-lite", SttPlan.model("gemini-3.8-flash-lite", "gemini-3.8-flash"))
        assertEquals("gemini-3.8-flash", SttPlan.model(null, "gemini-3.8-flash"))
        assertEquals(AiWire.TRANSCRIBE_MODEL, SttPlan.model(null, null))
        assertEquals("gemini-4-hydrogen", AiWire.TRANSCRIBE_MODEL) // 4.7.0: gemini-2.5-flash-lite is retired
        assertFalse(GeminiVoice.deprecated(AiWire.TRANSCRIBE_MODEL))
        // The stage log reads Google's finish reason and token counts.
        assertEquals("STOP, 9 out, 0 thinking, 120 in", AiWire.transcriptMeta(
            """{"candidates":[{"content":{"parts":[{"text":"hi"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":9}}"""))
        assertEquals("MAX_TOKENS, 96 out, 0 thinking", AiWire.transcriptMeta("""{"candidates":[{"finishReason":"MAX_TOKENS"}],"usageMetadata":{"candidatesTokenCount":96}}"""))
    }

    @Test fun sttTimeoutFallsBackToThePhoneRecognizer() {
        var now = 0L
        val sent = ArrayList<Pair<GeminiStt.Format, Long>>()
        // Out of time: one Ogg try with the whole 6 s, no WAV, then the phone's recognizer.
        val slow = GeminiStt.run(true, { now }, { now += it }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { f, limit ->
            sent += f to limit; now += limit; Result.failure(AiException("Google Gemini didn't answer within 6 s (the app's own time limit).", GeminiStt.TIMEOUT_CODE))
        }
        assertEquals(listOf(GeminiStt.Format.OGG to SttPlan.BUDGET_MS), sent)
        assertTrue(slow.totalMs <= SttPlan.BUDGET_MS)
        assertEquals(SttPlan.Next.PHONE_RECOGNIZER, SttPlan.after(slow.text))
        assertTrue(SttPlan.why(slow), SttPlan.why(slow).contains("the app's own time limit, not an error from Google"))
        // Busy: asked again once after 1 s inside the 6 s, then the phone.
        now = 0L; sent.clear()
        val busy = GeminiStt.run(true, { now }, { now += it }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { f, limit ->
            sent += f to limit; now += 400; Result.failure(AiException("busy", 503))
        }
        assertEquals(listOf(GeminiStt.Format.OGG, GeminiStt.Format.OGG), sent.map { it.first })
        assertEquals(SttPlan.BUDGET_MS - 1_400, sent[1].second)
        assertEquals(SttPlan.Next.PHONE_RECOGNIZER, SttPlan.after(busy.text))
        assertTrue(SttPlan.why(busy).contains("HTTP 503 from Google"))
        // Refused or empty: 4.4.1 sends the decoded clip once as WAV inside the same 6 s; still nothing: the phone listens.
        now = 0L; sent.clear()
        val empty = GeminiStt.run(true, { now }, { now += it }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { f, _ -> sent += f to 0; now += 500; Result.success(null) }
        assertEquals(listOf(GeminiStt.Format.OGG, GeminiStt.Format.WAV), sent.map { it.first })
        assertEquals(SttPlan.Next.PHONE_RECOGNIZER, SttPlan.after(empty.text))
        assertTrue(SttPlan.why(empty).contains("no words"))
        // Words: used.
        val words = GeminiStt.run(true, { 0L }, { }, totalMs = SttPlan.BUDGET_MS, allowWav = false) { _, _ -> Result.success("open the gallery") }
        assertEquals(SttPlan.Next.USE_WORDS, SttPlan.after(words.text))
        assertEquals("open the gallery", words.text)
        assertEquals(6_000L, SttPlan.BUDGET_MS)
    }

    @Test fun staleConnectionsAreNotReused() {
        assertTrue(KeepAlive.stale(0L, 5_000))
        assertFalse(KeepAlive.stale(1_000, 8_000))
        assertTrue(KeepAlive.stale(1_000, 1_000 + KeepAlive.STALE_MS + 1))
        assertTrue("a clock that went back", KeepAlive.stale(10_000, 5_000))
        // The header guard: only on requests with room for a second try on a fresh connection.
        assertEquals(KeepAlive.GUARD_MS, KeepAlive.headerGuardMs(SttPlan.BUDGET_MS))
        assertEquals(0L, KeepAlive.headerGuardMs(4_000))
        assertEquals(0L, KeepAlive.headerGuardMs(0))
        assertTrue(KeepAlive.GUARD_MS < SttPlan.BUDGET_MS - 1_000)
        assertTrue(KeepAlive.CLAUDE_WARM_URL.startsWith("https://api.anthropic.com"))
    }

    // ---------------- Test both keys ----------------

    @Test fun keyTestLinesAndResult() {
        val c = KeyTest.Check(KeyTest.GEMINI_AUDIO, "gemini-3.8-flash-lite", false, 6_000, "app time limit: Google Gemini didn't answer within 6 s")
        assertEquals("FAIL Gemini transcription (gemini-3.8-flash-lite): 6000 ms, app time limit: Google Gemini didn't answer within 6 s", KeyTest.line(c))
        val ok = KeyTest.Check(KeyTest.GEMINI_TEXT, "gemini-3.8-flash", true, 700, "answered \"OK\"")
        assertEquals(DeviceCheck.Verdict.FAIL, KeyTest.keysResult(listOf(ok, c)).verdict)
        assertEquals(DeviceCheck.Verdict.PASS, KeyTest.keysResult(listOf(ok)).verdict)
        assertEquals(DeviceCheck.Verdict.SKIPPED, KeyTest.keysResult(emptyList()).verdict)
        assertEquals("No AI key saved.", KeyTest.summary(emptyList()))
        // The test clip: 2 s of 16 kHz mono WAV.
        val wav = KeyTest.toneWav()
        assertEquals(44 + 2 * 16_000 * 2, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
    }

    // ---------------- Gemini's voice: 429 is busy, not billing ----------------

    @Test fun geminiVoiceRateLimitIsNotBilling() {
        val msg = AiWire.errorMessage(AiProvider.GEMINI, 429, """{"error":{"code":429,"message":"Resource has been exhausted (e.g. check quota).","status":"RESOURCE_EXHAUSTED"}}""")
        val detail = AiWire.errorDetail("""{"error":{"code":429,"message":"Resource has been exhausted (e.g. check quota).","status":"RESOURCE_EXHAUSTED"}}""")
        assertFalse(TtsBilling.isBilling(429, msg, detail))
        assertTrue(TtsBilling.isBusy(429, msg, detail))
        assertTrue(TtsBilling.isBilling(400, "x", "FAILED_PRECONDITION: billing is not enabled"))
    }

    // ---------------- Settings ----------------

    @Test fun settingsShowBothKeysAndTheTest() {
        val p = prefs(gemini = true, claude = true)
        val env = SettingsSpec.Env("glasses", true, "AIza…3456", "sk-a…3456", "4.4.0")
        val rows = SettingsSpec.main(p, env).flatMap { it.rows }
        assertNotNull(rows.firstOrNull { it.id == SettingsSpec.CLAUDE_KEY })
        assertTrue(rows.first { it.id == SettingsSpec.CLAUDE_KEY }.summary!!.contains("answers your questions"))
        val adv = SettingsSpec.advanced(p, env).flatMap { it.rows }
        val from = adv.first { it.id == SettingsSpec.ANSWERS_FROM } as SettingRow.Choice
        assertEquals(listOf("Automatic", "Claude", "Gemini"), from.options.map { it.label })
        assertTrue(from.summary!!.startsWith("Claude answers"))
        assertTrue(adv.any { it is SettingRow.Link && it.action == SettingsSpec.Action.TEST_KEYS })
        assertTrue(adv.none { it.id == "pause_live" || it.id == "provider" })
    }
}
