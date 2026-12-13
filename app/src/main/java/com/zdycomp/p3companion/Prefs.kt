package com.zdycomp.p3companion

import android.content.Context
import android.content.SharedPreferences

/**
 * Every setting the app has, in one place, saved the moment it changes. Tests build it over an
 * in-memory [SharedPreferences] through the internal constructor.
 */
/**
 * 4.3.0: Settings › Advanced › Experiments. Each is off until turned on and says "not proven on your glasses yet"
 * until the Device check passes it. [key] is the SharedPreferences key (older features keep theirs).
 */
enum class Experiment(val key: String, val label: String, val detail: String) {
    MEMORY("exp_memory", "Remember things", "\"Remember my room is 412\", then ask later. Kept on this phone."),
    PLACES("exp_places", "Parking and where am I", "\"I parked here\", \"where did I park\", \"where am I\". Uses the phone's location."),
    INSPECTION_LOG("exp_log", "Inspection log", "\"Log this\": a photo, the place and a note, shared as a list."),
    SAVE_CLIP("clip_ring", "Save the last 30 seconds", "Live view keeps its last 30 seconds; say \"save that\"."),
    RECORD_LIVE("exp_record_live", "Record live view", "A record button in live view (video with the phone's mic)."),
    SHARPEN_LIVE("live_sharpen_live", "Sharpen live view", "Sharpens each live picture (costs frame rate)."),
    KEEP_LIVE_PICTURES("live_burst", "Keep the last 16 live pictures", "For a sharp snapshot from live view."),
    BURST_PHOTO("exp_burst", "Burst photo", "Several photos stacked into one sharper picture (about 6 s each)."),
    BLUR_FACES("blur_faces", "Blur faces before sending", "Faces are blurred before a photo goes to the AI, unless you ask about a person."),
    FIND_TONE("exp_find_tone", "Find my glasses tone", "\"Find my glasses\" plays a loud tone through them."),
    VOICE_MEMO("exp_memo", "Voice memo", "\"Start a memo\" records your voice until you stop it."),
    FLASHLIGHT("exp_torch", "Flashlight by voice", "\"Flashlight on\" turns on the phone's light."),
}

class Prefs internal constructor(private val sp: SharedPreferences) {

    constructor(context: Context) :
        this(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)) {
        live = true
        // 4.5.0: the first Prefs of the process loads the fine-tuning values every hot path reads (Tuning.now).
        if (!Tuning.loaded) { publishTuning(); Tuning.loaded = true }
    }

    /** 4.5.0: the app's own settings (not a test's): changes to tuning reach [Tuning.now]. */
    private var live = false

    enum class Theme { SYSTEM, DARK, LIGHT }
    /** 4.3.0: Settings › Voice and assistant › Microphone. */
    enum class MicChoice(val label: String) { AUTO("Automatic"), PHONE("Phone"), GLASSES("Glasses") }
    enum class GallerySort { NEWEST, OLDEST, LARGEST, NAME }

    /** 4.3.0: follows the system by default (it was Dark). */
    var theme: Theme
        get() = enumOr(sp.getString("theme", null), Theme.SYSTEM)
        set(v) = sp.edit().putString("theme", v.name).apply()

    var albumName: String
        get() = sp.getString("album", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ALBUM
        set(v) = sp.edit().putString("album", cleanAlbum(v)).apply()

    var glassesAddress: String?
        get() = sp.getString("ble_addr", null)
        set(v) = sp.edit().putString("ble_addr", v).apply()

    var glassesName: String?
        get() = sp.getString("ble_name", null)
        set(v) = sp.edit().putString("ble_name", v).apply()

    var autoReconnect: Boolean
        get() = sp.getBoolean("auto_reconnect", true)
        set(v) = sp.edit().putBoolean("auto_reconnect", v).apply()

    /**
     * The owner's own LensMoo account id, which the glasses require at connect time.
     * Kept only in this app's private storage and never shown in full.
     */
    var userKey: String?
        get() = sp.getString("user_key", null)
        set(v) = sp.edit().putString("user_key", v).apply()

    /** Save photos taken with the glasses' own button while connected. */
    var saveButtonPhotos: Boolean
        get() = sp.getBoolean("save_button_photos", true)
        set(v) = sp.edit().putBoolean("save_button_photos", v).apply()

    var showLog: Boolean
        get() = sp.getBoolean("show_log", false)
        set(v) = sp.edit().putBoolean("show_log", v).apply()

    /** The RFCOMM method that last worked, tried first next time. */
    var linkMethod: String?
        get() = sp.getString("link_method", null)
        set(v) = sp.edit().putString("link_method", v).apply()

    /** The person disconnected on purpose: don't reconnect by ourselves. */
    var userStopped: Boolean
        get() = sp.getBoolean("user_stopped", false)
        set(v) = sp.edit().putBoolean("user_stopped", v).apply()

    /** Action code that the glasses accepted for the live view command (3, or 2 as fallback). */
    var previewAction: Int
        get() = sp.getInt("preview_action", Xk.ACTION_EXECUTE)
        set(v) = sp.edit().putInt("preview_action", v).apply()

    // ---------- Live view picture (3.6) ----------

    /** Fill the frame (crop) instead of fitting the whole picture with bars. */
    var liveFill: Boolean
        get() = sp.getBoolean("live_fill", false)
        set(v) = sp.edit().putBoolean("live_fill", v).apply()

    /** Picture rotation in quarter turns: 0, 90, 180 or 270. */
    var liveRotation: Int
        get() = ViewMath.normRotation(sp.getInt("live_rotation", 0))
        set(v) = sp.edit().putInt("live_rotation", ViewMath.normRotation(v)).apply()

    /** Sharpen snapshots (a light unsharp mask on the saved copy; the live picture is never touched). */
    var liveSharpen: Boolean
        get() = sp.getBoolean("live_sharpen", false)
        set(v) = sp.edit().putBoolean("live_sharpen", v).apply()

    /** Save snapshots at twice the native size (smooth scaling). */
    var liveUpscale: Boolean
        get() = sp.getBoolean("live_upscale", false)
        set(v) = sp.edit().putBoolean("live_upscale", v).apply()

    /** Recordings from live view include the phone's mic. */
    var liveRecordAudio: Boolean
        get() = sp.getBoolean("live_record_audio", false)
        set(v) = sp.edit().putBoolean("live_record_audio", v).apply()

    /** Snapshot view: keep every snapshot in the gallery (off deletes each one after it's shown). */
    var keepSnapshots: Boolean
        get() = sp.getBoolean("keep_snapshots", false)
        set(v) = sp.edit().putBoolean("keep_snapshots", v).apply()

    /** The speech recognition service that last worked ("package/class"), tried first next time. */
    var recognizerService: String?
        get() = sp.getString("recognizer_service", null)
        set(v) = sp.edit().putString("recognizer_service", v).apply()

    /** 3.5: services that gave "no match" while another one understood (tried last), joined with "|". */
    var recognizerNoMatch: Set<String>
        get() = VoiceChoice.parseSet(sp.getString("recognizer_no_match", null))
        set(v) = sp.edit().putString("recognizer_no_match", VoiceChoice.formatSet(v)).apply()

    /** 3.5: how each mic route did ("GLASSES_SPP:1,GLASSES_SCO:-2,PHONE:1"), from Test voice and real questions. */
    var micRouteScores: Map<MicRoute, Int>
        get() = VoiceChoice.parseScores(sp.getString("recognizer_routes", null))
        set(v) = sp.edit().putString("recognizer_routes", VoiceChoice.formatScores(v)).apply()

    /** 3.5: the way of opening the glasses' call audio that gave a live mic ([AudioRoute.COMM] or [AudioRoute.LEGACY]). */
    var scoMethod: String?
        get() = sp.getString("recognizer_sco_method", null)
        set(v) = sp.edit().putString("recognizer_sco_method", v).apply()

    /** 3.5: Test voice's one-line result. */
    var voiceTestSummary: String?
        get() = sp.getString("recognizer_test_summary", null)
        set(v) = sp.edit().putString("recognizer_test_summary", v).apply()

    /** Offline voice commands ("take a photo", "battery") are handled before asking the AI. */
    var voiceCommands: Boolean
        get() = sp.getBoolean("voice_commands", true)
        set(v) = sp.edit().putBoolean("voice_commands", v).apply()

    /** Whether Android has asked for this permission before (to spot "don't ask again"). */
    fun wasAsked(permission: String): Boolean = sp.getBoolean("asked_$permission", false)
    fun markAsked(permission: String) = sp.edit().putBoolean("asked_$permission", true).apply()

    /** 3.8: pixel and file size of the last [PhotoStats.KEEP] photos that came over Bluetooth. */
    var bluetoothPhotoSizes: List<PhotoStats.Size>
        get() = PhotoStats.decode(sp.getString("photo_size_bt", null))
        set(v) = sp.edit().putString("photo_size_bt", PhotoStats.encode(v)).apply()

    // ---------- Assistant ----------

    /**
     * Who answers. 4.4.0: no longer one hidden choice (4.3.0's default Gemini never called a saved Claude key): it
     * follows the saved keys and [answersFrom] ([AiRoute.answers]): Claude when its key is saved, else Gemini.
     * Setting it sets the override.
     */
    var aiProvider: AiProvider
        get() = AiRoute.answers(answersFrom, aiKey(AiProvider.GEMINI) != null, aiKey(AiProvider.CLAUDE) != null) ?: AiProvider.GEMINI
        set(v) { answersFrom = if (v == AiProvider.CLAUDE) AnswersFrom.CLAUDE else AnswersFrom.GEMINI }

    /** 4.4.0: Settings › Advanced › AI › "Answers from": Automatic (default), Claude or Gemini. */
    var answersFrom: AnswersFrom
        get() = enumOr(sp.getString("answers_from", null), AnswersFrom.AUTO)
        set(v) = sp.edit().putString("answers_from", v.name).apply()

    /** API keys stay in this private storage only and are never shown in full. */
    fun aiKey(provider: AiProvider = aiProvider): String? =
        sp.getString("ai_key_" + provider.name, null)?.takeIf { it.isNotBlank() }

    fun setAiKey(provider: AiProvider, key: String?) =
        sp.edit().putString("ai_key_" + provider.name, key?.trim()?.takeIf { it.isNotEmpty() }).apply()

    /**
     * The model to ask. 4.0: for Gemini, a model typed in AI setup wins; otherwise the newest Flash model
     * found in Google's model list ([geminiTextAuto]); otherwise the built-in default.
     */
    fun aiModel(provider: AiProvider = aiProvider): String {
        val typed = aiModelTyped(provider)
        if (typed != null) return typed
        if (provider == AiProvider.GEMINI) geminiTextAuto?.let { return it }
        return provider.defaultModel
    }

    /** The model typed in AI setup, or null when it's left to the app. */
    fun aiModelTyped(provider: AiProvider): String? =
        sp.getString("ai_model_" + provider.name, null)?.takeIf { it.isNotBlank() }

    /** 4.0: back to the automatic model (the newest Flash for Gemini). */
    fun clearAiModel(provider: AiProvider) = sp.edit().remove("ai_model_" + provider.name).apply()

    // ---------- 4.0: Gemini models, voice and speech-to-text ----------

    /** The newest Flash text model Google's model list offered this key, or null before the list was read. */
    var geminiTextAuto: String?
        get() = sp.getString("gemini_text_auto", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("gemini_text_auto", v?.let { AiWire.cleanModel(it, AiProvider.GEMINI) }).apply()

    /** 4.4.0: the model that writes down speech (the newest Flash-Lite found), or null before the list was read. */
    var geminiSttAuto: String?
        get() = sp.getString("gemini_stt_auto", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("gemini_stt_auto", v?.let { AiWire.cleanModel(it, AiProvider.GEMINI) }).apply()

    /** 4.5.0: Gemini's transcription model found in the model list; "" when the list had none, null before it was read. */
    var geminiTranscribeAuto: String?
        get() = sp.getString("gemini_transcribe_auto", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("gemini_transcribe_auto", v?.let { AiWire.cleanModel(it, AiProvider.GEMINI) } ?: "").apply()

    /** Whether the model list was read since 4.5.0 (it then says whether a transcription model exists). */
    val geminiTranscribeKnown: Boolean get() = sp.contains("gemini_transcribe_auto")

    /** The speech (TTS) model found in the model list, or null before it was read. */
    var geminiTtsAuto: String?
        get() = sp.getString("gemini_tts_auto", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("gemini_tts_auto", v?.let { AiWire.cleanModel(it, AiProvider.GEMINI) }).apply()

    /** A speech model typed in Settings (wins over the automatic one), or null. */
    var geminiTtsTyped: String?
        get() = sp.getString("gemini_tts_model", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("gemini_tts_model", v?.trim()?.takeIf { it.isNotEmpty() }?.let { AiWire.cleanModel(it, AiProvider.GEMINI) }).apply()

    /** The speech model to use. */
    val geminiTtsModel: String get() = geminiTtsTyped ?: geminiTtsAuto ?: GeminiVoice.TTS_FALLBACK_MODEL

    /** When the model list was last read (wall clock), 0 = never. */
    var geminiModelsAt: Long
        get() = sp.getLong("gemini_models_at", 0L)
        set(v) = sp.edit().putLong("gemini_models_at", v).apply()

    /** The last model-list result in one line, for Settings and diagnostics. */
    var geminiModelsReport: String?
        get() = sp.getString("gemini_models_report", null)
        set(v) = sp.edit().putString("gemini_models_report", v).apply()

    /** 4.3.0: the tag ([TtsBilling.keyTag]) of the Gemini key whose voice was refused for billing; null = not blocked. */
    var geminiVoiceRefusedKey: String?
        get() = sp.getString("gemini_voice_refused_key", null)
        set(v) = sp.edit().putString("gemini_voice_refused_key", v).apply()

    /**
     * Speak replies with Gemini's voice when a Gemini key is set. 4.3.0: off by default (it needs billing on the
     * Google account; the phone's voice is the voice), in Settings › Advanced › Voice.
     */
    var geminiVoiceOn: Boolean
        get() = sp.getBoolean("gemini_voice_on", false)
        set(v) = sp.edit().putBoolean("gemini_voice_on", v).apply()

    /** Gemini's voice ([GeminiVoice.VOICES]), default Kore. */
    var geminiVoice: String
        get() = GeminiVoice.voiceName(sp.getString("gemini_voice", null))
        set(v) = sp.edit().putString("gemini_voice", GeminiVoice.voiceName(v)).apply()

    /** Gemini writes down what you say (better than the phone's recognizer) when a Gemini key is set. */
    var geminiStt: Boolean
        get() = sp.getBoolean("gemini_stt", true)
        set(v) = sp.edit().putBoolean("gemini_stt", v).apply()

    /** Hold the mic button while you talk, instead of tap to talk and stop on a pause. */
    var holdToTalk: Boolean
        get() = sp.getBoolean("hold_to_talk", false)
        set(v) = sp.edit().putBoolean("hold_to_talk", v).apply()

    // ---------- 4.0: sharper pictures and the flashlight ----------

    /** Save an enhanced copy (denoised, 2× upscaled, sharpened) next to every Bluetooth photo; the original is kept. */
    var enhancePhotos: Boolean
        get() = sp.getBoolean("enhance_photos", true)
        set(v) = sp.edit().putBoolean("enhance_photos", v).apply()

    /** How strong the enhancement is, 0..1 (0.6 = natural). */
    var enhanceStrength: Float
        get() = sp.getFloat("enhance_strength", ImageEnhance.DEFAULT_STRENGTH).coerceIn(0f, 1f)
        set(v) = sp.edit().putFloat("enhance_strength", v.coerceIn(0f, 1f)).apply()

    /** Upscale 2× (1280×960) or 3× (1920×1440). */
    var enhanceScale: Int
        get() = sp.getInt("enhance_scale", 2).let { if (it == 3) 3 else 2 }
        set(v) = sp.edit().putInt("enhance_scale", if (v == 3) 3 else 2).apply()

    /** Sharpen the live picture on the phone (a light 3×3 kernel); turns itself off below 25 fps. */
    var liveSharpenLive: Boolean
        get() = sp.getBoolean("live_sharpen_live", false)
        set(v) = sp.edit().putBoolean("live_sharpen_live", v).apply()

    // ---------- 4.1: the glasses' hardware, used dynamically ----------

    /** What each touch, button and media key does ([GestureMap] text). */
    var gestureMap: Map<Gesture, HwAction>
        get() = GestureMap.parse(sp.getString("gesture_map", null))
        set(v) = sp.edit().putString("gesture_map", GestureMap.format(v)).apply()

    /**
     * 4.2.1, once: gestures still on their 4.2.0 defaults move to the 4.2.1 ones ([GestureMap.migrate421]);
     * the owner's own choices stay. Returns true when the saved table changed.
     */
    fun migrateGestures421(): Boolean {
        if (sp.getBoolean("gestures_421", false)) return false
        val before = sp.getString("gesture_map", null)
        val after = GestureMap.migrate421(before)
        val ed = sp.edit().putBoolean("gestures_421", true)
        if (after != before) ed.putString("gesture_map", after)
        ed.apply()
        return after != before
    }

    /** 4.2.1: when the "add a free Gemini key" prompt was last shown at app start (ms), 0 never. */
    var keyNudgeAt: Long
        get() = sp.getLong("key_nudge_at", 0L)
        set(v) = sp.edit().putLong("key_nudge_at", v).apply()

    /** Touch codes learned in hardware test T1 ("C107:01=LONG_PRESS|…"). */
    var gestureCodes: Map<String, Gesture>
        get() = GestureMap.parseCodes(sp.getString("gesture_codes", null))
        set(v) = sp.edit().putString("gesture_codes", GestureMap.formatCodes(v)).apply()

    /** Whether Gemini takes the glasses' Ogg Opus ([AudioUpload] states). */
    var geminiOggState: Int
        get() = sp.getInt("gemini_ogg", AudioUpload.UNKNOWN).let { if (it in 0..2) it else AudioUpload.UNKNOWN }
        set(v) = sp.edit().putInt("gemini_ogg", v.coerceIn(0, 2)).apply()

    /** The measured round trip from a reply leaving the phone to its echo in the glasses' mic, ms (null: not measured). */
    var echoDelayMs: Double?
        get() = sp.getFloat("echo_delay_ms", -1f).takeIf { it >= 0f }?.toDouble()
        set(v) = sp.edit().putFloat("echo_delay_ms", v?.toFloat()?.coerceIn(0f, 2_000f) ?: -1f).apply()

    /** Voice chat: speaking clearly louder than the reply interrupts it (a tap on the glasses always does). */
    var voiceBargeIn: Boolean
        get() = sp.getBoolean("barge_in", true)
        set(v) = sp.edit().putBoolean("barge_in", v).apply()

    /** The 4.1 voice chain (high-pass, noise suppressor, auto level, limiter, the newer speech detector) on every mic. */
    var voiceChain: Boolean
        get() = sp.getBoolean("voice_chain", true)
        set(v) = sp.edit().putBoolean("voice_chain", v).apply()

    /** Live view pauses while a glasses mic listens, instead of using the phone's mic. */
    var pauseLiveToListen: Boolean
        get() = sp.getBoolean("pause_live_listen", false)
        set(v) = sp.edit().putBoolean("pause_live_listen", v).apply()

    /** Photos in a burst photo (3-6). */
    var burstCount: Int
        get() = sp.getInt("burst_count", 4).coerceIn(3, 6)
        set(v) = sp.edit().putInt("burst_count", v.coerceIn(3, 6)).apply()

    /** Live view keeps its last 16 pictures for a zero-lag sharp snapshot. */
    var liveBurstRing: Boolean
        get() = sp.getBoolean("live_burst", false)
        set(v) = sp.edit().putBoolean("live_burst", v).apply()

    /** The glasses' media keys control the app all the time (otherwise only during voice chat). */
    var mediaKeysAlways: Boolean
        get() = sp.getBoolean("media_keys_always", false)
        set(v) = sp.edit().putBoolean("media_keys_always", v).apply()

    /**
     * 4.2.4: "Keep audio link open for taps": the 4.2.3 silent loop while the app owns the glasses' keys (some phones may
     * need it for every tap to arrive). Off by default: the loop keeps the Bluetooth media link busy, which costs live view.
     */
    var keepAudioLink: Boolean
        get() = sp.getBoolean("keys_audio_link", false)
        set(v) = sp.edit().putBoolean("keys_audio_link", v).apply()

    fun setAiModel(provider: AiProvider, model: String) =
        sp.edit().putString("ai_model_" + provider.name, AiWire.cleanModel(model, provider)).apply()

    /** The language every AI answer is written and spoken in. */
    var replyLanguage: String
        get() = Languages.byName(sp.getString("reply_lang", null)).name
        set(v) = sp.edit().putString("reply_lang", Languages.byName(v).name).apply()

    /** Touching the glasses' touch pad starts a voice question. */
    var tapToTalk: Boolean
        get() = sp.getBoolean("tap_to_talk", true)
        set(v) = sp.edit().putBoolean("tap_to_talk", v).apply()

    /** Use the glasses as microphone and speaker when they're the phone's Bluetooth headset. */
    var useGlassesAudio: Boolean
        get() = sp.getBoolean("glasses_audio", true)
        set(v) = sp.edit().putBoolean("glasses_audio", v).apply()

    var speakPhotoAnswers: Boolean
        get() = sp.getBoolean("speak_photo", true)
        set(v) = sp.edit().putBoolean("speak_photo", v).apply()

    var translateFrom: String
        get() = Languages.byName(sp.getString("tr_from", null)).name
        set(v) = sp.edit().putString("tr_from", Languages.byName(v).name).apply()

    var translateTo: String
        get() = sp.getString("tr_to", null)?.let { Languages.byName(it).name } ?: "Spanish"
        set(v) = sp.edit().putString("tr_to", Languages.byName(v).name).apply()


    // ---------- Conversation translate (3.6) ----------

    // ---------- Appearance (2.1) ----------

    /** Pure black backgrounds when the look is dark (AMOLED). */
    var amoled: Boolean
        get() = sp.getBoolean("amoled", false)
        set(v) = sp.edit().putBoolean("amoled", v).apply()

    // ---------- Glasses (2.1) ----------

    /** Connect when the app opens. Until changed it follows the 2.0 "Reconnect by itself" switch. */
    var connectOnLaunch: Boolean
        get() = if (sp.contains("connect_on_launch")) sp.getBoolean("connect_on_launch", true) else autoReconnect
        set(v) = sp.edit().putBoolean("connect_on_launch", v).apply()

    /** Keep the link (and button photos) going while the app is in the background. */
    var keepConnectedInBackground: Boolean
        get() = sp.getBoolean("keep_bg", true)
        set(v) = sp.edit().putBoolean("keep_bg", v).apply()

    /** Low battery alert at this percentage; 0 is off. */
    var lowBatteryAt: Int
        get() = sp.getInt("low_battery", 20).let { if (it in BATTERY_STEPS) it else 20 }
        set(v) = sp.edit().putInt("low_battery", if (v in BATTERY_STEPS) v else 20).apply()

    // ---------- Capture (2.1) ----------

    /** Phone plays a shutter sound when the glasses take a photo. */
    var shutterSound: Boolean
        get() = sp.getBoolean("shutter_sound", false)
        set(v) = sp.edit().putBoolean("shutter_sound", v).apply()

    /** Phone vibrates when a photo from the glasses is saved. */
    var vibrateOnPhoto: Boolean
        get() = sp.getBoolean("vibrate_photo", true)
        set(v) = sp.edit().putBoolean("vibrate_photo", v).apply()

    /** Open the photo full screen after Take photo, when the app is on screen. */
    var openAfterCapture: Boolean
        get() = sp.getBoolean("open_after", false)
        set(v) = sp.edit().putBoolean("open_after", v).apply()

    /** Self-timer seconds before Take photo: 0 (off), 3, 5 or 10. */
    var selfTimer: Int
        get() = sp.getInt("self_timer", 0).let { if (it in TIMER_STEPS) it else 0 }
        set(v) = sp.edit().putInt("self_timer", if (v in TIMER_STEPS) v else 0).apply()

    var liveKeepScreenOn: Boolean
        get() = sp.getBoolean("live_screen_on", true)
        set(v) = sp.edit().putBoolean("live_screen_on", v).apply()

    // ---------- Gallery (2.1) ----------

    var gallerySort: GallerySort
        get() = enumOr(sp.getString("gallery_sort", null), GallerySort.NEWEST)
        set(v) = sp.edit().putString("gallery_sort", v.name).apply()

    var galleryColumns: Int
        get() = sp.getInt("gallery_cols", 3).coerceIn(2, 5)
        set(v) = sp.edit().putInt("gallery_cols", v.coerceIn(2, 5)).apply()

    // ---------- Assistant (2.1) ----------

    var ttsRate: Float
        get() = sp.getFloat("tts_rate", 1f).coerceIn(0.5f, 2f)
        set(v) = sp.edit().putFloat("tts_rate", v.coerceIn(0.5f, 2f)).apply()

    var ttsPitch: Float
        get() = sp.getFloat("tts_pitch", 1f).coerceIn(0.5f, 2f)
        set(v) = sp.edit().putFloat("tts_pitch", v.coerceIn(0.5f, 2f)).apply()

    /** How many earlier messages travel with a voice question: 0, 6, 12 or 24. */
    var historyLimit: Int
        get() = sp.getInt("history_limit", AiWire.HISTORY_LIMIT).let { if (it in HISTORY_STEPS) it else AiWire.HISTORY_LIMIT }
        set(v) = sp.edit().putInt("history_limit", if (v in HISTORY_STEPS) v else AiWire.HISTORY_LIMIT).apply()

    /** Speak voice-chat answers out loud (otherwise they're only shown). */
    var speakChatAnswers: Boolean
        get() = sp.getBoolean("speak_chat", true)
        set(v) = sp.edit().putBoolean("speak_chat", v).apply()

    /** Quick photo questions: label and question; "{language}" becomes the reply language. */
    var photoPresets: List<Pair<String, String>>
        get() {
            val raw = sp.getString("photo_presets", null) ?: return AiWire.photoPresetTemplates()
            val list = runCatching {
                (Json.parse(raw) as List<*>).mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    val l = (m["label"] as? String)?.trim().orEmpty()
                    val q = (m["question"] as? String)?.trim().orEmpty()
                    if (l.isEmpty() || q.isEmpty()) null else l.take(60) to q.take(1000)
                }
            }.getOrNull()
            return if (list.isNullOrEmpty()) AiWire.photoPresetTemplates() else list.take(MAX_PRESETS)
        }
        set(v) {
            val clean = v.map { it.first.trim().take(60) to it.second.trim().take(1000) }
                .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.take(MAX_PRESETS)
            sp.edit().putString("photo_presets", Json.write(clean.map { mapOf("label" to it.first, "question" to it.second) })).apply()
        }

    fun resetPhotoPresets() = sp.edit().remove("photo_presets").apply()

    // ---------- Privacy (2.1) ----------

    var appLock: Boolean
        get() = sp.getBoolean("app_lock", false)
        set(v) = sp.edit().putBoolean("app_lock", v).apply()

    /** Minutes in the background before the lock comes back: 0, 1, 5 or 15. */
    var lockAfterMin: Int
        get() = sp.getInt("lock_after", 0).let { if (it in LOCK_STEPS) it else 0 }
        set(v) = sp.edit().putInt("lock_after", if (v in LOCK_STEPS) v else 0).apply()

    /** Hide the app in Recents and block screenshots (FLAG_SECURE). */
    var secureWindow: Boolean
        get() = sp.getBoolean("secure_window", false)
        set(v) = sp.edit().putBoolean("secure_window", v).apply()

    /** Show "Saved" instead of the first and last characters of keys. */
    var hideKeys: Boolean
        get() = sp.getBoolean("hide_keys", false)
        set(v) = sp.edit().putBoolean("hide_keys", v).apply()

    /** The versionCode the What's new dialog was last shown for (0 = never opened before). */
    var lastSeenVersion: Int
        get() = sp.getInt("last_seen_version", 0)
        set(v) = sp.edit().putInt("last_seen_version", v).apply()

    /** Masks a key for display, honouring [hideKeys]. */
    fun maskForDisplay(key: String): String = if (hideKeys) "Saved" else KeyFinder.mask(key)

    // ---------- SupRevolt (3.2) ----------

    // ---------- backup and reset ----------

    /** Every saved value, for [SettingsBackup.export] (which keeps only the whitelisted keys). */
    // ---------------- 4.2 features ----------------

    /** Who the glasses' taps (as media keys) go to. */
    var tapsControl: TapsControl
        get() = enumOr(sp.getString("taps_control", null), TapsControl.APP)
        set(v) = sp.edit().putString("taps_control", v.name).apply()

    /** Questions about current facts get Google Search grounding (Gemini). */
    var webAnswers: Boolean
        get() = sp.getBoolean("web_answers", true)
        set(v) = sp.edit().putBoolean("web_answers", v).apply()

    /** Faces are blurred before a photo goes to the AI, unless the question is about a person. */
    var blurFaces: Boolean
        get() = sp.getBoolean("blur_faces", false)
        set(v) = sp.edit().putBoolean("blur_faces", v).apply()

    /** The inspection log new items go to. */
    var currentLog: String
        get() = sp.getString("current_log", null) ?: "General"
        set(v) = sp.edit().putString("current_log", InspectionReport.cleanName(v)).apply()

    /** 4.2.2: the media volume from before the find tone, kept until it's put back (-1: nothing to put back). */
    var findToneVolume: Int
        get() = sp.getInt("find_tone_volume", -1)
        set(v) = sp.edit().putInt("find_tone_volume", v).apply()

    /** "I parked here" also takes a glasses photo. */
    var parkingPhoto: Boolean
        get() = sp.getBoolean("parking_photo", true)
        set(v) = sp.edit().putBoolean("parking_photo", v).apply()

    /** "Save that": live view keeps its last 30 seconds of video in memory. */
    var clipRing: Boolean
        get() = sp.getBoolean("clip_ring", false)
        set(v) = sp.edit().putBoolean("clip_ring", v).apply()

    /** Feet and miles instead of metres. */
    var imperialUnits: Boolean
        get() = sp.getBoolean("imperial_units", java.util.Locale.getDefault().country in setOf("US", "LR", "MM"))
        set(v) = sp.edit().putBoolean("imperial_units", v).apply()

    // ---------- 4.3.0 ----------

    /**
     * One switch for "Connect when the app opens", "Reconnect after a drop" and "Keep connected in the background":
     * on only when all three are; setting it sets all three.
     */
    var stayConnected: Boolean
        get() = connectOnLaunch && autoReconnect && keepConnectedInBackground
        set(v) { sp.edit().putBoolean("connect_on_launch", v).putBoolean("auto_reconnect", v).putBoolean("keep_bg", v).apply() }

    /** Colors from the wallpaper (Android 12+). */
    var dynamicColor: Boolean
        get() = sp.getBoolean("dynamic_color", true)
        set(v) = sp.edit().putBoolean("dynamic_color", v).apply()

    /** Which mic a voice question uses: the app's choice, the phone's, or the glasses' (falling back to the phone). */
    var micChoice: MicChoice
        get() = enumOr(sp.getString("mic_choice", null), MicChoice.AUTO)
        set(v) = sp.edit().putString("mic_choice", v.name).apply()

    /**
     * "Lock the app": 0 off, -1 at once, else minutes after leaving (merges "Lock the app" and "Lock after").
     */
    var lockChoice: Int
        get() = if (!appLock) 0 else if (lockAfterMin == 0) -1 else lockAfterMin
        set(v) { appLock = v != 0; lockAfterMin = if (v <= 0) 0 else v }

    /** Device check steps skipped for lack of a setup, by step id ("P17" to 2); two skips take a step out of the pass. */
    var deviceCheckSkips: Map<String, Int>
        get() = sp.getString("device_check_skips", null).orEmpty().split(',').mapNotNull { p ->
            val k = p.substringBefore('=', "").trim(); val n = p.substringAfter('=', "").trim().toIntOrNull()
            if (k.isEmpty() || n == null) null else k to n
        }.toMap()
        set(v) = sp.edit().putString("device_check_skips", v.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()

    /** The last Device check report, shown and shared from Advanced. */
    var deviceCheckReport: String?
        get() = sp.getString("device_check_report", null)
        set(v) = sp.edit().putString("device_check_report", v).apply()

    /** 4.3.0: whether an Advanced › Experiments feature is on (all off by default). */
    fun experiment(e: Experiment): Boolean = sp.getBoolean(e.key, false)
    fun setExperiment(e: Experiment, on: Boolean) = sp.edit().putBoolean(e.key, on).apply()

    // ---------- 4.5.0: Settings › Advanced › Fine-tuning ----------

    /** Every fine-tuning value saved (missing = its default), clamped. */
    val tuning: TuningValues
        get() = TuningValues(Knob.values().mapNotNull { k ->
            runCatching { if (sp.contains(k.key)) k to sp.getInt(k.key, k.default) else null }.getOrNull()
        }.toMap())

    /** The preset last chosen (the base of "Custom (from Fast)"), or null. */
    var tunePreset: Tuning.Preset?
        get() = sp.getString("tune.preset", null)?.let { n -> Tuning.Preset.values().firstOrNull { it.name == n } }
        set(v) = sp.edit().putString("tune.preset", v?.name).apply()

    /** One row, clamped into range; the default value removes the saved one. */
    fun setTune(k: Knob, v: Int) {
        val c = k.clamp(v)
        val e = sp.edit()
        if (c == k.default) e.remove(k.key) else e.putInt(k.key, c)
        e.apply()
        publishTuning()
    }

    /** Every row at once (a preset, a pasted code): rows not in [v] go back to their default. */
    fun applyTuning(v: TuningValues, preset: Tuning.Preset?) {
        val e = sp.edit()
        Knob.values().forEach { k -> if (v[k] == k.default) e.remove(k.key) else e.putInt(k.key, v[k]) }
        e.putString("tune.preset", preset?.name)
        e.apply()
        publishTuning()
    }

    /** "Reset this group" ([group]) or "Reset all tuning" (null). */
    fun resetTuning(group: TuneGroup? = null) {
        val e = sp.edit()
        Knob.values().filter { group == null || it.group == group }.forEach { e.remove(it.key) }
        if (group == null) e.remove("tune.preset")
        e.apply()
        publishTuning()
    }

    private fun publishTuning() {
        if (!live) return
        Tuning.now = tuning
        Tuning.preset = Tuning.presetOf(Tuning.now) ?: tunePreset
    }

    /** 4.5.0: "Save a sharpened copy of each photo" (Settings › Photos), its own switch; off until the Device check proves it. */
    var enhanceEveryPhoto: Boolean
        get() = sp.getBoolean("enhance_every_photo", false)
        set(v) = sp.edit().putBoolean("enhance_every_photo", v).apply()

    fun snapshot(): Map<String, Any?> = sp.all.toMap()

    /**
     * Applies restored values. Each goes through its setter so names are cleaned and enums checked
     * exactly as when they're changed in the app. Returns how many were applied.
     */
    fun restore(values: Map<String, Any?>): Int {
        var n = 0
        for ((k, v) in values) {
            val ok = runCatching {
                when {
                    k == "album" -> albumName = v as String
                    k == "reply_lang" -> replyLanguage = v as String
                    k == "tr_from" -> translateFrom = v as String
                    k == "tr_to" -> translateTo = v as String
                    k.startsWith("ai_model_") -> {
                        val provider = AiProvider.valueOf(k.removePrefix("ai_model_"))
                        setAiModel(provider, v as String)
                    }
                    // 4.5.0: tuning rows go through their clamp (a value out of range in a file is pulled into range).
                    Knob.values().any { it.key == k } -> setTune(Knob.values().first { it.key == k }, (v as Number).toInt())
                    k == "tune.preset" -> tunePreset = Tuning.Preset.values().firstOrNull { it.name == v as String }
                    k == "photo_presets" -> {
                        sp.edit().putString(k, v as String).apply()
                        photoPresets = photoPresets // re-validate
                    }
                    else -> when (v) {
                        is Boolean -> sp.edit().putBoolean(k, v).apply()
                        is Int -> sp.edit().putInt(k, v).apply()
                        is Float -> sp.edit().putFloat(k, v).apply()
                        is String -> sp.edit().putString(k, v).apply()
                        else -> error("type")
                    }
                }
            }.isSuccess
            if (ok) n++
        }
        publishTuning()
        return n
    }

    /** Back to defaults, keeping the glasses key, AI keys and the saved glasses. */
    fun resetToDefaults() {
        val keep = sp.all.filterKeys { k ->
            k == "user_key" || k.startsWith("ai_key_") || k == "ble_addr" || k == "ble_name" || k == "link_method" || k == "preview_action" ||
                k.startsWith("recognizer_") || k.startsWith("asked_") || k.startsWith("photo_size_") || k == "last_seen_version" || k == "user_stopped" ||
                k == "gemini_voice_refused_key"
        }
        val e = sp.edit().clear()
        for ((k, v) in keep) when (v) {
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is Float -> e.putFloat(k, v)
            is Long -> e.putLong(k, v)
            is String -> e.putString(k, v)
        }
        e.apply()
        publishTuning()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback

    companion object {
        const val FILE = "p3_settings"
        const val DEFAULT_ALBUM = "P3 Glasses"
        const val MAX_PRESETS = 8
        val BATTERY_STEPS = listOf(0, 10, 20, 30)
        val TIMER_STEPS = listOf(0, 3, 5, 10)
        val HISTORY_STEPS = listOf(0, 6, 12, 24)
        val LOCK_STEPS = listOf(0, 1, 5)

        /** Album names become folder names, so strip anything a folder can't hold. */
        fun cleanAlbum(raw: String): String {
            val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|]"), "").trim().take(40)
            return cleaned.ifBlank { DEFAULT_ALBUM }
        }
    }
}
