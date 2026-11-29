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

    // AudioAttributes values (kept as numbers so this file needs no android classes).
    const val USAGE_MEDIA = 1
    const val USAGE_GAME = 14
    const val CONTENT_TYPE_SPEECH = 1
    const val CONTENT_TYPE_SONIFICATION = 4

    /** 4.2.2: whether one playing stream is another app's music (beeps, tones and speech aren't). */
    fun isMusic(usage: Int, contentType: Int): Boolean =
        (usage == USAGE_MEDIA || usage == USAGE_GAME) && contentType != CONTENT_TYPE_SPEECH && contentType != CONTENT_TYPE_SONIFICATION

    /** A short silent clip (16-bit mono PCM) that makes Android route media buttons to the app's session. */
    fun silentPcm(ms: Int, rate: Int = 16_000): ShortArray = ShortArray((rate.toLong() * ms.coerceIn(50, 2_000) / 1000).toInt())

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
