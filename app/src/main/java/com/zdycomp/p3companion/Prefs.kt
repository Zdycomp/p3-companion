package com.zdycomp.p3companion

import android.content.Context
import android.content.SharedPreferences

/**
 * Every setting the app has, in one place, saved the moment it changes. Tests build it over an
 * in-memory [SharedPreferences] through the internal constructor.
 */
class Prefs internal constructor(private val sp: SharedPreferences) {

    constructor(context: Context) :
        this(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    enum class Theme { SYSTEM, DARK, LIGHT }
    enum class Naming { ORIGINAL, DATE }
    enum class Motion { SYSTEM, ON, OFF }
    enum class PhotoNote { OFF, TEXT, PICTURE }
    enum class GallerySort { NEWEST, OLDEST, LARGEST, NAME }

    var theme: Theme
        get() = enumOr(sp.getString("theme", null), Theme.DARK)
        set(v) = sp.edit().putString("theme", v.name).apply()

    /** Saved Storage Access Framework tree for the glasses' drive. */
    var driveUri: String?
        get() = sp.getString("drive_uri", null)
        set(v) = sp.edit().putString("drive_uri", v).apply()

    var driveLabel: String?
        get() = sp.getString("drive_label", null)
        set(v) = sp.edit().putString("drive_label", v).apply()

    var autoImport: Boolean
        get() = sp.getBoolean("auto_import", true)
        set(v) = sp.edit().putBoolean("auto_import", v).apply()

    var deleteAfterImport: Boolean
        get() = sp.getBoolean("delete_after", false)
        set(v) = sp.edit().putBoolean("delete_after", v).apply()

    var importPhotos: Boolean
        get() = sp.getBoolean("imp_photos", true)
        set(v) = sp.edit().putBoolean("imp_photos", v).apply()

    var importVideos: Boolean
        get() = sp.getBoolean("imp_videos", true)
        set(v) = sp.edit().putBoolean("imp_videos", v).apply()

    var importAudio: Boolean
        get() = sp.getBoolean("imp_audio", true)
        set(v) = sp.edit().putBoolean("imp_audio", v).apply()

    var naming: Naming
        get() = enumOr(sp.getString("naming", null), Naming.DATE)
        set(v) = sp.edit().putString("naming", v.name).apply()

    var albumName: String
        get() = sp.getString("album", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ALBUM
        set(v) = sp.edit().putString("album", cleanAlbum(v)).apply()

    var keepScreenOn: Boolean
        get() = sp.getBoolean("keep_screen_on", true)
        set(v) = sp.edit().putBoolean("keep_screen_on", v).apply()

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

    var startTab: Int
        get() = sp.getInt("start_tab", 0)
        set(v) = sp.edit().putInt("start_tab", v).apply()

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

    /** Live view command the probe found working ("5720/3", "5710/2"…), "none", or null if never tested. */
    var livePath: String?
        get() = sp.getString("live_path", null)
        set(v) = sp.edit().putString("live_path", v).apply()

    /** The live view probe's plain-English result, and when it ran (ms since 1970, 0 = never). */
    var liveProbeSummary: String?
        get() = sp.getString("live_probe_summary", null)
        set(v) = sp.edit().putString("live_probe_summary", v).apply()

    var liveProbeAt: Long
        get() = sp.getLong("live_probe_at", 0L)
        set(v) = sp.edit().putLong("live_probe_at", v).apply()

    /** 3.3: a request after the open that made the glasses send frames ("5711/3 01"…), or null. */
    var livePull: String?
        get() = sp.getString("live_probe_pull", null)
        set(v) = sp.edit().putString("live_probe_pull", v).apply()

    /** Which version of the live view test produced [livePath] (0 = 3.1, whose "none" is tested again). */
    var liveProbeVersion: Int
        get() = sp.getInt("live_probe_version", 0)
        set(v) = sp.edit().putInt("live_probe_version", v).apply()

    /** 3.4: the live video ack strategy that worked best ([LiveAck.Strategy] name), or null to test from the start. */
    var liveAck: String?
        get() = sp.getString("live_ack", null)
        set(v) = sp.edit().putString("live_ack", v).apply()

    /** 3.4: what each ack strategy gave when it was picked ("media ack per fragment 1.2 fps, …"). */
    var liveAckReport: String?
        get() = sp.getString("live_ack_report", null)
        set(v) = sp.edit().putString("live_ack_report", v).apply()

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

    /** Quality: High (the open data the probe found, [liveQualityData]) instead of Standard. */
    var liveQualityHigh: Boolean
        get() = sp.getBoolean("live_hq", false) && liveQualityData != null
        set(v) = sp.edit().putBoolean("live_hq", v).apply()

    /** Open data that gave a bigger picture in "Try higher quality" ("01 02"…), or null when none did. */
    var liveQualityData: ByteArray?
        get() = VideoQuality.parseHex(sp.getString("live_quality_data", null))
        set(v) = sp.edit().putString("live_quality_data", v?.let { VideoQuality.hex(it) }).apply()

    /** The picture size [liveQualityData] gave ("640x480"). */
    var liveQualitySize: Pair<Int, Int>?
        get() = VideoQuality.parseSize(sp.getString("live_quality_size", null))
        set(v) = sp.edit().putString("live_quality_size", VideoQuality.formatSize(v)).apply()

    /**
     * 4.1.1: the detail (bitrate) setting the live view last opened with and got pictures from
     * ([VideoQuality.LADDER]), tried first next time; null until one worked (4.1.2: the ladder starts at `[01]`,
     * or at `[01 03]` with [liveDetailFirst]).
     */
    var liveDetailData: ByteArray?
        get() = VideoQuality.parseHex(sp.getString("live_quality_open", null))
        set(v) = sp.edit().putString("live_quality_open", v?.let { VideoQuality.hex(it) }).apply()

    /**
     * 4.1.2: Settings › Live view: Detail (`[01 03]` first, about 16 fps) when true; Smooth (`[01]` first, 30 fps,
     * the default) when false. Only the person's own choice sets it to true.
     */
    var liveDetailFirst: Boolean
        get() = sp.getBoolean("live_detail_first", false)
        set(v) = sp.edit().putBoolean("live_detail_first", v).apply()

    /** 4.1.2: picks Smooth or Detail and starts the ladder afresh from that choice's top at the next open. */
    fun chooseLiveDetail(detail: Boolean) {
        if (detail == liveDetailFirst) return
        liveDetailFirst = detail
        liveDetailData = null
    }

    /**
     * 4.1.2, once: a remembered `[01 0x]` from 4.1.1 becomes `[01]` unless Detail was chosen ([VideoQuality.migrateRemembered]).
     * Returns true when it changed the remembered setting.
     */
    fun migrateLiveDetail(): Boolean {
        if (sp.getBoolean("live_detail_412", false)) return false
        val before = liveDetailData
        val after = VideoQuality.migrateRemembered(before, liveDetailFirst)
        val changed = !(before?.contentEquals(after) ?: (after == null))
        if (changed) liveDetailData = after
        sp.edit().putBoolean("live_detail_412", true).apply()
        return changed
    }

    /** The last "Try higher quality" result in one sentence, and when it ran. */
    var liveQualityReport: String?
        get() = sp.getString("live_quality_report", null)
        set(v) = sp.edit().putString("live_quality_report", v).apply()

    var liveQualityAt: Long
        get() = sp.getLong("live_quality_at", 0L)
        set(v) = sp.edit().putLong("live_quality_at", v).apply()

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

    /** 3.5: services that don't take the app's own audio (EXTRA_AUDIO_SOURCE), joined with "|". */
    var recognizerNoPipe: Set<String>
        get() = VoiceChoice.parseSet(sp.getString("recognizer_no_pipe", null))
        set(v) = sp.edit().putString("recognizer_no_pipe", VoiceChoice.formatSet(v)).apply()

    /** 3.5: how each mic route did ("GLASSES_SPP:1,GLASSES_SCO:-2,PHONE:1"), from Test voice and real questions. */
    var micRouteScores: Map<MicRoute, Int>
        get() = VoiceChoice.parseScores(sp.getString("recognizer_routes", null))
        set(v) = sp.edit().putString("recognizer_routes", VoiceChoice.formatScores(v)).apply()

    /** 3.5: the way of opening the glasses' call audio that gave a live mic ([AudioRoute.COMM] or [AudioRoute.LEGACY]). */
    var scoMethod: String?
        get() = sp.getString("recognizer_sco_method", null)
        set(v) = sp.edit().putString("recognizer_sco_method", v).apply()

    /** 3.7: the pipe self-test's verdict: may the app's own audio be piped into the speech service on this phone? */
    var pipeState: VoiceChoice.PipeState
        get() = runCatching { VoiceChoice.PipeState.valueOf(sp.getString("recognizer_pipe_state", null) ?: "UNKNOWN") }
            .getOrDefault(VoiceChoice.PipeState.UNKNOWN)
        set(v) = sp.edit().putString("recognizer_pipe_state", v.name).apply()

    /** 3.5: Test voice's one-line result. */
    var voiceTestSummary: String?
        get() = sp.getString("recognizer_test_summary", null)
        set(v) = sp.edit().putString("recognizer_test_summary", v).apply()

    enum class SpeakThrough { FAST, CALL }

    /**
     * Where spoken answers play. FAST: 3.3, a voice answer plays at once on the call link the mic opened
     * (no switch to media audio), which is let go right after; anything else on the media stream.
     * CALL: the hands-free call link stays up for the whole session, like before 3.1.
     */
    var speakThrough: SpeakThrough
        get() = enumOr(sp.getString("speak_through", null), SpeakThrough.FAST)
        set(v) = sp.edit().putString("speak_through", v.name).apply()

    /** Offline voice commands ("take a photo", "battery") are handled before asking the AI. */
    var voiceCommands: Boolean
        get() = sp.getBoolean("voice_commands", true)
        set(v) = sp.edit().putBoolean("voice_commands", v).apply()

    /** Whether Android has asked for this permission before (to spot "don't ask again"). */
    fun wasAsked(permission: String): Boolean = sp.getBoolean("asked_$permission", false)
    fun markAsked(permission: String) = sp.edit().putBoolean("asked_$permission", true).apply()

    var lastImportSummary: String?
        get() = sp.getString("last_import", null)
        set(v) = sp.edit().putString("last_import", v).apply()

    /** 3.8: pixel and file size of the last [PhotoStats.KEEP] photos that came over Bluetooth. */
    var bluetoothPhotoSizes: List<PhotoStats.Size>
        get() = PhotoStats.decode(sp.getString("photo_size_bt", null))
        set(v) = sp.edit().putString("photo_size_bt", PhotoStats.encode(v)).apply()

    /** 3.8: the same for photos copied over the cable (Import tab). */
    var cablePhotoSizes: List<PhotoStats.Size>
        get() = PhotoStats.decode(sp.getString("photo_size_cable", null))
        set(v) = sp.edit().putString("photo_size_cable", PhotoStats.encode(v)).apply()

    /** 3.8 "Find full-size photos": the request being sent right now ("7310/2 01"), cleared after its answer. */
    var fullResCurrent: String?
        get() = sp.getString("fullres_current", null)
        set(v) { sp.edit().putString("fullres_current", v).commit() }

    /** Requests that were in flight when the link dropped in an earlier run, skipped from then on ("|"-joined). */
    var fullResDropped: Set<String>
        get() = sp.getString("fullres_dropped", null)?.split('|')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        set(v) = sp.edit().putString("fullres_dropped", v.joinToString("|")).apply()

    /** The last "Find full-size photos" summary line. */
    var fullResReport: String?
        get() = sp.getString("fullres_report", null)
        set(v) = sp.edit().putString("fullres_report", v).apply()

    // ---------- Assistant ----------

    var aiProvider: AiProvider
        get() = enumOr(sp.getString("ai_provider", null), AiProvider.GEMINI)
        set(v) = sp.edit().putString("ai_provider", v.name).apply()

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

    /** 4.2.5: Gemini's voice was refused for billing; the phone's voice speaks until this time (wall clock), 0 = not blocked. */
    var geminiVoiceBillingUntil: Long
        get() = sp.getLong("gemini_voice_billing_until", 0L)
        set(v) = sp.edit().putLong("gemini_voice_billing_until", v).apply()

    /** Speak every reply with Gemini's voice when a Gemini key is set (the phone's voice only as the fallback). */
    var geminiVoiceOn: Boolean
        get() = sp.getBoolean("gemini_voice_on", true)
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

    /** Voice chat: the reply's volume follows the noise around you (within [replyVolumeCap] %). */
    var replyVolumeAuto: Boolean
        get() = sp.getBoolean("reply_volume_auto", true)
        set(v) = sp.edit().putBoolean("reply_volume_auto", v).apply()

    var replyVolumeCap: Int
        get() = sp.getInt("reply_volume_cap", 80).coerceIn(30, 100)
        set(v) = sp.edit().putInt("reply_volume_cap", v.coerceIn(30, 100)).apply()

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
        get() = sp.getBoolean("live_burst", true)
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

    /** Mic audio the glasses start by themselves (their own button or wake word) starts voice chat. */
    var adoptGlassesMic: Boolean
        get() = sp.getBoolean("adopt_glasses_mic", true)
        set(v) = sp.edit().putBoolean("adopt_glasses_mic", v).apply()

    /** Minutes before the flashlight turns itself off, 0 = stays on until turned off (the default). */
    var torchAutoOffMin: Int
        get() = sp.getInt("torch_auto_off", 0).let { if (it in TorchLogic.AUTO_OFF_MIN) it else 0 }
        set(v) = sp.edit().putInt("torch_auto_off", if (v in TorchLogic.AUTO_OFF_MIN) v else 0).apply()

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

    /** Two-way: speech in one language is translated into the other, both ways. */
    var convoTwoWay: Boolean
        get() = sp.getBoolean("convo_two_way", false)
        set(v) = sp.edit().putBoolean("convo_two_way", v).apply()

    /** One-way with the source language worked out by the AI ("auto-detect"). */
    var convoAutoDetect: Boolean
        get() = sp.getBoolean("convo_auto", false)
        set(v) = sp.edit().putBoolean("convo_auto", v).apply()

    /** Speak each translation aloud as it arrives. */
    var convoSpeak: Boolean
        get() = sp.getBoolean("convo_speak", true)
        set(v) = sp.edit().putBoolean("convo_speak", v).apply()

    /** Show the original words above each translation (off: the translation only). */
    var convoShowOriginal: Boolean
        get() = sp.getBoolean("convo_original", true)
        set(v) = sp.edit().putBoolean("convo_original", v).apply()

    /** Keep translating with the screen closed (a notification with Stop shows meanwhile). */
    var convoBackground: Boolean
        get() = sp.getBoolean("convo_background", false)
        set(v) = sp.edit().putBoolean("convo_background", v).apply()

    // ---------- Appearance (2.1) ----------

    /** Accent color; [Accent.DYNAMIC] (wallpaper) is the default on Android 12+, Violet on 11. */
    var accent: Accent
        get() = enumOr(sp.getString("accent", null), Accent.DYNAMIC)
        set(v) = sp.edit().putString("accent", v.name).apply()

    /** The last accent picked by hand, so turning wallpaper colors off goes back to it. */
    var lastPreset: Accent
        get() = enumOr(sp.getString("last_preset", null), Accent.VIOLET).let { if (it == Accent.DYNAMIC) Accent.VIOLET else it }
        set(v) = sp.edit().putString("last_preset", v.name).apply()

    /** Hue (0-359) for the Custom accent. */
    var accentHue: Int
        get() = sp.getInt("accent_hue", 265).coerceIn(0, 359)
        set(v) = sp.edit().putInt("accent_hue", v.coerceIn(0, 359)).apply()

    /** Pure black backgrounds when the look is dark (AMOLED). */
    var amoled: Boolean
        get() = sp.getBoolean("amoled", false)
        set(v) = sp.edit().putBoolean("amoled", v).apply()

    var highContrast: Boolean
        get() = sp.getString("contrast", null) == "high"
        set(v) = sp.edit().putString("contrast", if (v) "high" else "standard").apply()

    /** Multiplies every text size: 0.9, 1.0, 1.15 or 1.3. */
    var textScale: Float
        get() = TEXT_SCALES.minByOrNull { kotlin.math.abs(it - sp.getFloat("text_scale", 1f)) } ?: 1f
        set(v) = sp.edit().putFloat("text_scale", TEXT_SCALES.minByOrNull { kotlin.math.abs(it - v) } ?: 1f).apply()

    var reduceMotion: Motion
        get() = enumOr(sp.getString("reduce_motion", null), Motion.SYSTEM)
        set(v) = sp.edit().putString("reduce_motion", v.name).apply()

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()

    // ---------- Glasses (2.1) ----------

    /** Connect when the app opens. Until changed it follows the 2.0 "Reconnect by itself" switch. */
    var connectOnLaunch: Boolean
        get() = if (sp.contains("connect_on_launch")) sp.getBoolean("connect_on_launch", true) else autoReconnect
        set(v) = sp.edit().putBoolean("connect_on_launch", v).apply()

    /** Keep the link (and button photos) going while the app is in the background. */
    var keepConnectedInBackground: Boolean
        get() = sp.getBoolean("keep_bg", true)
        set(v) = sp.edit().putBoolean("keep_bg", v).apply()

    /** Connection notification shows only "Glasses connected" (no battery). */
    var minimalNotification: Boolean
        get() = sp.getBoolean("note_minimal", false)
        set(v) = sp.edit().putBoolean("note_minimal", v).apply()

    /** Notification for photos saved while the app isn't on screen. */
    var photoNote: PhotoNote
        get() = enumOr(sp.getString("photo_note", null), PhotoNote.PICTURE)
        set(v) = sp.edit().putString("photo_note", v.name).apply()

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

    /** The SupRevolt server's address, already checked by [SupRevoltWire.checkUrl]. */
    var srUrl: String?
        get() = sp.getString("sr_url", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("sr_url", v?.trim()?.takeIf { it.isNotEmpty() }).apply()

    /** The server's access token. App-private storage only, shown masked, never in a backup file. */
    var srToken: String?
        get() = sp.getString("sr_token", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("sr_token", v?.trim()?.takeIf { it.isNotEmpty() }).apply()

    /** The person accepted the warning for a plain http:// address on their own network. */
    var srHttpOk: Boolean
        get() = sp.getBoolean("sr_http_ok", false)
        set(v) = sp.edit().putBoolean("sr_http_ok", v).apply()

    /** Scans to run: empty means all of them. */
    var srScans: List<String>
        get() = sp.getString("sr_scans", null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit().putString("sr_scans", v.filter { Regex("^[a-z0-9_.]+$").matches(it) }.distinct().joinToString(",")).apply()

    val srReady: Boolean get() = srUrl != null && srToken != null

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

    /** "What am I looking at" gives the detailed, clock-direction description. */
    var detailedDescriptions: Boolean
        get() = sp.getBoolean("detailed_desc", false)
        set(v) = sp.edit().putBoolean("detailed_desc", v).apply()

    /** Faces are blurred before a photo goes to the AI, unless the question is about a person. */
    var blurFaces: Boolean
        get() = sp.getBoolean("blur_faces", false)
        set(v) = sp.edit().putBoolean("blur_faces", v).apply()

    /** "Recording started" / "Recording stopped" spoken for memos, video and meetings. */
    var announceRecording: Boolean
        get() = sp.getBoolean("announce_rec", true)
        set(v) = sp.edit().putBoolean("announce_rec", v).apply()

    var notifReader: Boolean
        get() = sp.getBoolean("notif_reader", false)
        set(v) = sp.edit().putBoolean("notif_reader", v).apply()

    /** Package names of the apps whose notifications are read aloud. */
    var notifVipApps: Set<String>
        get() = sp.getString("notif_vip_apps", null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        set(v) = sp.edit().putString("notif_vip_apps", v.sorted().joinToString(",")).apply()

    /** Names; when set, only notifications from these people (in the chosen apps) are read. */
    var notifVipPeople: String
        get() = sp.getString("notif_vip_people", "") ?: ""
        set(v) = sp.edit().putString("notif_vip_people", v.take(500)).apply()

    var notifPaused: Boolean
        get() = sp.getBoolean("notif_paused", false)
        set(v) = sp.edit().putBoolean("notif_paused", v).apply()

    /** Quiet hours, minutes of the day; equal = none. */
    var notifQuietStart: Int
        get() = sp.getInt("notif_quiet_start", 22 * 60).coerceIn(0, 1439)
        set(v) = sp.edit().putInt("notif_quiet_start", v.coerceIn(0, 1439)).apply()
    var notifQuietEnd: Int
        get() = sp.getInt("notif_quiet_end", 7 * 60).coerceIn(0, 1439)
        set(v) = sp.edit().putInt("notif_quiet_end", v.coerceIn(0, 1439)).apply()

    /** Apps seen posting notifications, for the VIP picker: "pkg=Label|pkg=Label" (on this phone only). */
    var notifSeenApps: Map<String, String>
        get() = sp.getString("notif_seen_apps", null)?.split('|')?.mapNotNull { p ->
            val k = p.substringBefore('='); val v = p.substringAfter('=', "")
            if (k.isEmpty()) null else k to v.ifEmpty { k }
        }?.toMap() ?: emptyMap()
        set(v) = sp.edit().putString("notif_seen_apps", v.entries.take(60).joinToString("|") { "${it.key}=${it.value.replace('|', ' ').replace('=', ' ')}" }).apply()

    var briefWeather: Boolean
        get() = sp.getBoolean("brief_weather", false)
        set(v) = sp.edit().putBoolean("brief_weather", v).apply()
    var briefCalendar: Boolean
        get() = sp.getBoolean("brief_calendar", true)
        set(v) = sp.edit().putBoolean("brief_calendar", v).apply()
    var briefBattery: Boolean
        get() = sp.getBoolean("brief_battery", true)
        set(v) = sp.edit().putBoolean("brief_battery", v).apply()
    var briefMessages: Boolean
        get() = sp.getBoolean("brief_vip", true)
        set(v) = sp.edit().putBoolean("brief_vip", v).apply()
    var briefReminders: Boolean
        get() = sp.getBoolean("brief_reminders", true)
        set(v) = sp.edit().putBoolean("brief_reminders", v).apply()

    /** SOS phone numbers, comma-separated (this phone only, never in a backup). */
    var sosContacts: String
        get() = sp.getString("sos_contacts", "") ?: ""
        set(v) = sp.edit().putString("sos_contacts", v.take(300)).apply()

    /** The inspection log new items go to. */
    var currentLog: String
        get() = sp.getString("current_log", null) ?: "General"
        set(v) = sp.edit().putString("current_log", InspectionReport.cleanName(v)).apply()

    /** The open step-by-step guide (TaskGuide JSON), so it survives the app closing. */
    var guideJson: String?
        get() = sp.getString("guide_json", null)
        set(v) = sp.edit().putString("guide_json", v).apply()

    /** 4.2.2: the media volume from before the find tone, kept until it's put back (-1: nothing to put back). */
    var findToneVolume: Int
        get() = sp.getInt("find_tone_volume", -1)
        set(v) = sp.edit().putInt("find_tone_volume", v).apply()

    /** 4.2.2: whether the alarms-and-reminders permission was there last time (a change reschedules the reminders). */
    var exactAlarmsSeen: Boolean
        get() = sp.getBoolean("exact_alarms_seen", false)
        set(v) = sp.edit().putBoolean("exact_alarms_seen", v).apply()

    /**
     * 4.2.2: a random token made once per install; the app's own notifications carry it, so the exported activity
     * runs SOS and "stop the meeting" only for them, never for another app ([IntentGuard]).
     */
    val internalToken: String
        get() = sp.getString("internal_token", null) ?: synchronized(Prefs::class.java) {
            sp.getString("internal_token", null) ?: java.util.UUID.randomUUID().toString().also { sp.edit().putString("internal_token", it).commit() }
        }

    /** "I parked here" also takes a glasses photo. */
    var parkingPhoto: Boolean
        get() = sp.getBoolean("parking_photo", true)
        set(v) = sp.edit().putBoolean("parking_photo", v).apply()

    /** Labels and document pages use a burst photo (sharper, slower). */
    var readingBurst: Boolean
        get() = sp.getBoolean("reading_burst", false)
        set(v) = sp.edit().putBoolean("reading_burst", v).apply()

    /** "Save that": live view keeps its last 30 seconds of video in memory. */
    var clipRing: Boolean
        get() = sp.getBoolean("clip_ring", true)
        set(v) = sp.edit().putBoolean("clip_ring", v).apply()

    /** Feet and miles instead of metres. */
    var imperialUnits: Boolean
        get() = sp.getBoolean("imperial_units", java.util.Locale.getDefault().country in setOf("US", "LR", "MM"))
        set(v) = sp.edit().putBoolean("imperial_units", v).apply()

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
        return n
    }

    /** Back to defaults, keeping the glasses key, AI keys, saved glasses, drive and import history. */
    fun resetToDefaults() {
        val keep = sp.all.filterKeys { k ->
            k == "user_key" || k.startsWith("ai_key_") || k == "sr_token" || k == "sr_url" || k == "sr_http_ok" || k == "drive_uri" || k == "drive_label" ||
                k == "ble_addr" || k == "ble_name" || k == "link_method" || k == "preview_action" ||
                k == "live_path" || k.startsWith("live_probe_") || k.startsWith("live_quality_") || k.startsWith("live_ack") || k.startsWith("recognizer_") ||
                k.startsWith("asked_") || k == "last_import" || k == "sos_contacts" || k == "notif_vip_people" || k == "notif_vip_apps" || k.startsWith("photo_size_") || k.startsWith("fullres_") || k == "last_seen_version" || k == "user_stopped"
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
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback

    companion object {
        const val FILE = "p3_settings"
        const val DEFAULT_ALBUM = "P3 Glasses"
        const val MAX_PRESETS = 8
        val TEXT_SCALES = listOf(0.9f, 1f, 1.15f, 1.3f)
        val BATTERY_STEPS = listOf(0, 10, 15, 20, 30)
        val TIMER_STEPS = listOf(0, 3, 5, 10)
        val HISTORY_STEPS = listOf(0, 6, 12, 24)
        val LOCK_STEPS = listOf(0, 1, 5, 15)

        /** Album names become folder names, so strip anything a folder can't hold. */
        fun cleanAlbum(raw: String): String {
            val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|]"), "").trim().take(40)
            return cleaned.ifBlank { DEFAULT_ALBUM }
        }
    }
}
