package com.zdycomp.p3companion

import java.util.Locale

/**
 * 4.3.0 (plan §4.1-4.2): the tightened Settings as data, so the View screen (4.3.0) and the Compose screen (5.0.0)
 * draw the same 8 groups and 28 rows (4.4.0: the Claude key row), and Advanced, from one place. Every row is a plain description of what happens.
 * Changes go through [SettingsSpec.set], which says what the screen must do next ([Effect]). Pure Kotlin, JVM-tested.
 */
data class SettingOption(val value: String, val label: String)

sealed class SettingRow {
    abstract val id: String
    abstract val title: String
    abstract val summary: String?

    /** A switch. */
    data class Toggle(override val id: String, override val title: String, override val summary: String?, val checked: Boolean, val enabled: Boolean = true) : SettingRow()

    /** One of a few options: [segmented] for 2-4 short ones, else a sheet of radio rows. */
    data class Choice(override val id: String, override val title: String, override val summary: String?, val options: List<SettingOption>,
                      val selected: String, val segmented: Boolean) : SettingRow() {
        val selectedLabel: String get() = options.firstOrNull { it.value == selected }?.label ?: selected
    }

    /** A value on a slider with [steps] stops between [min] and [max]. */
    data class Slider(override val id: String, override val title: String, override val summary: String?, val value: Float,
                      val min: Float, val max: Float, val steps: Int) : SettingRow()

    /** Opens something or does something ([SettingsSpec.Action]). */
    data class Link(override val id: String, override val title: String, override val summary: String?, val action: SettingsSpec.Action,
                    val danger: Boolean = false) : SettingRow()
}

data class SettingGroup(val title: String, val rows: List<SettingRow>, val note: String? = null)

object SettingsSpec {

    /** What a Link row does; the screen carries it out. */
    enum class Action {
        SETUP, GEMINI_KEY, CLAUDE_KEY, BUTTON_SHEET, ADVANCED, ABOUT,
        DEVICE_CHECK, TEST_VOICE, FULL_TEST, CONNECTION_LOG, SHARE_LOG, BT_FIXES,
        GEMINI_VOICE_TEST, GEMINI_VOICE_RETRY, AI_MODEL, TEST_KEYS, BACKUP, RESTORE, RESET,
        /** 4.5.0: Settings › Advanced › Fine-tuning. */
        FINE_TUNING,
    }

    /** What the screen does after a change. */
    enum class Effect { NONE, REFRESH, RECREATE, GESTURES, SECURE_WINDOW, KEYS, VOICE,
        /** 4.8.0: send the wake word switch to the glasses (C109), then read it back. Only this row's change does. */
        WAKE_WORD }

    /** What Settings shows about things outside Prefs. */
    data class Env(
        /** "NovaSight P3 · connected · 76%" or "No glasses set up". */
        val glassesLine: String,
        val dynamicAvailable: Boolean,
        val geminiKeyMasked: String?,
        val claudeKeyMasked: String?,
        val version: String,
        /** Gemini's voice is blocked for billing on this key ([TtsBilling]). */
        val geminiVoiceBlocked: Boolean = false,
        val modelLine: String? = null,
        /** 4.8.0: the glasses are connected (the wake word row can read and change the switch). */
        val glassesConnected: Boolean = false,
        /** 4.8.0: the wake word switch as last read from the glasses (null: not read, or no answer). */
        val wakeWord: Boolean? = null,
    )

    // ---------------- ids ----------------

    const val GLASSES = "glasses"
    const val STAY_CONNECTED = "stay_connected"
    const val LOW_BATTERY = "low_battery"
    /** 4.8.0: the glasses' own wake word switch (lives on the glasses, not in Prefs). */
    const val WAKE_WORD = "wake_word"
    fun gestureId(g: Gesture) = "gesture_" + g.name
    const val PHOTO_BUTTON = "photo_button"
    const val TAPS_CONTROL = "taps_control"
    const val GEMINI_KEY = "gemini_key"
    const val CLAUDE_KEY = "claude_key"
    const val ANSWER_LANGUAGE = "answer_language"
    const val READ_ALOUD = "read_aloud"
    const val SPEED = "speed"
    const val MICROPHONE = "microphone"
    const val WEB = "web"
    const val SHUTTER = "shutter"
    const val VIBRATE = "vibrate"
    const val OPEN_AFTER = "open_after"
    const val SELF_TIMER = "self_timer"
    const val LIVE_SCREEN_ON = "live_screen_on"
    /** 4.5.0: the sharpened copy of every glasses photo, its own switch (4.6.0: on by default). */
    const val ENHANCE_EVERY = "enhance_every"
    const val FINE_TUNING = "fine_tuning"
    const val LOCK = "lock"
    const val RECENTS = "recents"
    const val THEME = "theme"
    const val DYNAMIC = "dynamic"
    const val PURE_BLACK = "pure_black"
    const val ADVANCED = "advanced"
    const val ABOUT = "about"

    fun experimentId(e: Experiment) = "exp_" + e.name
    const val GEMINI_VOICE = "gemini_voice"
    const val GEMINI_VOICE_NAME = "gemini_voice_name"
    const val BARGE_IN = "barge_in"
    const val CLEAN_MIC = "clean_mic"
    const val ANSWERS_FROM = "answers_from"
    const val TEST_KEYS = "test_keys"
    const val MODEL = "model"
    const val HISTORY = "history"
    const val MEDIA_KEYS_ALWAYS = "media_keys_always"
    const val HIDE_KEYS = "hide_keys"

    /** What a button really does: Talk does nothing while tap to talk is off ("turn off tap to talk"). */
    private fun shownAction(p: Prefs, a: HwAction): HwAction =
        if (a == HwAction.VOICE_TURN && !p.tapToTalk) HwAction.NOTHING else a

    private fun pct(v: Int) = if (v == 0) "Off" else "$v%"
    private fun speed(v: Float) = String.format(Locale.US, "%.2gx", v).replace(".0x", "x")

    /** 4.8.0: what the wake word row says, from the last read of the glasses. */
    fun wakeSummary(env: Env): String = when {
        !env.glassesConnected -> "Connect the glasses to read or change it"
        env.wakeWord == true -> "On (read from the glasses): say the wake phrase to ask a question; the Device check's W1 tests it"
        env.wakeWord == false -> "Off (read from the glasses)"
        else -> "Not known: the glasses didn't answer the read. Switching it sends the change and reads it back"
    }

    // ---------------- the main screen (8 groups, 30 rows) ----------------

    fun main(p: Prefs, env: Env): List<SettingGroup> {
        val map = p.gestureMap
        return listOf(
            SettingGroup("Glasses", listOf(
                SettingRow.Link(GLASSES, env.glassesLine, "Pair, glasses key, forget these glasses", Action.SETUP),
                SettingRow.Toggle(STAY_CONNECTED, "Stay connected", "Connect when the app opens, reconnect after a drop and keep the link in the background",
                    p.stayConnected),
                SettingRow.Choice(LOW_BATTERY, "Warn when the battery is low", null,
                    Prefs.BATTERY_STEPS.map { SettingOption(it.toString(), pct(it)) }, p.lowBatteryAt.toString(), segmented = true),
                SettingRow.Toggle(WAKE_WORD, "Wake word on the glasses", wakeSummary(env), env.wakeWord == true, enabled = env.glassesConnected),
            )),
            SettingGroup("Glasses buttons", GestureMap.SETTINGS_ROWS.map { (g, name) ->
                SettingRow.Choice(gestureId(g), name, null, GestureMap.CHOICES.map { SettingOption(it.name, actionLabel(it)) },
                    shownAction(p, GestureMap.actionFor(map, g)).name, segmented = false)
            } + listOf(
                SettingRow.Link(PHOTO_BUTTON, "Photo button", "Takes a photo on the glasses by itself; the app saves it", Action.BUTTON_SHEET),
                SettingRow.Choice(TAPS_CONTROL, "Taps control", null,
                    listOf(SettingOption(TapsControl.APP.name, "This app"), SettingOption(TapsControl.MUSIC.name, "My music app")),
                    p.tapsControl.name, segmented = true),
            )),
            SettingGroup("Voice and assistant", listOf(
                SettingRow.Link(GEMINI_KEY, "Gemini key", env.geminiKeyMasked?.let { "$it · writes down the glasses' mic" }
                    ?: "Not set: add a free key to talk through the glasses and ask about photos", Action.GEMINI_KEY),
                // 4.4.0: Claude answers (with the app's functions) whenever its key is saved.
                SettingRow.Link(CLAUDE_KEY, "Claude key", env.claudeKeyMasked?.let { "$it · answers your questions and runs the app's functions" }
                    ?: "Not set: Gemini answers too", Action.CLAUDE_KEY),
                SettingRow.Choice(ANSWER_LANGUAGE, "Answer language", null, Languages.all.map { SettingOption(it.name, it.name) }, p.replyLanguage, segmented = false),
                SettingRow.Toggle(READ_ALOUD, "Read answers aloud", null, p.speakChatAnswers),
                SettingRow.Slider(SPEED, "Speaking speed", speed(p.ttsRate), p.ttsRate.coerceIn(0.5f, 2f), 0.5f, 2f, steps = 14),
                SettingRow.Choice(MICROPHONE, "Microphone", if (env.geminiKeyMasked == null) "The glasses' mic needs a Gemini key to write it down; until then the phone's mic listens"
                    else "Glasses: the glasses' own mic over the data link (call audio is never used); the phone's mic when it can't",
                    Prefs.MicChoice.values().map { SettingOption(it.name, it.label) }, p.micChoice.name, segmented = true),
                SettingRow.Toggle(WEB, "Answers from the web", "Questions about today (weather, news, scores) are answered with Google Search", p.webAnswers),
            )),
            SettingGroup("Photos and live view", listOf(
                SettingRow.Toggle(SHUTTER, "Shutter sound on the phone", null, p.shutterSound),
                SettingRow.Toggle(VIBRATE, "Vibrate when a photo is saved", null, p.vibrateOnPhoto),
                SettingRow.Toggle(OPEN_AFTER, "Open the photo after taking it", null, p.openAfterCapture),
                SettingRow.Choice(SELF_TIMER, "Self-timer", null, Prefs.TIMER_STEPS.map { SettingOption(it.toString(), if (it == 0) "Off" else "$it s") },
                    p.selfTimer.toString(), segmented = true),
                SettingRow.Toggle(LIVE_SCREEN_ON, "Keep the screen on in live view", null, p.liveKeepScreenOn),
                SettingRow.Toggle(ENHANCE_EVERY, "Save a sharpened copy of each photo", "A \"-enhanced\" copy next to every glasses photo; the original is kept",
                    p.enhanceEveryPhoto),
            )),
            SettingGroup("Privacy", listOf(
                SettingRow.Choice(LOCK, "Lock the app", "Asks for your fingerprint, face or screen lock",
                    listOf(SettingOption("0", "Off"), SettingOption("-1", "At once"), SettingOption("1", "After 1 min"), SettingOption("5", "After 5 min")),
                    p.lockChoice.toString(), segmented = false),
                SettingRow.Toggle(RECENTS, "Hide the app in Recents", "Recents shows a blank card; screenshots are blocked", p.secureWindow),
            )),
            SettingGroup("Appearance", listOfNotNull(
                SettingRow.Choice(THEME, "Theme", null, listOf(SettingOption("SYSTEM", "System"), SettingOption("LIGHT", "Light"), SettingOption("DARK", "Dark")),
                    p.theme.name, segmented = true),
                if (env.dynamicAvailable) SettingRow.Toggle(DYNAMIC, "Colors from your wallpaper", null, p.dynamicColor) else null,
                if (p.theme != Prefs.Theme.LIGHT) SettingRow.Toggle(PURE_BLACK, "Pure black", "In the dark theme", p.amoled) else null,
            )),
            SettingGroup("Advanced", listOf(SettingRow.Link(ADVANCED, "Advanced", "Device check, test both keys, logs, experiments, Gemini's voice, answers from", Action.ADVANCED))),
            SettingGroup("About", listOf(SettingRow.Link(ABOUT, "About", "Version ${env.version} · what's new · firmware updates through LensMoo · licences", Action.ABOUT))),
        )
    }

    // ---------------- Advanced (one level) ----------------

    fun advanced(p: Prefs, env: Env): List<SettingGroup> {
        val gem = env.geminiKeyMasked != null
        return listOf(
            SettingGroup("Check and share", listOf(
                SettingRow.Link("device_check", "Device check", "About 15 minutes on the glasses: proves what works and makes one report", Action.DEVICE_CHECK),
                SettingRow.Link("test_voice", "Test voice", "Each mic in turn: level and what was heard", Action.TEST_VOICE),
                SettingRow.Link("full_test", "Full glasses test", "Every button and push the glasses send (for new glasses or firmware)", Action.FULL_TEST),
                SettingRow.Link("connection_log", "Connection log", null, Action.CONNECTION_LOG),
                SettingRow.Link("share_log", "Share log", null, Action.SHARE_LOG),
                SettingRow.Link("bt_fixes", "Bluetooth quick fixes", "Phone settings that help the link", Action.BT_FIXES),
            )),
            // 4.6.0: the few settings that change something you notice (was 74 waits and limits in 4.5.0).
            SettingGroup("Fine-tuning", listOf(
                SettingRow.Link(FINE_TUNING, "Fine-tuning", FineTuningSpec.summary(p.tuning) +
                    " · ${Knob.rows.size} settings: the mic, live view sharpness, the Sharp shot, the log", Action.FINE_TUNING),
            )),
            SettingGroup("Experiments", Experiment.values().map { e ->
                SettingRow.Toggle(experimentId(e), e.label, e.detail + " Not proven on your glasses yet.", p.experiment(e))
            }, note = "Each is off until you turn it on. The Device check proves them on your glasses."),
            SettingGroup("Voice", listOfNotNull(
                SettingRow.Toggle(GEMINI_VOICE, "Gemini's voice (needs billing on your Google account)",
                    if (env.geminiVoiceBlocked) TtsBilling.SETUP_LINE else "Off: the phone's voice speaks, which starts sooner", p.geminiVoiceOn, enabled = gem),
                if (p.geminiVoiceOn && gem) SettingRow.Choice(GEMINI_VOICE_NAME, "Gemini voice", null, GeminiVoice.VOICES.map { SettingOption(it, it) },
                    p.geminiVoice, segmented = false) else null,
                if (p.geminiVoiceOn && gem) SettingRow.Link("gemini_voice_test", "Test Gemini's voice", null, Action.GEMINI_VOICE_TEST) else null,
                if (env.geminiVoiceBlocked) SettingRow.Link("gemini_voice_retry", "Try Gemini's voice again", "After billing is turned on", Action.GEMINI_VOICE_RETRY) else null,
                SettingRow.Toggle(BARGE_IN, "Interrupt by talking", "Talking over an answer stops it", p.voiceBargeIn),
                SettingRow.Toggle(CLEAN_MIC, "Clean up the mic", "Filters, level and end-of-speech detection on the app's own recordings", p.voiceChain),
            )),
            SettingGroup("AI", listOf(
                SettingRow.Choice(ANSWERS_FROM, "Answers from", AiRoute.line(p.answersFrom, env.geminiKeyMasked != null, env.claudeKeyMasked != null),
                    AnswersFrom.values().map { SettingOption(it.name, it.label) }, p.answersFrom.name, segmented = true),
                SettingRow.Link(MODEL, "Model", env.modelLine ?: p.aiModel(p.aiProvider), Action.AI_MODEL),
                SettingRow.Link(TEST_KEYS, "Test both keys", "A tiny request to each saved key, Claude's app functions and a 2 s clip to Gemini, with times", Action.TEST_KEYS),
                SettingRow.Choice(HISTORY, "Earlier messages sent with a question", null, Prefs.HISTORY_STEPS.map { SettingOption(it.toString(), if (it == 0) "None" else "$it") },
                    p.historyLimit.toString(), segmented = true),
            )),
            SettingGroup("Keys", listOf(
                SettingRow.Toggle(MEDIA_KEYS_ALWAYS, "Media keys always", "Keep the glasses' taps even while music plays", p.mediaKeysAlways),
            )),
            SettingGroup("Settings file", listOf(
                SettingRow.Link("backup", "Back up settings", "Keys aren't in the file", Action.BACKUP),
                SettingRow.Link("restore", "Restore settings", null, Action.RESTORE),
                SettingRow.Toggle(HIDE_KEYS, "Hide keys completely", "Show \"Saved\" instead of the first and last characters", p.hideKeys),
                SettingRow.Link("reset", "Reset settings", "Keys and the saved glasses stay", Action.RESET, danger = true),
            )),
        )
    }

    /** The plain label of a button action ("Talk", "What am I looking at"…). */
    fun actionLabel(a: HwAction): String = when (a) {
        HwAction.VOICE_TURN -> "Talk"
        HwAction.LOOK -> "What am I looking at"
        HwAction.REPEAT_LAST -> "Repeat or stop the answer"
        HwAction.TAKE_PHOTO -> "Take a photo"
        HwAction.VOICE_CHAT_TOGGLE -> "Start or stop voice chat"
        HwAction.LIVE_VIEW -> "Open or close live view"
        HwAction.VOLUME_UP -> "Volume up"
        HwAction.VOLUME_DOWN -> "Volume down"
        HwAction.NOTHING -> "Nothing"
        else -> a.label
    }

    // ---------------- changes ----------------

    private fun bool(v: String) = v == "true"

    /** Applies [value] to the row [id] and says what the screen must do next. Unknown ids change nothing. */
    fun set(p: Prefs, id: String, value: String): Effect {
        GestureMap.SETTINGS_ROWS.firstOrNull { gestureId(it.first) == id }?.let { (g, _) ->
            val a = HwAction.values().firstOrNull { it.name == value } ?: return Effect.NONE
            p.gestureMap = p.gestureMap.toMutableMap().apply {
                // Choosing Talk turns tap to talk back on; the other rows keep the "Nothing" they showed.
                if (a == HwAction.VOICE_TURN && !p.tapToTalk) {
                    GestureMap.SETTINGS_ROWS.forEach { (o, _) -> put(o, shownAction(p, GestureMap.actionFor(this, o))) }
                    p.tapToTalk = true
                }
                put(g, a)
            }
            return Effect.GESTURES
        }
        Experiment.values().firstOrNull { experimentId(it) == id }?.let { e -> p.setExperiment(e, bool(value)); return Effect.REFRESH }
        when (id) {
            // 4.8.0: nothing saved here; the screen sends it to the glasses.
            WAKE_WORD -> return Effect.WAKE_WORD
            STAY_CONNECTED -> p.stayConnected = bool(value)
            LOW_BATTERY -> p.lowBatteryAt = value.toIntOrNull() ?: return Effect.NONE
            TAPS_CONTROL -> { p.tapsControl = TapsControl.values().firstOrNull { it.name == value } ?: return Effect.NONE; return Effect.KEYS }
            ANSWER_LANGUAGE -> p.replyLanguage = Languages.byName(value).name
            READ_ALOUD -> p.speakChatAnswers = bool(value)
            SPEED -> p.ttsRate = (value.toFloatOrNull() ?: return Effect.NONE).coerceIn(0.5f, 2f)
            MICROPHONE -> p.micChoice = Prefs.MicChoice.values().firstOrNull { it.name == value } ?: return Effect.NONE
            WEB -> p.webAnswers = bool(value)
            SHUTTER -> p.shutterSound = bool(value)
            VIBRATE -> p.vibrateOnPhoto = bool(value)
            OPEN_AFTER -> p.openAfterCapture = bool(value)
            SELF_TIMER -> p.selfTimer = value.toIntOrNull() ?: return Effect.NONE
            LIVE_SCREEN_ON -> p.liveKeepScreenOn = bool(value)
            ENHANCE_EVERY -> p.enhanceEveryPhoto = bool(value)
            LOCK -> p.lockChoice = value.toIntOrNull() ?: return Effect.NONE
            RECENTS -> { p.secureWindow = bool(value); return Effect.SECURE_WINDOW }
            THEME -> { p.theme = Prefs.Theme.values().firstOrNull { it.name == value } ?: return Effect.NONE; return Effect.RECREATE }
            DYNAMIC -> { p.dynamicColor = bool(value); return Effect.RECREATE }
            PURE_BLACK -> { p.amoled = bool(value); return Effect.RECREATE }
            GEMINI_VOICE -> { p.geminiVoiceOn = bool(value); return Effect.VOICE }
            GEMINI_VOICE_NAME -> p.geminiVoice = value
            BARGE_IN -> p.voiceBargeIn = bool(value)
            CLEAN_MIC -> p.voiceChain = bool(value)
            ANSWERS_FROM -> p.answersFrom = AnswersFrom.values().firstOrNull { it.name == value } ?: return Effect.NONE
            HISTORY -> p.historyLimit = value.toIntOrNull() ?: return Effect.NONE
            MEDIA_KEYS_ALWAYS -> { p.mediaKeysAlways = bool(value); return Effect.KEYS }
            HIDE_KEYS -> p.hideKeys = bool(value)
            else -> return Effect.NONE
        }
        return Effect.REFRESH
    }

    /** Rows in a list of groups (for the 28-row count). */
    fun count(groups: List<SettingGroup>): Int = groups.sumOf { it.rows.size }
}
