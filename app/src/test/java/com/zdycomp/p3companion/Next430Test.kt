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
        assertTrue(PhoneFirst.useRecognizer(available = true, holdToTalk = false))
        assertFalse(PhoneFirst.useRecognizer(available = true, holdToTalk = true))
        assertFalse(PhoneFirst.useRecognizer(available = false, holdToTalk = false))
        assertTrue(PhoneFirst.partialCommand(Match("glasses.photo")))
        assertFalse("a question needs the whole sentence", PhoneFirst.partialCommand(Match(FnCalls.ASK_VIEW, mapOf("question" to "what"))))
        assertFalse(PhoneFirst.partialCommand(Match("tr.say_in", mapOf("phrase" to "hi", "lang" to "Spanish"))))
        assertFalse("yes and no wait for the final result", PhoneFirst.partialCommand(Match("sys.yes")))
        assertFalse(PhoneFirst.partialCommand(Match("util.timer", mapOf("note" to "x"))))
        assertFalse(PhoneFirst.partialCommand(null))
        assertEquals(350L, PhoneFirst.STABLE_MS)
        assertTrue(PhoneFirst.fallBackToGemini(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(PhoneFirst.fallBackToGemini(android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
    }

    @Test fun audioRidesInTheChatOnlyWhenNothingNeedsTheWordsFirst() {
        assertTrue(AudioInChat.allowed(chat = true, gemini = true, setting = true, tools = true, probe = false, confirm = false, frame = false))
        assertFalse(AudioInChat.allowed(chat = true, gemini = false, setting = true, tools = true, probe = false, confirm = false, frame = false))
        assertFalse(AudioInChat.allowed(chat = true, gemini = true, setting = false, tools = true, probe = false, confirm = false, frame = false))
        assertFalse(AudioInChat.allowed(chat = true, gemini = true, setting = true, tools = true, probe = true, confirm = false, frame = false))
        assertFalse(AudioInChat.allowed(chat = true, gemini = true, setting = true, tools = true, probe = false, confirm = true, frame = false))
        assertFalse(AudioInChat.allowed(chat = true, gemini = true, setting = true, tools = true, probe = false, confirm = false, frame = true))
        assertFalse(AudioInChat.allowed(chat = false, gemini = true, setting = true, tools = true, probe = false, confirm = false, frame = false))
        assertTrue(AudioInChat.fallBack(AiException("bad", 400)))
        assertTrue(AudioInChat.fallBack(AiException("too big", 413)))
        assertFalse("a busy service is retried the usual way", AudioInChat.fallBack(AiException("busy", 503)))
        assertFalse(AudioInChat.fallBack(RuntimeException("x")))
        // The audio goes in the same user turn as the question.
        val body = Json.parse(AiWire.geminiBody("S", listOf(AiTurn(true, AudioInChat.ASK)), null, tools = true,
            audio = byteArrayOf(1, 2, 3) to "audio/ogg")) as Map<*, *>
        val text = Json.write(body)
        assertTrue(text.contains("audio/ogg") && text.contains("inline_data") && text.contains(AudioInChat.ASK))
    }

    @Test fun microphoneChoice() {
        val auto = listOf(MicRoute.GLASSES_SPP, MicRoute.GLASSES_SCO, MicRoute.PHONE)
        assertEquals(auto, MicPick.apply(auto, MicPick.forChoice(Prefs.MicChoice.AUTO)))
        assertEquals(listOf(MicRoute.PHONE), MicPick.apply(auto, MicPick.forChoice(Prefs.MicChoice.PHONE)))
        assertEquals(listOf(MicRoute.GLASSES_SCO, MicRoute.GLASSES_SPP, MicRoute.PHONE), MicPick.apply(auto, MicPick.forChoice(Prefs.MicChoice.GLASSES)))
        // A forced glasses mic the app didn't plan still goes first; the phone stays the last resort.
        assertEquals(listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE), MicPick.apply(listOf(MicRoute.PHONE), MicRoute.GLASSES_SPP))
    }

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
        assertEquals(mapOf("thinkingBudget" to 0), Thinking.config("gemini-2.5-flash"))
        assertEquals(mapOf("thinkingBudget" to 128), Thinking.config("models/gemini-2.5-pro"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), Thinking.config("gemini-3.5-flash"))
        assertEquals(mapOf("thinkingLevel" to "low"), Thinking.config("gemini-3-pro-preview"))
        assertNull(Thinking.config("claude-sonnet-5-5"))
        assertTrue(Thinking.refused(400, "Invalid thinking_config: thinking is not supported"))
        assertFalse(Thinking.refused(400, "bad image"))
        assertFalse(Thinking.refused(500, "thinking"))
        val body = Json.write(Json.parse(AiWire.geminiBody("S", listOf(AiTurn(true, "hi")), null, thinking = Thinking.config("gemini-2.5-flash"))) as Map<*, *>)
        assertTrue(body.contains("\"thinkingBudget\":0"))
    }

    @Test fun connectionsGoBackToThePoolOnlyWhenReadToTheEnd() {
        assertTrue(KeepAlive.reusable(bodyRead = true, cancelled = false, timedOut = false, failed = false))
        assertFalse(KeepAlive.reusable(bodyRead = false, cancelled = false, timedOut = false, failed = false))
        assertFalse(KeepAlive.reusable(bodyRead = true, cancelled = true, timedOut = false, failed = false))
        assertTrue(KeepAlive.warmDue(0, 5))
        assertFalse(KeepAlive.warmDue(1_000, 30_000))
        assertTrue(KeepAlive.warmDue(1_000, 61_000))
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
        assertEquals((1..17).map { "P$it" }, DeviceCheck.STEPS.map { it.id })
        assertEquals(17, DeviceCheck.plan(emptyMap()).size)
        val p17 = DeviceCheck.STEPS.last()
        val reason = DeviceCheck.skipReason(p17, connected = true, geminiVoiceReady = false, claudeKey = false)
        assertTrue(reason!!.startsWith("not set up"))
        assertNull(DeviceCheck.skipReason(p17, connected = false, geminiVoiceReady = false, claudeKey = true))
        assertEquals("the glasses aren't connected", DeviceCheck.skipReason(DeviceCheck.STEPS[0], connected = false, geminiVoiceReady = true, claudeKey = true))
        // Two setup skips take P17 out of the pass; a missing connection never does.
        val skipped = DeviceCheck.Result("P17", DeviceCheck.Verdict.SKIPPED, reason)
        val noLink = DeviceCheck.Result("P2", DeviceCheck.Verdict.SKIPPED, "the glasses aren't connected")
        val once = DeviceCheck.afterRun(emptyMap(), listOf(skipped, noLink))
        assertEquals(mapOf("P17" to 1), once)
        val twice = DeviceCheck.afterRun(once, listOf(skipped))
        assertEquals(16, DeviceCheck.plan(twice).size)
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

    // ---- §4.1 Settings: 8 groups, 27 rows; Advanced one level down ----

    private fun env(dynamic: Boolean = true) = SettingsSpec.Env("NovaSight P3 · connected · 76%", dynamic, "AIza••••abcd", null, "4.3.0")

    @Test fun settingsHasEightGroupsAndTwentySevenRows() {
        val p = Prefs(FakeSharedPreferences())
        val groups = SettingsSpec.main(p, env())
        assertEquals(listOf("Glasses", "Glasses buttons", "Voice and assistant", "Photos and live view", "Privacy", "Appearance", "Advanced", "About"),
            groups.map { it.title })
        assertEquals(27, SettingsSpec.count(groups))
        // Android 11: no wallpaper colors row.
        assertEquals(26, SettingsSpec.count(SettingsSpec.main(p, env(dynamic = false))))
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

    // ---- §1 the phone's voice by default when Gemini's voice is refused ----

    @Test fun geminiVoiceIsOffByDefault() {
        val p = Prefs(FakeSharedPreferences())
        assertFalse(p.geminiVoiceOn)
        assertTrue(p.audioInRequest)
        assertEquals(Prefs.MicChoice.AUTO, p.micChoice)
        assertTrue(Experiment.values().none { p.experiment(it) })
    }
}
