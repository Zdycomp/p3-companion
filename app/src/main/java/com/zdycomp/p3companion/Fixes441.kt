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
    fun coolingDown(score: Int, failedAt: Long, readySince: Long, now: Long): Boolean =
        score <= VoiceChoice.SKIP_AT && failedAt > 0 && readySince <= failedAt && now >= failedAt && now - failedAt < MS
}
