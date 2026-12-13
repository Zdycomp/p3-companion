package com.zdycomp.p3companion

import java.util.Locale

/*
 * 4.2.5, from the 4.2.4 Full glasses test (with a Gemini key): the pure rules behind four fixes, JVM-tested.
 * - [GuidedSteps]: each guided tap step waits for its gesture and keys are counted for the step that was showing
 *   when their DOWN arrived (a key up to [GuidedSteps.LATE_MS] after a step closed still counts for it).
 * - [VoiceButton]: a 5760 state change the app's own 5750 didn't cause is the glasses' voice button.
 * - [GeminiStt]: Gemini speech-to-text retries a busy answer once, then WAV, all within about 15 s.
 * - [TtsBilling]: Gemini's voice refused for billing moves replies to the phone's voice for 12 h, said once.
 */

/** 4.2.5: the Full glasses test's guided steps: how long each waits, and which step a key belongs to. */
object GuidedSteps {
    /** The longest a guided step waits for its gesture (the photo button keeps its longer window). */
    const val WAIT_MS = 10_000L
    /** A key whose DOWN arrives up to this long after a step closed still counts for that step. */
    const val LATE_MS = 1_000L
    /** Once something arrived, how long the step keeps listening for the rest (the key's up, a second key). */
    const val SETTLE_MS = 1_500L
    /** A key still held down (no up yet): the step waits this long after its down at most. */
    const val HOLD_MAX_MS = 4_000L

    /** One step's time on screen: from [startMs] (its prompt) until [endMs] (closed; [OPEN] while it's showing). */
    data class Window(val step: FullStep, val startMs: Long, val endMs: Long = OPEN)

    const val OPEN = Long.MAX_VALUE

    fun waitMs(step: FullStep): Long = maxOf(WAIT_MS, if (step == FullStep.PHOTO_BUTTON) step.windowMs else 0L)

    /**
     * The step a capture at [atMs] belongs to: the one showing then; otherwise the last one that closed at most
     * [LATE_MS] before (the glasses send a key's down up to half a second after the press). Null: no step.
     */
    fun stepFor(windows: List<Window>, atMs: Long): FullStep? {
        windows.lastOrNull { atMs >= it.startMs && atMs < it.endMs }?.let { return it.step }
        return windows.lastOrNull { it.endMs != OPEN && atMs >= it.endMs && atMs - it.endMs <= LATE_MS }?.step
    }

    /** [caps] split by step ([stepFor]); captures that belong to no step are left out. */
    fun attribute(windows: List<Window>, caps: List<Capture>): Map<FullStep, List<Capture>> {
        val out = LinkedHashMap<FullStep, MutableList<Capture>>()
        windows.forEach { out.getOrPut(it.step) { ArrayList() } }
        for (c in caps.sortedBy { it.atMs }) stepFor(windows, c.atMs)?.let { out.getOrPut(it) { ArrayList() } += c }
        return out
    }

    /**
     * When a step that started at [startMs] closes, given what arrived so far: [WAIT_MS] (or the step's own longer
     * window) with nothing; [SETTLE_MS] after the last capture once something came; a key still held is waited for
     * up to [HOLD_MAX_MS] after its down.
     */
    fun closeAt(step: FullStep, startMs: Long, caps: List<Capture>): Long {
        if (caps.isEmpty()) return startMs + waitMs(step)
        var at = caps.maxOf { it.atMs } + SETTLE_MS
        caps.filter { it.source == "key" && it.heldMs < 0 }.maxOfOrNull { it.atMs }?.let { at = maxOf(at, it + HOLD_MAX_MS) }
        return minOf(at, startMs + waitMs(step) + HOLD_MAX_MS)
    }

    /** "Now: Tap once. Waiting… 7 s left" for the screen. */
    fun waitingText(step: FullStep, leftMs: Long, got: Boolean): String =
        "Now: ${step.title}. " + if (got) "Got it, listening a moment more…" else "Waiting… ${(leftMs + 999) / 1000} s left"

    /**
     * One guided step's report line: each key (code, held ms, and how late it came after the step closed), whether a
     * 5760 push came and the other pushes, with times from the step's start.
     */
    fun line(step: FullStep, caps: List<Capture>, startMs: Long, endMs: Long): FullTest.Result {
        if (caps.isEmpty()) return FullTest.Result(step, FullTest.Status.NONE,
            "nothing arrived in ${waitMs(step) / 1000} s (no media key and no push on the link); 5760: none")
        val keys = caps.filter { it.source == "key" }
        val pushes = caps.filter { it.source == "spp" }
        val memo = pushes.filter { it.code.startsWith("5760") }
        val other = pushes.filter { !it.code.startsWith("5760") }
        fun at(c: Capture) = "@" + (c.atMs - startMs) + " ms" + if (c.atMs >= endMs) " (${c.atMs - endMs} ms after the step closed)" else ""
        val parts = ArrayList<String>()
        parts += "keys: " + if (keys.isEmpty()) "none" else keys.joinToString(", ") { k ->
            k.code + " " + at(k) + if (k.heldMs >= 0) ", held ${k.heldMs} ms" else ", no up"
        }
        parts += "5760: " + if (memo.isEmpty()) "none" else "seen " + memo.joinToString(", ") { it.code.substringAfter(':', "-") + " " + at(it) }
        if (other.isNotEmpty()) parts += "pushes: " + other.joinToString(", ") { it.code + " " + at(it) }
        return FullTest.Result(step, FullTest.Status.PASS, parts.joinToString("; "))
    }
}

/**
 * 4.2.5: the glasses' voice button. The glasses push 5760 (their voice-memo state, 0 or 1) when the app starts or
 * stops their mic stream (5750; seen about 3.5 s after 5750 01) and when their own button is pressed. A state
 * change with no 5750 from the app in the last [appCauseMs] is the button. One press may also send a media key:
 * whichever comes first runs, the other within [debounceMs] is dropped. Thread-safe.
 */
class VoiceButton(@Volatile var appCauseMs: Long = 5_000, @Volatile var debounceMs: Long = 1_000) {
    enum class Verdict(val note: String) {
        GESTURE("the glasses' voice button"),
        APP_CAUSED("from the app's own 5750"),
        SAME_STATE("no change"),
        DEBOUNCED("the same press as a media key; not run twice"),
    }

    private var last5750 = NEVER
    private var lastState: Int? = null
    private var seen = false
    private var lastGesture = NEVER
    private var lastKey = NEVER

    /** The app sent 5750 (mic stream on or off) at [now]. */
    @Synchronized fun appCommand(now: Long) { last5750 = now }

    /** How long ago the app last sent 5750, or null if it never did. */
    @Synchronized fun sinceApp(now: Long): Long? = if (last5750 == NEVER) null else now - last5750

    /** A 5760 push with [state] (null: no data) at [now]. */
    @Synchronized fun on5760(state: Int?, now: Long): Verdict {
        val changed = !seen || state == null || state != lastState
        seen = true
        lastState = state
        if (last5750 != NEVER && now - last5750 <= appCauseMs) return Verdict.APP_CAUSED
        if (!changed) return Verdict.SAME_STATE
        if (lastKey != NEVER && now - lastKey <= debounceMs) return Verdict.DEBOUNCED
        lastGesture = now
        return Verdict.GESTURE
    }

    /** The voice button's gesture did nothing (its action is "Nothing"): a media key of the same press may run. */
    @Synchronized fun unmark() { lastGesture = NEVER }

    /** A media key at [now]: false when the voice button ran within [debounceMs] (the same press), so it's dropped. */
    @Synchronized fun mediaKey(now: Long): Boolean {
        if (lastGesture != NEVER && now - lastGesture <= debounceMs) return false
        lastKey = now
        return true
    }

    private companion object { const val NEVER = Long.MIN_VALUE }
}

/**
 * 4.2.5: Gemini speech-to-text with a time limit. 4.2.4 sent the Ogg Opus once (a 503 "busy" ended there) and had a
 * 60 s read timeout per request, so a WAV answer from a busy Gemini took 51 s. Now: a busy answer (503, 429) is
 * tried once more after [RETRY_DELAY_MS], then as WAV once; every try's timeout is what is left of [TOTAL_MS].
 */
object GeminiStt {
    enum class Format(val label: String) { OGG("Ogg Opus"), WAV("WAV") }
    enum class Outcome { WORDS, NOTHING, BUSY, REFUSED, TIMEOUT, FAILED }

    /** One request: its format, the wait before it, and its own time limit. */
    data class Try(val format: Format, val delayMs: Long, val timeoutMs: Long)

    const val TOTAL_MS = 15_000L
    const val RETRY_DELAY_MS = 1_000L
    /** A try with less time than this left isn't started. */
    const val MIN_TRY_MS = 2_000L
    /** The HTTP code [AiClient] gives a request it stopped at its time limit. */
    const val TIMEOUT_CODE = 408
    const val BUSY_LINE = "Gemini is busy, try again."

    fun busy(code: Int): Boolean = code == 503 || code == 429

    /** What one try's result means. [refusal] says whether an error is Gemini turning the format down. */
    fun outcome(text: String?, error: Throwable?, refusal: (Int, String?) -> Boolean = AudioUpload::isFormatRefusal): Outcome {
        if (error == null) return if (text.isNullOrBlank()) Outcome.NOTHING else Outcome.WORDS
        val code = (error as? AiException)?.httpCode ?: 0
        return when {
            code == TIMEOUT_CODE -> Outcome.TIMEOUT
            busy(code) -> Outcome.BUSY
            refusal(code, error.message) -> Outcome.REFUSED
            else -> Outcome.FAILED
        }
    }

    /** 4.5.0: the shortest try worth starting for a [budgetMs] turn: a third of it, at least 1 s (2 s at the 6 s default). */
    fun minTry(budgetMs: Long): Long = maxOf(1_000L, budgetMs / 3)

    /** The next try after [done] (format and outcome, in order), [elapsedMs] into the turn; null: stop. */
    fun next(hasOgg: Boolean, done: List<Pair<Format, Outcome>>, elapsedMs: Long, totalMs: Long = TOTAL_MS, allowWav: Boolean = true,
             retryDelayMs: Long = RETRY_DELAY_MS, minTryMs: Long = MIN_TRY_MS): Try? {
        fun t(f: Format, delay: Long): Try? {
            val left = totalMs - elapsedMs - delay
            return if (left < minTryMs) null else Try(f, delay, left)
        }
        if (done.isEmpty()) return t(if (hasOgg) Format.OGG else Format.WAV, 0)
        val (fmt, out) = done.last()
        val oggTries = done.count { it.first == Format.OGG }
        val wavTries = done.count { it.first == Format.WAV }
        // 4.4.0: the glasses' Ogg Opus is sent as it is: a busy answer is asked again in the same format. 4.4.1: an Ogg
        // that Gemini refused or gave no words for is sent once as WAV (the decoded clip), inside the same time limit
        // (4.4.0 dropped that, so one refusal sent every glasses turn to the phone); a timeout gets no second try.
        if (!allowWav) return when {
            out == Outcome.BUSY && fmt == Format.OGG && oggTries < 2 -> t(Format.OGG, retryDelayMs)
            out == Outcome.BUSY && fmt == Format.WAV && !hasOgg && wavTries < 2 -> t(Format.WAV, retryDelayMs)
            (out == Outcome.REFUSED || out == Outcome.NOTHING) && fmt == Format.OGG && wavTries == 0 -> t(Format.WAV, 0)
            else -> null
        }
        return when (out) {
            Outcome.WORDS, Outcome.FAILED -> null
            Outcome.NOTHING, Outcome.REFUSED, Outcome.TIMEOUT -> if (fmt == Format.OGG && wavTries == 0) t(Format.WAV, 0) else null
            Outcome.BUSY -> when {
                fmt == Format.OGG && oggTries < 2 -> t(Format.OGG, retryDelayMs)
                fmt == Format.OGG && wavTries == 0 -> t(Format.WAV, retryDelayMs)
                fmt == Format.WAV && !hasOgg && wavTries < 2 -> t(Format.WAV, retryDelayMs)
                else -> null
            }
        }
    }

    /** What a whole turn gave: the words (or the last error), the format that gave them, and one log part per try. */
    class Run(val text: String?, val error: Throwable?, val format: Format?, val tries: List<String>, val gaveUpBusy: Boolean, val totalMs: Long,
              val outcomes: List<Pair<Format, Outcome>> = emptyList()) {
        val log: String get() = tries.joinToString("; ")
        /** Whether a try in [f] ended with [o]. */
        fun had(f: Format, o: Outcome): Boolean = outcomes.any { it.first == f && it.second == o }
    }

    /**
     * Runs the tries ([next]) with [send] (format, time limit in ms). [clock] and [sleep] are the time source and
     * the wait (fakes in tests). A turn that ends busy or out of time gives [gaveUpBusy].
     */
    fun run(hasOgg: Boolean, clock: () -> Long, sleep: (Long) -> Unit, totalMs: Long = TOTAL_MS,
            refusal: (Int, String?) -> Boolean = AudioUpload::isFormatRefusal, allowWav: Boolean = true,
            retryDelayMs: Long = RETRY_DELAY_MS, minTryMs: Long = MIN_TRY_MS,
            send: (Format, Long) -> Result<String?>): Run {
        val t0 = clock()
        val done = ArrayList<Pair<Format, Outcome>>()
        val log = ArrayList<String>()
        var last: Result<String?>? = null
        var lastFmt: Format? = null
        while (true) {
            val next = next(hasOgg, done, clock() - t0, totalMs, allowWav, retryDelayMs, minTryMs) ?: break
            if (next.delayMs > 0) sleep(next.delayMs)
            val s = clock()
            val r = send(next.format, next.timeoutMs)
            val ms = clock() - s
            val out = outcome(r.getOrNull(), r.exceptionOrNull(), refusal)
            done += next.format to out
            last = r; lastFmt = next.format
            log += "${next.format.label} ${out.name.lowercase(Locale.US)} in $ms ms" +
                (r.exceptionOrNull()?.let { e -> " (" + ((e as? AiException)?.httpCode?.takeIf { it != 0 }?.let { "$it " } ?: "") + (e.message ?: e.javaClass.simpleName) + ")" } ?: "")
            if (out == Outcome.WORDS) break
        }
        val total = clock() - t0
        val end = done.lastOrNull()?.second
        val busyEnd = end == Outcome.BUSY || end == Outcome.TIMEOUT || (done.isEmpty())
        if (done.isEmpty()) log += "no time left to ask"
        return Run(last?.getOrNull()?.takeIf { it.isNotBlank() }, last?.exceptionOrNull(), lastFmt, log, busyEnd, total, done.toList())
    }

    /**
     * After a turn that ended busy: the phone's speech recognizer's words when it caught any, else null and the turn
     * says [BUSY_LINE].
     */
    fun fallback(phoneText: String?): String? = phoneText?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * 4.2.5: Gemini's voice refused because the Google account has no billing (or no TTS quota): replies use the phone's
 * Google voice for the rest of the run and for [COOLDOWN_MS], the reason is said once, and AI setup offers "Try
 * Gemini voice again". Gemini's text and speech-to-text keep working (they don't need billing).
 */
object TtsBilling {
    const val LINE = "Gemini's voice needs billing on your Google account; using the phone voice"

    private val WORDS = listOf("billing", "credit", "quota", "resource_exhausted", "resource exhausted", "payment", "prepay", "paid tier", "free tier")

    /** Whether a Gemini voice error ([code], its message and the raw detail) is about billing, credit or quota. */
    fun isBilling(code: Int, message: String?, detail: String? = null): Boolean {
        if (code !in setOf(400, 402, 403, 429)) return false
        if (code == 402) return true
        val t = ((message ?: "") + " " + (detail ?: "")).lowercase(Locale.US)
        if (t.contains("api key not valid") || t.contains("api_key_invalid")) return false
        // 4.4.1: a 429 is a rate limit ("busy": the phone's voice for this answer only), whatever words come with it:
        // Google's standard 429 text says "please check your plan and billing details" on every per-minute limit,
        // and 4.4.0 read that as billing and locked Gemini's voice. The one exception is a quota of 0 ("limit: 0":
        // the model isn't in this key's tier at all), which can never pass by waiting.
        if (code == 429) return AiWire.quotaZero(detail) || AiWire.quotaZero(message)
        return WORDS.any { it in t }
    }

    /** 4.4.0: a Gemini voice error that only means busy now (429 rate limit, 503): the phone's voice this time, no lock. */
    fun isBusy(code: Int, message: String?, detail: String? = null): Boolean =
        (code == 429 && !isBilling(code, message, detail)) || code == 503

    /** 4.4.1: after a busy answer Gemini's voice is skipped for this long (4.0 paused 60 s; 4.4.0 not at all). */
    const val BUSY_PAUSE_MS = 15_000L

    /** The failure time to keep after a busy answer so that a [retryMs] pause ends [BUSY_PAUSE_MS] from [now]. */
    fun busyFailedAt(now: Long, retryMs: Long, pauseMs: Long = BUSY_PAUSE_MS): Long = now - retryMs + pauseMs

    /**
     * 4.3.0: a short fingerprint of the key that was refused (the first 12 hex digits of its SHA-256), kept instead of
     * the key itself, so the block lasts until the key changes.
     */
    fun keyTag(key: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    /**
     * 4.3.0: Gemini's voice is off now: refused for billing in this run, or refused for this very key before
     * ([refusedTag] from Prefs). It stays off until the key changes or the owner presses "Try Gemini's voice again".
     */
    fun blocked(thisRun: Boolean, refusedTag: String?, key: String?): Boolean =
        thisRun || (key != null && refusedTag != null && refusedTag == keyTag(key))

    /** For Advanced › Voice. */
    const val SETUP_LINE = "Gemini's voice needs billing on your Google account, so replies use the phone's Google voice until the key changes."

    /** In-memory state for this run (the refused key's tag is kept in Prefs). */
    @Volatile var blockedThisRun = false
    @Volatile var announced = false
}
