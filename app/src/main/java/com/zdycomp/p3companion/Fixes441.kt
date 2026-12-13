package com.zdycomp.p3companion

/*
 * 4.4.1: the pure rules behind the bug-hunt fixes of Dec 7, 2026 (docs: bug-hunt-2026-12-07), kept free of Android
 * so the JVM tests cover them. Each one is used by the class named in its comment.
 */

/** XkGlasses: what the live view state becomes after a 5710 push or a 5720 reply. */
object LivePreviewState {
    /**
     * A 5710 push [v] (1 open, 2 busy) while the app's state is [current]. After the app closed live view (OFF) the
     * glasses answer the close with 02: that changes nothing (4.4.0 set BUSY and every voice turn then used the phone).
     */
    fun onPush(current: XkGlasses.Preview, v: Int): XkGlasses.Preview = when {
        current == XkGlasses.Preview.OFF -> XkGlasses.Preview.OFF
        v == 1 -> XkGlasses.Preview.ON
        v == 2 -> XkGlasses.Preview.BUSY
        else -> current
    }

    /** The state an open's 5720 reply code gives (the reply alone decides, never a push that raced it). */
    fun verdict(code: Int?): XkGlasses.Preview = when (code) {
        null, 0 -> XkGlasses.Preview.ON
        2 -> XkGlasses.Preview.BUSY
        3, 4, 6 -> XkGlasses.Preview.UNSUPPORTED
        else -> XkGlasses.Preview.OFF
    }
}

/** XkGlasses.scheduleReconnect: quick retries for about 3 minutes after a drop, then wait for a wake event. */
object ReconnectCap {
    enum class Step { BACKOFF, SETTLE, WAIT_FOR_WAKE }

    /** The cap is checked before the settle wait, so links that keep dying within 5 s stop retrying too. */
    fun step(now: Long, retryStart: Long, settling: Boolean, capMs: Long): Step = when {
        now - retryStart > capMs -> Step.WAIT_FOR_WAKE
        settling -> Step.SETTLE
        else -> Step.BACKOFF
    }

    /** The retry count goes back to 0 only once a link has stayed up past the early-death window. */
    fun stayedUp(up: Boolean, upMs: Long): Boolean = up && upMs > DropRecovery.EARLY_DEATH_MS
}

/** Assistant: the glasses' data-link mic after two failed starts in a row rests a while, then is tried again. */
object MicCooldown {
    /** How long it rests (4.4.0: for good, until Test voice). */
    const val MS = 10 * 60_000L
    const val WHY = "the glasses' mic failed twice in a row; it's tried again after a 10-minute rest or the next connect"

    /**
     * Whether it still rests: its [score] is at the skip mark, it failed at [failedAt] (0: not in this run), on the
     * current link (it became ready at [readySince], before the failure), less than [MS] ago.
     */
    fun coolingDown(score: Int, failedAt: Long, readySince: Long, now: Long, restMs: Long = MS): Boolean =
        restMs > 0 && score <= VoiceChoice.SKIP_AT && failedAt > 0 && readySince <= failedAt && now >= failedAt && now - failedAt < restMs
}

/**
 * LiveView's VideoPipeline: the units since the last key picture, numbered, so a new Surface or a new recording can
 * start from that key picture. A key picture starts the list again; units before the first one aren't kept; past
 * [max] units the list is dropped (a key picture that old is no use). Thread-safe.
 */
class SinceEntry<T>(private val max: Int) {
    private val items = ArrayList<Pair<Long, T>>()

    @Synchronized fun add(seq: Long, item: T, entry: Boolean) {
        if (entry) items.clear()
        if (entry || items.isNotEmpty()) items += seq to item
        if (items.size > max) items.clear()
    }

    @Synchronized fun snapshot(): List<Pair<Long, T>> = items.toList()

    companion object {
        /** About 30 s at 30 fps. */
        const val MAX_UNITS = 900
        /** A new Surface decodes at most this many units at once (10 s); more waits for the next key picture, 2 s at most. */
        const val MAX_REPLAY = 300
    }
}

/** Assistant.askAi: when a question goes to Google Search instead of the app's functions. */
object WebSearchGate {
    /** Words that name something the app does (4.4.0 sent "set a timer right now" or "a picture of the snow" to search). */
    private val APP_ACTION = Regex(
        "\\b(?:photos?|pictures?|pics?|snapshot|gallery|selfie|timers?|alarms?|volume|louder|quieter|turn (?:it|the (?:sound|music|volume)) (?:up|down)|" +
            "live view|flashlight|torch|memo|recording|record|translate|battery|remember|parked|park|clip|my glasses|voice chat|screen)\\b")

    fun namesAppAction(text: String): Boolean = APP_ACTION.containsMatchIn(text.lowercase(java.util.Locale.ROOT))

    /** Search only for a question about current facts that names no app action ([AiRoute.webSearch] decides the rest). */
    fun wanted(hasGemini: Boolean, webOn: Boolean, text: String, withPicture: Boolean): Boolean =
        AiRoute.webSearch(hasGemini, webOn, WebAnswers.looksCurrent(text) && !namesAppAction(text), withPicture)
}

/** Assistant: hold to talk on the phone's recognizer keeps listening across pauses until the button is let go. */
object HoldText {
    /** The words of every listen of one hold, in order. */
    fun join(parts: List<String>, last: String?): String =
        (parts + listOfNotNull(last)).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    /** A hold longer than this ends by itself (the recognizer is asked again after each pause). */
    const val MAX_MS = 60_000L
}

/** XkGlasses: a stop of the glasses' mic stream that was queued before a newer start must not stop the new one. */
class MicStreamGate {
    @Volatile var gen = 0
        private set

    /** A stream starts: its number. */
    @Synchronized fun started(): Int = ++gen

    /** Whether a stop asked when the stream number was [ticket] is still for the current stream. */
    fun stillCurrent(ticket: Int): Boolean = ticket == gen
}

/** Assistant: a glasses voice-chat turn whose mic stream went silent (link dropped, stream stalled) moves on. */
object ChatStall {
    /** No decoded sound this long while a turn listens: the stream stalled (the glasses send sound all the time). */
    const val MS = 4_000L

    fun stalled(stopped: Boolean, linked: Boolean, lastPcmAt: Long, listenedSince: Long, now: Long, stallMs: Long = MS): Boolean =
        stopped || !linked || now - maxOf(lastPcmAt, listenedSince) > stallMs
}

/** GlassesEvents: the link dropped (connected or busy, then idle): "find my glasses" saves where they were last seen. */
object LastSeen {
    fun dropped(before: XkGlasses.State?, now: XkGlasses.State): Boolean =
        (before == XkGlasses.State.READY || before == XkGlasses.State.BUSY) && now == XkGlasses.State.IDLE
}

/** PhonePlace.heading: the compass's magnetic heading turned to true north (the bearings to places are from true north). */
object Compass {
    /** [magnetic] in degrees plus [declination] (east positive, as GeomagneticField gives it), in 0 until 360. */
    fun trueHeading(magnetic: Double, declination: Double): Double = ((magnetic + declination) % 360 + 360) % 360
}

/**
 * MainActivity in the background: a media key from the glasses runs only when it isn't the same press as the voice
 * button's 5760 or the rear button's C101 (4.4.0 ran the tap's action for both). The play/pause is held [holdMs] so a
 * C101 that comes after it still takes it back.
 */
class BackgroundKeyFilter(private val voiceButton: VoiceButton, rearUsed: Boolean = true,
                          rear: RearButtonFilter = RearButtonFilter(rearUsed = rearUsed)) {
    private val rear = rear
    val holdMs: Long get() = rear.holdMs
    val waiting: Boolean get() = rear.waiting

    @Synchronized fun key(g: Gesture, now: Long): List<Gesture> = if (!voiceButton.mediaKey(now)) emptyList() else rear.key(g, now)

    @Synchronized fun c101(now: Long): List<Gesture> = rear.rear(now)

    @Synchronized fun poll(now: Long): List<Gesture> = rear.poll(now)
}
