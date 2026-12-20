package com.zdycomp.p3companion

import java.util.Locale

/*
 * Settings › Advanced › Fine-tuning. 4.5.0 opened 74 waits and limits with four presets and a share code. 4.6.0 (Rick:
 * "make the settings count"): 9 rows that change something you notice on the glasses; every other value is fixed at
 * the default the 4.4.x/4.5.0 fixes were measured with (the [Knob] entries after the rows, kept as one table so the
 * code and its log read them the same way). No presets, no share code. Pure Kotlin, JVM-tested. [Tuning.now] is the
 * snapshot the hot paths read (a field, not prefs).
 */

enum class TuneGroup(val title: String) {
    VOICE("Voice & mic"), LIVE("Live view & photos"), OTHER("Answers, taps and log"),
    /** 4.6.0: a value that is no longer a row; always its default. */
    FIXED("Fixed"),
}

/** How a knob's Int value reads on screen and in the log. */
enum class TuneUnit { SECONDS, MS, MINUTES, COUNT, PERCENT, FPS, CHOICE, SWITCH }

/**
 * One fine-tuning value. A row ([user]): [default] and [min]..[max] in [step]s for sliders, [options] (value to label)
 * for choices, saved as tune.<id>. A fixed value (4.6.0): its default only, in the second constructor.
 * [short] names it in the tuning line.
 */
enum class Knob(
    val group: TuneGroup, val default: Int, val min: Int, val max: Int, val step: Int, val unit: TuneUnit,
    val label: String, val help: String, val short: String,
    val options: List<Pair<Int, String>> = emptyList(), val connect: Boolean = false,
) {
    // ---- Voice & mic ----
    V2(TuneGroup.VOICE, 900, 500, 2_000, 100, TuneUnit.SECONDS, "Pause that ends a question (glasses' mic)",
        "Shorter answers sooner; longer lets you think mid-sentence.", "pause ends a question"),
    V17(TuneGroup.VOICE, 0, 0, 60_000, 0, TuneUnit.SECONDS, "Keep the glasses' mic ready between questions",
        "Saves the 3.5-4.5 s start on the next question; uses glasses battery while open.", "mic kept ready",
        options = listOf(0 to "Off", 10_000 to "10 s", 30_000 to "30 s", 60_000 to "60 s")),
    V20(TuneGroup.VOICE, 0, 0, 1, 0, TuneUnit.SWITCH, "Beep when the glasses' mic starts",
        "A short tone the moment the first sound arrives, so you know when to talk.", "mic beep"),

    // ---- Live view & photos ----
    L12(TuneGroup.LIVE, 1, 0, 1, 0, TuneUnit.CHOICE, "What am I looking at uses",
        "A new photo (640×480) reads signs and labels far better; the live picture answers at once.", "looking at uses",
        options = listOf(0 to "Live picture when live view is open", 1 to "Always a new photo")),
    // 4.6.0: the sharpened live picture (edges sharpened at 320×240, bicubic to the screen); Off shows 4.5.0's plain picture.
    L13(TuneGroup.LIVE, 1, 0, 1, 0, TuneUnit.SWITCH, "Sharpen live view",
        "Edges sharpened, flat areas left smooth, drawn with a sharper stretch. It turns itself off if the phone can't keep up.", "sharpen live view"),
    // 4.6.0: how many of the last live pictures a Sharp shot combines (more: a little sharper, a little slower).
    L14(TuneGroup.LIVE, 12, 8, 16, 0, TuneUnit.COUNT, "Sharp shot uses the last",
        "More pictures are a little sharper and take a little longer (about 1-2 s on the phone). Hold your head still.", "sharp shot pictures",
        options = listOf(8 to "8 pictures", 12 to "12 pictures", 16 to "16 pictures")),

    // ---- Answers, taps and log ----
    A10(TuneGroup.OTHER, 0, 0, 60_000, 0, TuneUnit.SECONDS, "Give up on an answer after",
        "Says \"no answer in N s\" instead of waiting a minute or more.", "answer time limit",
        options = listOf(0 to "Off", 15_000 to "15 s", 20_000 to "20 s", 30_000 to "30 s", 45_000 to "45 s", 60_000 to "60 s")),
    B7(TuneGroup.OTHER, 1, 0, 1, 0, TuneUnit.SWITCH, "Catch taps while the app is in the background",
        "Android hands a tap to the app even when its media session is asleep. Turn off if taps go to the app when you don't want them.", "background tap receiver"),
    G3(TuneGroup.OTHER, 1, 1, 2, 0, TuneUnit.CHOICE, "Log detail",
        "Detailed adds every key, every keep-awake read and the mic's packet gaps, keeps 2,000 lines and puts 300 in the Device check report.", "log detail",
        options = listOf(1 to "Normal", 2 to "Detailed")),

    // ---- 4.6.0: fixed values (no longer rows; each is the 4.4.1/4.5.0 default the fixes were measured with) ----
    V1(6_000, TuneUnit.SECONDS, "glasses' mic wait"),
    V3(800, TuneUnit.SECONDS, "pause ends a chat turn"),
    V4(8_000, TuneUnit.SECONDS, "nothing said, question"),
    V5(12_000, TuneUnit.SECONDS, "nothing said, chat"),
    V6(20_000, TuneUnit.SECONDS, "longest question"),
    V7(700, TuneUnit.SECONDS, "phone pause"),
    V8(4_000, TuneUnit.SECONDS, "recognizer start wait"),
    V9(300, TuneUnit.SECONDS, "rest between listens"),
    V10(350, TuneUnit.SECONDS, "command when heard"),
    V11(60_000, TuneUnit.MINUTES, "voice chat idle"),
    V12(3, TuneUnit.COUNT, "chat misses"),
    V13(4_000, TuneUnit.SECONDS, "chat stall"),
    V14(600_000, TuneUnit.MINUTES, "mic rest"),
    V15(20, TuneUnit.PERCENT, "spare battery below"),
    V18(2, TuneUnit.CHOICE, "interrupt"),
    V19(500, TuneUnit.SECONDS, "echo tail"),
    V21(0, TuneUnit.CHOICE, "glasses' mic path"),
    V22(4_000, TuneUnit.SECONDS, "call audio first sound"),
    V23(500, TuneUnit.SECONDS, "call audio settle"),
    V24(1, TuneUnit.SWITCH, "mic on key press"),
    A1(6_000, TuneUnit.SECONDS, "STT budget"),
    A2(1_000, TuneUnit.SECONDS, "busy retry wait"),
    A3(0, TuneUnit.CHOICE, "audio to Gemini"),
    A4(0, TuneUnit.CHOICE, "transcription model"),
    A5(0, TuneUnit.CHOICE, "Gemini thinking"),
    A6(0, TuneUnit.CHOICE, "Claude effort"),
    A12(0, TuneUnit.CHOICE, "Claude thinking"),
    A13(1, TuneUnit.SWITCH, "Claude caching"),
    A7(10_000, TuneUnit.SECONDS, "reuse connection"),
    A8(1, TuneUnit.SWITCH, "warm-up"),
    A9(2_500, TuneUnit.SECONDS, "second copy after"),
    A11(60_000, TuneUnit.SECONDS, "photo question limit"),
    S2(0, TuneUnit.SECONDS, "silence before speaking"),
    S3(200, TuneUnit.CHOICE, "start speaking after"),
    S4(60_000, TuneUnit.MINUTES, "phone voice after a failure"),
    L1(4_000, TuneUnit.SECONDS, "reopen live view after"),
    L2(9_000, TuneUnit.SECONDS, "no picture after"),
    L3(1_500, TuneUnit.SECONDS, "live close/open wait"),
    L6(12_000, TuneUnit.SECONDS, "photo wait"),
    L7(1, TuneUnit.CHOICE, "photo patience"),
    L10(30, TuneUnit.SECONDS, "save that keeps"),
    L11(120_000, TuneUnit.MINUTES, "look with me ends"),
    B1(350, TuneUnit.MS, "rear wait"),
    B2(1_000, TuneUnit.MS, "rear window"),
    B2M(300, TuneUnit.MS, "one tap within"),
    B3(1, TuneUnit.SWITCH, "listen on tap at once"),
    B4(5_000, TuneUnit.SECONDS, "voice button ignore"),
    B4D(1_000, TuneUnit.MS, "one press within"),
    B5(400, TuneUnit.MS, "claim clip"),
    B6(3_000, TuneUnit.SECONDS, "settle after connect"),
    C1(180_000, TuneUnit.MINUTES, "reconnect for"),
    C2(1, TuneUnit.CHOICE, "reconnect pace"),
    C3(4_000, TuneUnit.SECONDS, "hands-free wait"),
    C3E(1_500, TuneUnit.SECONDS, "then wait"),
    C4(0, TuneUnit.SECONDS, "connect try limit"),
    C4S(0, TuneUnit.SWITCH, "skip sdp-insecure"),
    C5(600_000, TuneUnit.MINUTES, "battery every"),
    C6(600_000, TuneUnit.MINUTES, "lock grace"),
    C7(2_000, TuneUnit.SECONDS, "link keep-awake"),
    G4(120_000, TuneUnit.SECONDS, "step wait"),
    G5(20, TuneUnit.FPS, "live view passes at"),
    G5W(10_000, TuneUnit.SECONDS, "live view measured for"),
    G6(10_000, TuneUnit.SECONDS, "reconnect passes within"),
    ;

    /** 4.6.0: a value fixed at [default]. */
    constructor(default: Int, unit: TuneUnit, short: String) : this(TuneGroup.FIXED, default, default, default, 1, unit, short, "", short)

    val id: String get() = name
    val key: String get() = "tune.$name"
    val isChoice: Boolean get() = options.isNotEmpty()
    /** A row on the Fine-tuning screen (else fixed at its default). */
    val user: Boolean get() = group != TuneGroup.FIXED

    /** [v] pulled into range: a choice snaps to its nearest option, a slider to its range and step. */
    fun clamp(v: Int): Int {
        if (options.isNotEmpty()) return options.minByOrNull { Math.abs(it.first.toLong() - v.toLong()) }!!.first
        val c = v.coerceIn(min, max)
        if (step <= 1) return c
        val n = Math.round((c - min).toDouble() / step).toInt()
        return (min + n * step).coerceIn(min, max)
    }

    /** "6.0 s", "350 ms", "10 min", "Off"… */
    fun format(v: Int): String {
        options.firstOrNull { it.first == v }?.let { return it.second }
        return when (unit) {
            TuneUnit.SECONDS -> if (v >= 10_000 && v % 1000 == 0) "${v / 1000} s"
                else if (v % 100 == 0) String.format(Locale.US, "%.1f s", v / 1000.0) else String.format(Locale.US, "%.2f s", v / 1000.0)
            TuneUnit.MS -> "$v ms"
            TuneUnit.MINUTES -> if (v % 60_000 == 0) "${v / 60_000} min" else "${v / 1000} s"
            TuneUnit.COUNT -> "$v"
            TuneUnit.PERCENT -> if (v == 0) "Off" else "$v%"
            TuneUnit.FPS -> if (v == 0) "Never" else "$v fps"
            TuneUnit.SWITCH -> if (v != 0) "On" else "Off"
            TuneUnit.CHOICE -> "$v"
        }
    }

    companion object {
        fun byId(id: String): Knob? = values().firstOrNull { it.name.equals(id.trim(), ignoreCase = true) }
        fun inGroup(g: TuneGroup): List<Knob> = values().filter { it.group == g && g != TuneGroup.FIXED }
        /** The rows the screen shows. */
        val rows: List<Knob> get() = values().filter { it.user }
    }
}

/** Every knob's value (missing = default), clamped; a fixed value is always its default. Immutable. */
class TuningValues(values: Map<Knob, Int> = emptyMap()) {
    private val v: Map<Knob, Int> = values.filterKeys { it.user }.mapValues { (k, x) -> k.clamp(x) }.filter { (k, x) -> x != k.default }

    operator fun get(k: Knob): Int = v[k] ?: k.default
    fun ms(k: Knob): Long = get(k).toLong()
    fun on(k: Knob): Boolean = get(k) != 0

    /** Only the rows that differ from their default, in group order. */
    val changed: List<Knob> get() = Knob.values().filter { it in v }

    fun with(k: Knob, x: Int): TuningValues = TuningValues(v + (k to x))
    fun without(keys: Collection<Knob>): TuningValues = TuningValues(v - keys.toSet())
    fun asMap(): Map<Knob, Int> = v

    override fun equals(other: Any?): Boolean = other is TuningValues && other.v == v
    override fun hashCode(): Int = v.hashCode()
    override fun toString(): String = Tuning.line(this)

    companion object { val DEFAULT = TuningValues() }
}

object Tuning {
    /** The values the app runs with; refreshed whenever a row (or a restore, a reset) changes. */
    @Volatile var now: TuningValues = TuningValues.DEFAULT
    @Volatile var loaded = false

    fun ms(k: Knob): Long = now.ms(k)
    fun on(k: Knob): Boolean = now.on(k)

    /** 4.6.0: the log's size and the Device check report's share of it follow "Log detail" (4.5.0's rows G1 and G2). */
    fun logLines(v: TuningValues = now): Int = if (v[Knob.G3] >= 2) 2_000 else 400
    fun reportLines(v: TuningValues = now): Int = if (v[Knob.G3] >= 2) 300 else 80

    /** "Tuning: all defaults" or "Tuning: 2 changed from defaults: sharpen live view Off (On), …". */
    fun line(v: TuningValues): String {
        val ch = v.changed
        if (ch.isEmpty()) return "Tuning: all defaults"
        return "Tuning: ${ch.size} changed from defaults: " + ch.joinToString(", ") { "${it.short} ${it.format(v[it])} (${it.format(it.default)})" }
    }
}

/** 4.5.0: the link keep-awake while the glasses' mic streams (XkGlasses), as pure rules. */
object KeepAwake {
    /** Whether the next tick runs: the stream is still on, it's still the stream that scheduled it, and the link is up. */
    fun due(streaming: Boolean, current: Boolean, linked: Boolean): Boolean = streaming && current && linked

    /** A tick is skipped (and the next one scheduled) while another command waits for its answer. */
    fun skip(pendingRequests: Int): Boolean = pendingRequests > 0

    /** The ticks of an [streamMs] stream at [everyMs] (0: off). */
    fun ticks(streamMs: Long, everyMs: Long): List<Long> = if (everyMs <= 0) emptyList() else (1..(streamMs / everyMs)).map { it * everyMs }
}

/** 4.5.0: the silence before an answer (Fine-tuning S2), as a pure rule. */
object SpeechPlan {
    /** After this long with no app audio the Bluetooth media link may be asleep ("cold"). */
    const val COLD_AFTER_MS = 3_000L

    /** [preRollMs] of silence when nothing played for [COLD_AFTER_MS] (or ever), else none. */
    fun leadIn(now: Long, lastAudioAt: Long, preRollMs: Long): Long =
        if (preRollMs > 0 && (lastAudioAt <= 0L || now - lastAudioAt >= COLD_AFTER_MS)) preRollMs else 0L
}
