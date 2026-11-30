package com.zdycomp.p3companion

/*
 * 4.2: taps that arrive as Bluetooth media keys (AVRCP passthrough), docs/PROTOCOL-RESEARCH.md §5.
 * Pure Kotlin (no android.*), JVM-tested. HardwareKeys feeds every key down and up here; this file says
 * which gesture each press is (single, double or long play/pause, next, previous, voice key) and when the
 * app should hold the media keys at all.
 */

/** Who the glasses' taps go to (Settings › Glasses buttons). */
enum class TapsControl(val label: String) {
    APP("P3 Companion"),
    MUSIC("My music app"),
}

object MediaKeys {
    // Android KeyEvent codes (kept as numbers so this file needs no android classes).
    const val HEADSETHOOK = 79
    const val PLAY_PAUSE = 85
    const val NEXT = 87
    const val PREVIOUS = 88
    const val PLAY = 126
    const val PAUSE = 127
    const val ASSIST = 219
    const val VOICE_ASSIST = 231

    enum class Kind { PLAY_PAUSE, NEXT, PREVIOUS, VOICE }

    fun kindOf(keyCode: Int): Kind? = when (keyCode) {
        PLAY_PAUSE, HEADSETHOOK, PLAY, PAUSE -> Kind.PLAY_PAUSE
        NEXT -> Kind.NEXT
        PREVIOUS -> Kind.PREVIOUS
        VOICE_ASSIST, ASSIST -> Kind.VOICE
        else -> null
    }

    /**
     * Whether the app should hold the media keys now. 4.2.2: "My music app" never holds them (the music app always
     * has them, voice chat included). "P3 Companion" holds them while the glasses are connected and the app is on
     * screen ([foreground]), or off screen only when the tap's action works there ([worksInBackground]); never while
     * another app's music has them ([otherMusicPlaying]). The old "always" switch holds them whenever the app may.
     * [pinned] (a test that captures the keys) holds them whatever else happens.
     */
    fun shouldHold(control: TapsControl, glassesConnected: Boolean, voiceChat: Boolean, otherMusicPlaying: Boolean, always: Boolean,
                   pinned: Boolean = false, foreground: Boolean = true, worksInBackground: Boolean = false): Boolean = when {
        pinned -> true
        control == TapsControl.MUSIC -> false
        !foreground && !worksInBackground -> false
        voiceChat || always -> true
        otherMusicPlaying -> false
        else -> glassesConnected
    }

    /**
     * 4.2.3: how the app holds the media keys. [OWN]: the session is active, reports "playing" and a silent clip
     * really loops, so Android and the glasses treat the app as the player and every tap reaches it. [HOLD]: the
     * 4.2.2 background hand-off (the session only, a short clip when it starts). [RELEASE]: another app has them.
     */
    enum class KeyMode { OWN, HOLD, RELEASE }

    /**
     * 4.2.3: the ownership decision. A capturing test ([pinned]) always owns. "My music app" never holds the keys
     * otherwise. "P3 Companion" owns them while the app is on screen ([foreground]) or a glasses feature runs
     * ([featureRunning]: voice chat, a guide, a page scan, a meeting, look with me), as long as the glasses are
     * connected (or voice chat or the "always" switch is on); other apps' music doesn't take them away then. With
     * none of that, the 4.2.2 rules ([shouldHold] off screen) decide between [KeyMode.HOLD] and [KeyMode.RELEASE].
     */
    fun keyMode(control: TapsControl, pinned: Boolean, foreground: Boolean, featureRunning: Boolean, glassesConnected: Boolean,
                voiceChat: Boolean, otherMusicPlaying: Boolean, always: Boolean, worksInBackground: Boolean): KeyMode = when {
        pinned -> KeyMode.OWN
        control == TapsControl.MUSIC -> KeyMode.RELEASE
        (foreground || featureRunning) && (glassesConnected || voiceChat || always) -> KeyMode.OWN
        shouldHold(control, glassesConnected, voiceChat, otherMusicPlaying, always, foreground = false, worksInBackground = worksInBackground) -> KeyMode.HOLD
        else -> KeyMode.RELEASE
    }

    // PlaybackState values (kept as numbers so this file needs no android classes).
    const val STATE_PLAYING = 3
    const val ACTION_STOP = 1L
    const val ACTION_PAUSE = 2L
    const val ACTION_PLAY = 4L
    const val ACTION_SKIP_TO_PREVIOUS = 16L
    const val ACTION_SKIP_TO_NEXT = 32L
    const val ACTION_PLAY_PAUSE = 512L

    /** 4.2.3: every transport action the session says it handles, so no key is "not supported" and sent elsewhere. */
    const val ACTIONS = ACTION_PLAY or ACTION_PAUSE or ACTION_PLAY_PAUSE or ACTION_SKIP_TO_NEXT or ACTION_SKIP_TO_PREVIOUS or ACTION_STOP

    /**
     * 4.2.3: the playback state to set again after a key: always "playing" while the app holds the keys, so the
     * glasses (which send play or pause from the state the phone reports) keep sending the same key for a tap.
     * Null: the keys aren't held, nothing to set.
     */
    fun stateAfterKey(mode: KeyMode): Int? = if (mode == KeyMode.RELEASE) null else STATE_PLAYING

    /**
     * 4.2.4: whether the session's playback state needs setting again: only when it isn't "playing" or the session
     * isn't active. 4.2.3 set it after every key down and up (with a new time each time), so every tap sent the
     * glasses a fresh play-status report over AVRCP.
     */
    fun needsPlayingState(current: Int?, active: Boolean): Boolean = current != STATE_PLAYING || !active

    /**
     * 4.2.4: what the app plays to keep the media keys. [loop]: the silent clip loops (4.2.3, now only with Settings ›
     * "Keep audio link open for taps", or the Quick check's audio-link phase). [clip]: one short silent clip, so Android
     * counts the app as the latest media player and routes the keys to its session.
     */
    data class AudioPlan(val loop: Boolean, val clip: Boolean)

    /** 4.2.4: what is using the Bluetooth link now, so the app's own audio keeps off it. */
    enum class Busy(val label: String) {
        LIVE_VIEW("live view"),
        PHOTO("a photo is coming over"),
        CALL_AUDIO("call audio is up"),
        GLASSES_MIC("the glasses' mic is streaming"),
        VOICE_CHAT("voice chat"),
        VOICE_TURN("a voice turn"),
        SPEAKING("speech is playing"),
        RECORDING("a recording"),
    }

    /**
     * 4.2.4: the app's own audio for the keys. A looping clip keeps the Bluetooth media link (A2DP) streaming all the
     * time the app is open, sharing the air with live video, the glasses' mic and photos, and with call audio and
     * speech. So by default the app plays one short clip when it takes the keys (or comes on screen, or after another
     * app played), keeps "playing" in its session's state, and loops nothing. While something is [busy] nothing
     * plays and a needed clip waits, with one exception: in live view, when another app's music has taken the keys
     * ([keysLost]), the short clip still plays, or no tap would reach the app for as long as live view stays open.
     * [testLink] (the Quick check) loops whatever else runs.
     */
    fun audioPlan(mode: KeyMode, keepLink: Boolean, busy: Busy?, claimNeeded: Boolean, keysLost: Boolean = false,
                  testLink: Boolean = false): AudioPlan = when {
        testLink -> AudioPlan(loop = true, clip = false)
        mode == KeyMode.RELEASE -> AudioPlan(loop = false, clip = false)
        busy != null -> AudioPlan(loop = false, clip = claimNeeded && keysLost && busy == Busy.LIVE_VIEW)
        mode == KeyMode.OWN && keepLink -> AudioPlan(loop = true, clip = false)
        else -> AudioPlan(loop = false, clip = claimNeeded)
    }

    /** 4.2.4: what uses the Bluetooth link now (the first that applies), or null when it's free. */
    fun audioBusy(liveView: Boolean, photoTransfer: Boolean, callAudio: Boolean, glassesMic: Boolean, voiceChat: Boolean,
                  voiceTurn: Boolean, speaking: Boolean, recording: Boolean): Busy? = when {
        callAudio -> Busy.CALL_AUDIO
        glassesMic -> Busy.GLASSES_MIC
        photoTransfer -> Busy.PHOTO
        voiceChat -> Busy.VOICE_CHAT
        voiceTurn -> Busy.VOICE_TURN
        speaking -> Busy.SPEAKING
        recording -> Busy.RECORDING
        liveView -> Busy.LIVE_VIEW
        else -> null
    }

    /** 4.2.4: the claim clip's length: long enough for Android to see the app play, short enough to free the link at once. */
    const val CLAIM_MS = 400

    /** 4.2.3: MediaSession.Callback calls (a controller's play, pause, …), by name, as the key they stand for. */
    const val CB_PLAY = "onPlay"
    const val CB_PAUSE = "onPause"
    const val CB_STOP = "onStop"
    const val CB_NEXT = "onSkipToNext"
    const val CB_PREVIOUS = "onSkipToPrevious"

    fun callbackKind(name: String): Kind? = when (name) {
        CB_PLAY, CB_PAUSE, CB_STOP -> Kind.PLAY_PAUSE
        CB_NEXT -> Kind.NEXT
        CB_PREVIOUS -> Kind.PREVIOUS
        else -> null
    }

    /**
     * 4.2.3: the gesture a key press stands for on these glasses. Play, pause, play/pause and the headset hook are
     * the tap (a tap, a hold and both swipes); next and previous are the double tap (the glasses send one or the
     * other depending on the playback state the phone reports), so both run the "Double tap" row.
     */
    fun forGlasses(g: Gesture): Gesture = if (g == Gesture.MEDIA_PREVIOUS) Gesture.MEDIA_NEXT else g

    /** 4.2.3: the gesture one key code arrives as, after [forGlasses] (null: not a key the app uses). */
    fun gestureOf(keyCode: Int): Gesture? = when (kindOf(keyCode)) {
        Kind.PLAY_PAUSE -> Gesture.MEDIA_PLAY_PAUSE
        Kind.NEXT, Kind.PREVIOUS -> Gesture.MEDIA_NEXT
        Kind.VOICE -> Gesture.VOICE_KEY
        null -> null
    }

    /**
     * 4.2.3: whether another app plays music, from the number of music streams playing now. The app's own silent
     * loop (4.2.4: or claim clip) is a music stream too (so Android counts the app as playing); [ownLoop] takes it out.
     */
    fun otherMusic(musicStreams: Int, ownLoop: Boolean): Boolean = musicStreams - (if (ownLoop) 1 else 0) > 0

    // AudioAttributes values (kept as numbers so this file needs no android classes).
    const val USAGE_MEDIA = 1
    const val USAGE_GAME = 14
    const val CONTENT_TYPE_SPEECH = 1
    const val CONTENT_TYPE_SONIFICATION = 4
    const val CONTENT_TYPE_MUSIC = 2

    /** 4.2.2: whether one playing stream is another app's music (beeps, tones and speech aren't). */
    fun isMusic(usage: Int, contentType: Int): Boolean =
        (usage == USAGE_MEDIA || usage == USAGE_GAME) && contentType != CONTENT_TYPE_SPEECH && contentType != CONTENT_TYPE_SONIFICATION

    /** A short silent clip (16-bit mono PCM) that makes Android route media buttons to the app's session. */
    fun silentPcm(ms: Int, rate: Int = 16_000): ShortArray = ShortArray((rate.toLong() * ms.coerceIn(50, 2_000) / 1000).toInt())

    /** 4.2.3: the time and the key mode after a key's log line: " at 81234 ms (keys own)". */
    fun rawSuffix(atMs: Long, mode: String): String = " at $atMs ms (keys ${mode.lowercase()})"

    /** One log line for a key: "KEYCODE_MEDIA_PLAY_PAUSE (85) up, held 120 ms, 830 ms after the last key → Media key: play/pause". */
    fun logLine(name: String, code: Int, down: Boolean, heldMs: Long, gapMs: Long, gestures: List<Gesture>): String =
        "Key from the headset: $name ($code) ${if (down) "down" else "up"}" +
            (if (!down && heldMs >= 0) ", held $heldMs ms" else "") +
            (if (down && gapMs >= 0) ", $gapMs ms after the last key" else "") +
            if (gestures.isEmpty()) "" else " → " + gestures.joinToString { it.label }
}

/**
 * Turns media-key downs and ups into gestures. Play/pause: one short press is [Gesture.MEDIA_PLAY_PAUSE],
 * two within [doubleMs] are [Gesture.MEDIA_DOUBLE], one held [longMs] or more is [Gesture.MEDIA_LONG]
 * (also when Android marks the key as a long press). When double press does nothing, a press fires at once.
 * Some headsets send only the down: until an up has been seen, presses are judged on the down alone.
 */
class MediaKeyMapper(
    private val waitForDouble: Boolean = true,
    val doubleMs: Long = 400,
    val longMs: Long = 600,
) {
    private var downAt = -1L
    private var longFired = false
    private var pendingAt = -1L
    private var upsSeen = false
    private var lastKeyAt = -1L
    /** Time since the key before this one, for the log; -1 for the first. */
    var lastGapMs = -1L; private set
    /** How long the last play/pause was held, for the log; -1 when unknown. */
    var lastHeldMs = -1L; private set

    fun down(kind: MediaKeys.Kind, now: Long, repeat: Int = 0, longPressFlag: Boolean = false): List<Gesture> {
        if (repeat == 0) { lastGapMs = if (lastKeyAt < 0) -1 else now - lastKeyAt; lastKeyAt = now }
        return when (kind) {
            MediaKeys.Kind.NEXT -> if (repeat > 0) emptyList() else flush() + Gesture.MEDIA_NEXT
            MediaKeys.Kind.PREVIOUS -> if (repeat > 0) emptyList() else flush() + Gesture.MEDIA_PREVIOUS
            MediaKeys.Kind.VOICE -> if (repeat > 0) emptyList() else flush() + Gesture.VOICE_KEY
            MediaKeys.Kind.PLAY_PAUSE -> {
                if (repeat == 0) {
                    downAt = now
                    longFired = false
                    if (!upsSeen) short(now) else emptyList()
                } else if (!longFired && downAt >= 0 && (longPressFlag || now - downAt >= longMs)) {
                    longFired = true
                    pendingAt = -1
                    listOf(Gesture.MEDIA_LONG)
                } else emptyList()
            }
        }
    }

    fun up(kind: MediaKeys.Kind, now: Long): List<Gesture> {
        if (kind != MediaKeys.Kind.PLAY_PAUSE) return emptyList()
        val wasUpsSeen = upsSeen
        upsSeen = true
        val held = if (downAt >= 0) now - downAt else -1
        lastHeldMs = held
        downAt = -1
        if (longFired) { longFired = false; return emptyList() }
        if (!wasUpsSeen) {
            // The down was already judged on its own; a long hold still counts as long.
            return if (held >= longMs) { pendingAt = -1; listOf(Gesture.MEDIA_LONG) } else emptyList()
        }
        if (held >= longMs) return flush() + Gesture.MEDIA_LONG
        return short(now)
    }

    private fun short(now: Long): List<Gesture> {
        if (!waitForDouble) return listOf(Gesture.MEDIA_PLAY_PAUSE)
        if (pendingAt >= 0 && now - pendingAt <= doubleMs) { pendingAt = -1; return listOf(Gesture.MEDIA_DOUBLE) }
        val out = if (pendingAt >= 0) listOf(Gesture.MEDIA_PLAY_PAUSE) else emptyList()
        pendingAt = now
        return out
    }

    /** Call [doubleMs] after a press: a single press still waiting for a second one fires. */
    fun poll(now: Long): List<Gesture> = if (pendingAt >= 0 && now - pendingAt > doubleMs) flush() else emptyList()

    private fun flush(): List<Gesture> = if (pendingAt >= 0) { pendingAt = -1; listOf(Gesture.MEDIA_PLAY_PAUSE) } else emptyList()

    val waiting: Boolean get() = pendingAt >= 0
}
