package com.zdycomp.p3companion

import java.util.Locale

/**
 * 4.8.0: the glasses' own wake word (docs/PROTOCOL-NOTES.md §5; the 2026-12-30 LensMoo log study, §1.4 and R1).
 *
 * - `C10A` action 3, no data, reads the switch. The glasses answer in the push form with one byte: `01` on, `00` off.
 * - `C109` action 3 with `[01]` turns it on; the answer `[00]` means OK. `[00]` turning it off is inferred.
 * - The wake phrase and what the glasses send when it fires are not known yet: [WakeRouter] handles the likely frames
 *   and the Device check's W1 lists every frame seen, so the next release can map them.
 *
 * Both nodes go out with the request builder as it is: with format 00 and data under 256 bytes our `[len BE2][00]`
 * header is byte for byte LensMoo's `[format 00][len LE2]` (tested in WakeWordTest). Pure Kotlin, JVM-tested.
 */
object WakeWord {
    const val READ_NODE = "C10A"
    const val SET_NODE = "C109"

    /** A guess: the phrase isn't in the log. W1 says to use the one on LensMoo's Voice Wake-up screen if this fails. */
    const val PHRASE_GUESS = "Hey NovaSight"

    /** The log line a voice turn started by the wake word writes (MainActivity), which W1 looks for. */
    const val LOG_TURN = "Wake word: voice turn from"

    /** The log line for `5760 = 1` with no app command, which runs the voice button's action (a voice turn by default). */
    const val LOG_MIC_STATE = "Wake word: 5760 = 1 with no app command"

    /** How long W1 listens for the wake word. */
    const val TEST_MS = 20_000L

    fun readFrame(order: Int, requestId: Int): Xk.Frame = Xk.control(order, READ_NODE, Xk.ACTION_EXECUTE, requestId)

    fun setData(on: Boolean): ByteArray = byteArrayOf(if (on) 1 else 0)

    fun setFrame(order: Int, requestId: Int, on: Boolean): Xk.Frame = Xk.control(order, SET_NODE, Xk.ACTION_EXECUTE, requestId, setData(on))

    /** The switch from a `C10A` answer: true on, false off, null when there was no answer, an error or other bytes. */
    fun state(f: Xk.Frame?): Boolean? {
        if (f == null || f.node != READ_NODE) return null
        if (f.replyType == Xk.FMT_ERRCODE) return null
        val d = f.data
        if (d.size != 1) return null
        return when (d[0].toInt() and 0xFF) { 1 -> true; 0 -> false; else -> null }
    }

    enum class SetOutcome { OK, REFUSED, NO_ANSWER }

    /** What a `C109` answer says: `[00]` (or error code 0) is OK. */
    fun setOutcome(f: Xk.Frame?): SetOutcome {
        if (f == null) return SetOutcome.NO_ANSWER
        f.errCode?.let { return if (it == 0) SetOutcome.OK else SetOutcome.REFUSED }
        val d = f.data
        return if (d.isEmpty() || (d[0].toInt() and 0xFF) == 0) SetOutcome.OK else SetOutcome.REFUSED
    }

    fun label(state: Boolean?): String = when (state) { true -> "on"; false -> "off"; null -> "unknown" }

    /** The log line for a read. */
    fun readLine(f: Xk.Frame?, why: String): String = "Wake word on the glasses: " + when {
        f == null -> "no answer to C10A ($why)"
        f.replyType == Xk.FMT_ERRCODE -> "C10A refused (${Xk.errorText(f.errCode ?: 1)}) ($why)"
        state(f) == null -> "C10A answered " + f.data.joinToString(" ") { "%02X".format(it) }.ifEmpty { "nothing" } + " (not 00 or 01) ($why)"
        else -> label(state(f)) + " ($why)"
    }
}

/**
 * 4.8.0: reads and sets the glasses' wake word with the link's request function ([request]: node, action, data, timeout).
 * [read] sends only `C10A`; only [userSet], which runs on Rick's switch in Settings › Glasses, sends `C109`.
 */
class WakeSwitch(
    private val request: (node: String, action: Int, data: ByteArray, timeoutMs: Long) -> Xk.Frame?,
    private val log: (String) -> Unit,
) {
    /** The last state read from the glasses (null: not read on this link, or no answer). */
    @Volatile var state: Boolean? = null; private set

    /** Reads `C10A`; keeps the state it says, or unknown. */
    fun read(why: String): Boolean? {
        val f = request(WakeWord.READ_NODE, Xk.ACTION_EXECUTE, ByteArray(0), READ_MS)
        log(WakeWord.readLine(f, why))
        state = WakeWord.state(f)
        return state
    }

    /** Rick's switch: `C109 [01]` or `[00]`, then `C10A` read back. Says what happened in one line. */
    fun userSet(on: Boolean): String {
        val f = request(WakeWord.SET_NODE, Xk.ACTION_EXECUTE, WakeWord.setData(on), SET_MS)
        val outcome = WakeWord.setOutcome(f)
        log("Wake word: you turned it ${if (on) "on" else "off"} → C109 " + (if (on) "01" else "00") + ": " + when (outcome) {
            WakeWord.SetOutcome.OK -> "OK"
            WakeWord.SetOutcome.REFUSED -> "refused" + (f?.errCode?.let { " (${Xk.errorText(it)})" } ?: " (" + f!!.data.joinToString(" ") { "%02X".format(it) } + ")")
            WakeWord.SetOutcome.NO_ANSWER -> "no answer"
        })
        val now = read("read back after the change")
        return when {
            now == on -> "Wake word on the glasses: ${WakeWord.label(on)}."
            now == null -> "Sent. The glasses didn't say whether the wake word is on (no answer to the read)."
            outcome == WakeWord.SetOutcome.REFUSED -> "The glasses refused the change; the wake word is ${WakeWord.label(now)}."
            else -> "The glasses still say the wake word is ${WakeWord.label(now)}."
        }
    }

    /** A `C10A` the glasses sent by themselves (no request waiting). Nothing is sent back but the link ack. */
    fun pushed(data: ByteArray) {
        val v = if (data.size == 1) when (data[0].toInt() and 0xFF) { 1 -> true; 0 -> false; else -> null } else null
        if (v != null) state = v
        log("Wake word: the glasses reported it " + (v?.let { WakeWord.label(it) } ?: "as " + data.joinToString(" ") { "%02X".format(it) }))
    }

    /** The link is gone: the next link reads it again. */
    fun forget() { state = null }

    companion object {
        const val READ_MS = 1_500L
        const val SET_MS = 2_000L
    }
}

/**
 * 4.8.0: decides when a glasses event is the wake word and starts one voice turn. The frames are a guess (none was seen
 * in the log): the mic state `5760 = 1` with no app command (it already runs the voice button's action, so it is only
 * [noteStarted] here), `0x1F` mic audio starting with no app stream, and a `C1xx` push the app has no meaning for.
 * One wake starts one turn: nothing starts while a turn runs, nor within [dedupeMs] of the last start. Audio and
 * pushes are skipped while the switch reads off. Also keeps the W1 wake test's list of frames. Thread-safe.
 */
class WakeRouter(@Volatile var dedupeMs: Long = 10_000L) {
    enum class Source(val label: String) {
        MIC_STATE("the glasses' mic state (5760 = 1)"),
        AUDIO("the glasses' mic audio (0x1F) starting by itself"),
        PUSH("a C1xx push"),
    }

    data class Decision(val start: Boolean, val note: String)

    private var lastStart = NEVER
    private var testFrom = NEVER
    private var testUntil = NEVER
    private val seen = ArrayList<String>()

    /**
     * A candidate wake event at [now]. [turnActive]: a voice turn, voice chat, memo or the app's own mic stream is
     * running. [switchState]: the last read of the switch (null unknown).
     */
    @Synchronized fun on(source: Source, detail: String, now: Long, turnActive: Boolean, switchState: Boolean?): Decision {
        val what = source.label + if (detail.isNotEmpty()) " $detail" else ""
        if (turnActive) return Decision(false, "$what: a voice turn is already running, nothing started")
        if (source != Source.MIC_STATE && switchState == false) return Decision(false, "$what: the wake word reads off on the glasses, nothing started")
        if (lastStart != NEVER && now - lastStart < dedupeMs) return Decision(false, "$what: the same wake as ${now - lastStart} ms ago, nothing started")
        lastStart = now
        return Decision(true, "$what → starting a voice turn")
    }

    /** A turn was started for this wake by another path (the voice button's action on `5760 = 1`). */
    @Synchronized fun noteStarted(now: Long) { lastStart = now }

    // ---- W1 wake test ----

    @Synchronized fun startTest(now: Long, ms: Long = WakeWord.TEST_MS) { testFrom = now; testUntil = now + ms; seen.clear() }

    @Synchronized fun stopTest() { testUntil = NEVER }

    @Synchronized fun testing(now: Long): Boolean = testUntil != NEVER && now in testFrom..testUntil

    /** Records [line] with its time since the test started, only while the test runs. */
    @Synchronized fun record(line: String, now: Long) {
        if (testUntil == NEVER || now !in testFrom..testUntil) return
        if (seen.size < MAX_SEEN) seen += String.format(Locale.US, "+%.1f s %s", (now - testFrom) / 1000.0, line)
    }

    @Synchronized fun seen(): List<String> = seen.toList()

    companion object {
        private const val NEVER = Long.MIN_VALUE
        const val MAX_SEEN = 40
        /** A 0x1F frame after at least this much quiet is a new stream starting, not one going on. */
        const val AUDIO_GAP_MS = 3_000L
    }
}
