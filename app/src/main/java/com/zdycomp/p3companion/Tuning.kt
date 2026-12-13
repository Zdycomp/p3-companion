package com.zdycomp.p3companion

import java.util.Locale

/*
 * 4.5.0: Settings › Advanced › Fine-tuning (docs: p3-research-2026-12-13/TUNING-SPEC.md). Every wait, limit and
 * choice that can turn a PASS on the glasses into a FAIL (or a slow turn into a quick one) is a [Knob] here, with its
 * default equal to the constant the code used before 4.5.0, so nothing changes until a row is moved. Pure Kotlin,
 * JVM-tested: the values ([TuningValues]), the four presets, the "Tuning: …" line every log and Device check report
 * starts with, and the P3T1 share code. [Tuning.now] is the snapshot the hot paths read (a field, not prefs).
 */

enum class TuneGroup(val title: String) {
    VOICE("Voice & mic"), AI("AI & network"), SPEECH("Speech out"), LIVE("Live view & photos"),
    BUTTONS("Buttons & taps"), CONNECTION("Connection"), LOGGING("Logging and Device check"),
}

/** How a knob's Int value reads on screen and in the log. */
enum class TuneUnit { SECONDS, MS, MINUTES, COUNT, PERCENT, FPS, CHOICE, SWITCH }

/**
 * One fine-tuning row. [default] is the 4.4.1 value; [min]..[max] in [step]s for sliders; [options] (value to label)
 * for choices. [key] is where it's saved (tune.<id>, or an older setting's own key). [connect]: applies at the next
 * connect. [short] names it in the tuning line.
 */
enum class Knob(
    val group: TuneGroup, val default: Int, val min: Int, val max: Int, val step: Int, val unit: TuneUnit,
    val label: String, val help: String, val short: String,
    val options: List<Pair<Int, String>> = emptyList(), val connect: Boolean = false, val keyOverride: String? = null,
) {
    // ---- Voice & mic ----
    V1(TuneGroup.VOICE, 6_000, 3_000, 10_000, 500, TuneUnit.SECONDS, "Wait for the glasses' mic",
        "How long the glasses' mic may take to send sound before the phone's mic listens instead. Your glasses took 3.5-4.5 s in the logs.", "glasses' mic wait"),
    V2(TuneGroup.VOICE, 900, 500, 2_000, 100, TuneUnit.SECONDS, "Pause that ends a question (glasses' mic)",
        "Shorter answers sooner; longer lets you think mid-sentence.", "pause ends a question"),
    V3(TuneGroup.VOICE, 800, 500, 2_000, 100, TuneUnit.SECONDS, "Pause that ends a turn in voice chat", "", "pause ends a chat turn"),
    V4(TuneGroup.VOICE, 8_000, 4_000, 15_000, 1_000, TuneUnit.SECONDS, "Give up when nothing is said (question)", "", "nothing said, question"),
    V5(TuneGroup.VOICE, 12_000, 5_000, 30_000, 1_000, TuneUnit.SECONDS, "Give up when nothing is said (voice chat turn)", "", "nothing said, chat"),
    V6(TuneGroup.VOICE, 20_000, 10_000, 60_000, 5_000, TuneUnit.SECONDS, "Longest question", "The glasses' packets kept follow it (50 a second).", "longest question"),
    V7(TuneGroup.VOICE, 700, 300, 2_000, 100, TuneUnit.SECONDS, "Pause that ends a question (phone's mic)",
        "Android says a recognizer may ignore this; the Device check shows whether yours does.", "phone pause"),
    V8(TuneGroup.VOICE, 4_000, 2_000, 8_000, 1_000, TuneUnit.SECONDS, "Wait for the phone's recognizer to start", "", "recognizer start wait"),
    V9(TuneGroup.VOICE, 300, 100, 1_500, 100, TuneUnit.SECONDS, "Rest between two listens",
        "Raise it if the log shows ERROR_TOO_MANY_REQUESTS.", "rest between listens"),
    V10(TuneGroup.VOICE, 350, 0, 1_000, 50, TuneUnit.SECONDS, "Act on a command as soon as it's heard",
        "\"Take a photo\" runs once the words stay the same this long. 0 waits for the end of speech.", "command when heard"),
    V11(TuneGroup.VOICE, 60_000, 30_000, 300_000, 0, TuneUnit.MINUTES, "End voice chat after this long without a question", "", "voice chat idle",
        options = listOf(30_000 to "30 s", 60_000 to "1 min", 120_000 to "2 min", 300_000 to "5 min")),
    V12(TuneGroup.VOICE, 3, 1, 10, 1, TuneUnit.COUNT, "End voice chat after this many misses in a row (phone's mic)", "", "chat misses"),
    V13(TuneGroup.VOICE, 4_000, 2_000, 10_000, 1_000, TuneUnit.SECONDS, "Move voice chat to the phone when the glasses' mic goes silent for", "", "chat stall"),
    V14(TuneGroup.VOICE, 600_000, 0, 3_600_000, 0, TuneUnit.MINUTES, "Rest the glasses' mic after two failures", "Off tries it every time.", "mic rest",
        options = listOf(0 to "Off", 120_000 to "2 min", 600_000 to "10 min", 1_800_000 to "30 min", 3_600_000 to "60 min")),
    V15(TuneGroup.VOICE, 20, 0, 50, 0, TuneUnit.PERCENT, "Spare the glasses' battery below", "Below this the phone's mic listens.", "spare battery below",
        options = listOf(0 to "Off", 10 to "10%", 20 to "20%", 30 to "30%", 50 to "50%")),
    V17(TuneGroup.VOICE, 0, 0, 60_000, 0, TuneUnit.SECONDS, "Keep the glasses' mic ready between questions",
        "Saves the 3.5-4.5 s start on the next question; uses glasses battery while open.", "mic kept ready",
        options = listOf(0 to "Off", 10_000 to "10 s", 30_000 to "30 s", 60_000 to "60 s")),
    V18(TuneGroup.VOICE, 2, 1, 3, 0, TuneUnit.CHOICE, "How easily talking interrupts an answer",
        "Sensitive may stop on loud noise; Strict needs a clear voice.", "interrupt",
        options = listOf(1 to "Sensitive", 2 to "Normal", 3 to "Strict")),
    V19(TuneGroup.VOICE, 500, 200, 1_500, 100, TuneUnit.SECONDS, "Ignore the mic this long after an answer ends",
        "Keeps the end of the answer out of your next question.", "echo tail"),
    V20(TuneGroup.VOICE, 0, 0, 1, 0, TuneUnit.SWITCH, "Beep when the glasses' mic starts",
        "A short tone the moment the first sound arrives, so you know when to talk.", "mic beep"),
    V21(TuneGroup.VOICE, 0, 0, 1, 0, TuneUnit.CHOICE, "Glasses' mic",
        "Call audio is experimental: it was silent in 4.3.0 because it was measured too early; this waits for the route first.", "glasses' mic path",
        options = listOf(0 to "Data link", 1 to "Glasses call audio (experimental)")),
    V22(TuneGroup.VOICE, 4_000, 1_000, 8_000, 500, TuneUnit.SECONDS, "Call audio: wait for first sound",
        "Call audio sends exact zeros until the glasses' mic is really up.", "call audio first sound"),
    V23(TuneGroup.VOICE, 500, 0, 1_000, 100, TuneUnit.SECONDS, "Call audio: settle after the route is up", "", "call audio settle"),
    V24(TuneGroup.VOICE, 1, 0, 1, 0, TuneUnit.SWITCH, "Start the glasses' mic on the key press",
        "Starts the data-link mic the moment the tap arrives, before anything else.", "mic on key press"),

    // ---- AI & network ----
    A1(TuneGroup.AI, 6_000, 4_000, 15_000, 500, TuneUnit.SECONDS, "Time Gemini gets to write down a question",
        "Past it the phone's mic listens for that turn. Raise on slow mobile data.", "STT budget"),
    A2(TuneGroup.AI, 1_000, 0, 3_000, 250, TuneUnit.SECONDS, "Wait before asking a busy Gemini again", "", "busy retry wait"),
    A3(TuneGroup.AI, 0, 0, 2, 0, TuneUnit.CHOICE, "Audio sent to Gemini", "Automatic learns; WAV first is larger but always understood.", "audio to Gemini",
        options = listOf(0 to "Automatic", 1 to "Ogg Opus first", 2 to "WAV first")),
    A4(TuneGroup.AI, 0, 0, 2, 0, TuneUnit.CHOICE, "Model that writes down your voice",
        "Automatic: Gemini Transcribe when your key has it, else the newest Flash-Lite.", "transcription model",
        options = listOf(0 to "Automatic", 1 to "Flash-Lite", 2 to "Same as answers")),
    A5(TuneGroup.AI, 0, 0, 2, 0, TuneUnit.CHOICE, "Gemini thinking before spoken answers",
        "Lowest is fastest (each model gets the lowest level it takes); Model default is smarter and slower.", "Gemini thinking",
        options = listOf(0 to "Lowest", 1 to "Low", 2 to "Model default")),
    A6(TuneGroup.AI, 0, 0, 2, 0, TuneUnit.CHOICE, "Claude's effort for spoken answers", "", "Claude effort",
        options = listOf(0 to "Low", 1 to "Medium", 2 to "Model default")),
    A12(TuneGroup.AI, 0, 0, 1, 0, TuneUnit.CHOICE, "Claude thinking for spoken answers", "Off may answer sooner; check that functions still run.", "Claude thinking",
        options = listOf(0 to "Adaptive", 1 to "Off")),
    A13(TuneGroup.AI, 1, 0, 1, 0, TuneUnit.SWITCH, "Claude remembers its instructions between turns",
        "Prompt caching: turns within 5 minutes skip re-reading the app's functions.", "Claude caching"),
    A7(TuneGroup.AI, 10_000, 3_000, 60_000, 0, TuneUnit.SECONDS, "Reuse a connection younger than",
        "Lower if answers sometimes never come; higher saves a handshake.", "reuse connection",
        options = listOf(3_000 to "3 s", 5_000 to "5 s", 10_000 to "10 s", 20_000 to "20 s", 30_000 to "30 s", 60_000 to "60 s")),
    A8(TuneGroup.AI, 1, 0, 1, 0, TuneUnit.SWITCH, "Open the connection while you talk", "", "warm-up"),
    A9(TuneGroup.AI, 2_500, 0, 4_000, 0, TuneUnit.SECONDS, "Send a second copy when Gemini hasn't started answering after", "", "second copy after",
        options = listOf(0 to "Off", 1_500 to "1.5 s", 2_500 to "2.5 s", 4_000 to "4 s")),
    A10(TuneGroup.AI, 0, 0, 60_000, 0, TuneUnit.SECONDS, "Give up on an answer after",
        "Says \"no answer in N s\" instead of waiting a minute or more.", "answer time limit",
        options = listOf(0 to "Off", 15_000 to "15 s", 20_000 to "20 s", 30_000 to "30 s", 45_000 to "45 s", 60_000 to "60 s")),
    A11(TuneGroup.AI, 60_000, 20_000, 90_000, 0, TuneUnit.SECONDS, "Give up on a photo question after", "", "photo question limit",
        options = listOf(20_000 to "20 s", 30_000 to "30 s", 60_000 to "60 s", 90_000 to "90 s")),

    // ---- Speech out ----
    S2(TuneGroup.SPEECH, 0, 0, 800, 50, TuneUnit.SECONDS, "Silence before speaking when the link is cold",
        "Raise it if the first word is cut off on the glasses. Only after a few quiet seconds.", "silence before speaking"),
    S3(TuneGroup.SPEECH, 200, 80, 300, 0, TuneUnit.CHOICE, "Start speaking after", "Quick starts the answer sooner; Smooth sounds more natural.", "start speaking after",
        options = listOf(80 to "Quick", 200 to "Normal", 300 to "Smooth")),
    S4(TuneGroup.SPEECH, 60_000, 15_000, 300_000, 0, TuneUnit.MINUTES, "After Gemini's voice fails, use the phone's voice for", "", "phone voice after a failure",
        options = listOf(15_000 to "15 s", 60_000 to "1 min", 300_000 to "5 min")),

    // ---- Live view & photos ----
    L1(TuneGroup.LIVE, 4_000, 2_000, 10_000, 500, TuneUnit.SECONDS, "Reopen live view when no picture comes within", "", "reopen live view after"),
    L2(TuneGroup.LIVE, 9_000, 5_000, 20_000, 1_000, TuneUnit.SECONDS, "Say \"no picture\" after", "Keep it at least twice the reopen wait plus 1 s.", "no picture after"),
    L3(TuneGroup.LIVE, 1_500, 500, 3_000, 250, TuneUnit.SECONDS, "Wait between closing and opening live view", "", "live close/open wait"),
    L5(TuneGroup.LIVE, 25, 0, 30, 0, TuneUnit.FPS, "Turn live sharpening off below", "", "sharpen off below",
        options = listOf(0 to "Never", 15 to "15 fps", 20 to "20 fps", 25 to "25 fps")),
    L6(TuneGroup.LIVE, 12_000, 6_000, 20_000, 1_000, TuneUnit.SECONDS, "Wait for the glasses to take the photo", "", "photo wait"),
    L7(TuneGroup.LIVE, 1, 0, 2, 0, TuneUnit.CHOICE, "Photo transfer patience", "Patient helps when photos fail half-way.", "photo patience",
        options = listOf(0 to "Quick", 1 to "Normal", 2 to "Patient")),
    L9(TuneGroup.LIVE, 4, 3, 6, 1, TuneUnit.COUNT, "Photos in a burst", "About 6 s each.", "burst photos", keyOverride = "burst_count"),
    L10(TuneGroup.LIVE, 30, 15, 60, 0, TuneUnit.SECONDS, "\"Save that\" keeps the last", "", "save that keeps",
        options = listOf(15 to "15 s", 30 to "30 s", 45 to "45 s", 60 to "60 s")),
    L11(TuneGroup.LIVE, 120_000, 60_000, 600_000, 0, TuneUnit.MINUTES, "Look with me ends after", "", "look with me ends",
        options = listOf(60_000 to "1 min", 120_000 to "2 min", 300_000 to "5 min", 600_000 to "10 min")),
    L12(TuneGroup.LIVE, 0, 0, 1, 0, TuneUnit.CHOICE, "What am I looking at uses",
        "The live picture answers at once; a new photo is sharper (640×480) but takes about 6 s.", "looking at uses",
        options = listOf(0 to "Live picture when live view is open", 1 to "Always a new photo")),

    // ---- Buttons & taps ----
    B1(TuneGroup.BUTTONS, 350, 150, 800, 50, TuneUnit.MS, "Wait to tell a tap from the rear button", "Raise if a rear press also starts a question.", "rear wait"),
    B2(TuneGroup.BUTTONS, 1_000, 500, 2_000, 250, TuneUnit.MS, "Rear button window", "", "rear window"),
    B2M(TuneGroup.BUTTONS, 300, 100, 600, 50, TuneUnit.MS, "Two signals within this are one tap", "", "one tap within"),
    B3(TuneGroup.BUTTONS, 1, 0, 1, 0, TuneUnit.SWITCH, "Start listening on the tap at once", "Off waits for the rear-button check first (slower, never starts by mistake).", "listen on tap at once"),
    B4(TuneGroup.BUTTONS, 5_000, 3_000, 8_000, 500, TuneUnit.SECONDS, "Ignore the voice button this long after the app starts the mic", "", "voice button ignore", connect = true),
    B4D(TuneGroup.BUTTONS, 1_000, 500, 2_000, 250, TuneUnit.MS, "One press, one action within", "", "one press within", connect = true),
    B5(TuneGroup.BUTTONS, 400, 200, 1_000, 100, TuneUnit.MS, "Silent clip that claims the glasses' taps", "Longer if taps go to another app after music.", "claim clip"),
    B6(TuneGroup.BUTTONS, 3_000, 0, 5_000, 500, TuneUnit.SECONDS, "Wait after connecting before the glasses' mic", "", "settle after connect"),
    // 4.5.0 (research #6): without a media-button receiver Android drops a tap that arrives while the app's media session is inactive.
    B7(TuneGroup.BUTTONS, 1, 0, 1, 0, TuneUnit.SWITCH, "Catch taps while the app is in the background",
        "Android hands a tap to the app even when its media session is asleep. Turn off if taps go to the app when you don't want them.", "background tap receiver"),

    // ---- Connection ----
    C1(TuneGroup.CONNECTION, 180_000, 60_000, 900_000, 0, TuneUnit.MINUTES, "Keep trying to reconnect for", "Then it waits for the glasses to come back.", "reconnect for",
        options = listOf(60_000 to "1 min", 180_000 to "3 min", 300_000 to "5 min", 600_000 to "10 min", 900_000 to "15 min")),
    C2(TuneGroup.CONNECTION, 1, 0, 2, 0, TuneUnit.CHOICE, "Reconnect pace", "", "reconnect pace",
        options = listOf(0 to "Quick", 1 to "Normal", 2 to "Gentle")),
    C3(TuneGroup.CONNECTION, 4_000, 0, 8_000, 500, TuneUnit.SECONDS, "After a drop, wait for hands-free up to", "", "hands-free wait"),
    C3E(TuneGroup.CONNECTION, 1_500, 0, 3_000, 250, TuneUnit.SECONDS, "then wait", "", "then wait"),
    C4(TuneGroup.CONNECTION, 0, 0, 15_000, 1_000, TuneUnit.SECONDS, "Time limit per connect try", "0 keeps each method's own limit (8-12 s).", "connect try limit", connect = true),
    C4S(TuneGroup.CONNECTION, 0, 0, 1, 0, TuneUnit.SWITCH, "Skip the connect method that never works here (sdp-insecure)", "", "skip sdp-insecure", connect = true),
    C5(TuneGroup.CONNECTION, 600_000, 120_000, 1_800_000, 0, TuneUnit.MINUTES, "Ask the glasses' battery every", "They also push it every ~6 min.", "battery every",
        options = listOf(120_000 to "2 min", 300_000 to "5 min", 600_000 to "10 min", 1_200_000 to "20 min", 1_800_000 to "30 min")),
    C6(TuneGroup.CONNECTION, 600_000, 0, 600_000, 0, TuneUnit.MINUTES, "Don't lock while picking a photo for", "", "lock grace",
        options = listOf(0 to "0", 60_000 to "1 min", 300_000 to "5 min", 600_000 to "10 min")),
    C7(TuneGroup.CONNECTION, 2_000, 0, 5_000, 0, TuneUnit.SECONDS, "Keep the link awake while the glasses' mic streams",
        "A harmless read this often stops Bluetooth sniff mode from bunching the mic's sound.", "link keep-awake",
        options = listOf(0 to "Off", 1_000 to "1 s", 2_000 to "2 s", 3_000 to "3 s", 5_000 to "5 s")),

    // ---- Logging and the Device check ----
    G1(TuneGroup.LOGGING, 400, 400, 5_000, 0, TuneUnit.COUNT, "Lines kept in the connection log", "A 15-minute check needs about 1,500.", "log lines",
        options = listOf(400 to "400", 1_000 to "1,000", 2_000 to "2,000", 5_000 to "5,000")),
    G2(TuneGroup.LOGGING, 80, 0, 300, 0, TuneUnit.COUNT, "Log lines in the Device check report", "", "report lines",
        options = listOf(80 to "80", 300 to "300", 0 to "All kept")),
    G3(TuneGroup.LOGGING, 1, 1, 2, 0, TuneUnit.CHOICE, "How much the log says",
        "Detailed adds every key, every keep-awake read and the mic's packet gaps.", "log level",
        options = listOf(1 to "Normal", 2 to "Detailed")),
    G4(TuneGroup.LOGGING, 120_000, 60_000, 300_000, 0, TuneUnit.SECONDS, "How long a measured step waits", "Voice chat gets 30 s more, the reconnect 60 s more.", "step wait",
        options = listOf(60_000 to "60 s", 120_000 to "120 s", 180_000 to "180 s", 300_000 to "300 s")),
    G5(TuneGroup.LOGGING, 20, 10, 30, 1, TuneUnit.FPS, "Live view passes at", "", "live view passes at"),
    G5W(TuneGroup.LOGGING, 10_000, 5_000, 30_000, 5_000, TuneUnit.SECONDS, "Live view measured for", "", "live view measured for"),
    G6(TuneGroup.LOGGING, 10_000, 5_000, 60_000, 0, TuneUnit.SECONDS, "Reconnect passes within", "", "reconnect passes within",
        options = listOf(10_000 to "10 s", 20_000 to "20 s", 30_000 to "30 s", 60_000 to "60 s")),
    ;

    val id: String get() = name
    val key: String get() = keyOverride ?: "tune.$name"
    val isChoice: Boolean get() = options.isNotEmpty()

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
        fun inGroup(g: TuneGroup): List<Knob> = values().filter { it.group == g }
    }
}

/** Every knob's value (missing = default), clamped. Immutable. */
class TuningValues(values: Map<Knob, Int> = emptyMap()) {
    private val v: Map<Knob, Int> = values.mapValues { (k, x) -> k.clamp(x) }.filter { (k, x) -> x != k.default }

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
    override fun toString(): String = Tuning.line(this, null)

    companion object { val DEFAULT = TuningValues() }
}

object Tuning {
    enum class Preset(val label: String) { DEFAULT("Default"), FAST("Fast"), RELIABLE("Reliable"), BATTERY("Battery saver") }

    /** The values the app runs with; refreshed whenever a tuning row (or a restore, preset, reset) changes. */
    @Volatile var now: TuningValues = TuningValues.DEFAULT
    @Volatile var preset: Preset? = Preset.DEFAULT
    @Volatile var loaded = false

    fun ms(k: Knob): Long = now.ms(k)
    fun on(k: Knob): Boolean = now.on(k)

    /** TUNING-SPEC §5: what each preset sets; rows not named keep their default. */
    val PRESETS: Map<Preset, Map<Knob, Int>> = mapOf(
        Preset.DEFAULT to emptyMap(),
        Preset.FAST to mapOf(
            Knob.V1 to 5_000, Knob.V2 to 700, Knob.V3 to 600, Knob.V7 to 500, Knob.V10 to 250, Knob.V17 to 30_000,
            Knob.A1 to 5_000, Knob.A2 to 500, Knob.A7 to 20_000, Knob.A9 to 1_500, Knob.A10 to 20_000, Knob.A11 to 30_000,
            Knob.S3 to 80, Knob.L1 to 3_000, Knob.L3 to 1_000, Knob.L7 to 0, Knob.L12 to 0, Knob.B1 to 250,
            Knob.C2 to 0, Knob.C3 to 3_000, Knob.C3E to 1_000,
        ),
        Preset.RELIABLE to mapOf(
            Knob.V1 to 8_000, Knob.V2 to 1_200, Knob.V3 to 1_000, Knob.V7 to 1_000, Knob.V9 to 600, Knob.V10 to 500,
            Knob.V11 to 120_000, Knob.V14 to 0, Knob.V17 to 10_000, Knob.A1 to 10_000, Knob.A2 to 1_500, Knob.A3 to 2,
            Knob.A7 to 5_000, Knob.A10 to 45_000, Knob.A11 to 90_000, Knob.S2 to 300, Knob.L1 to 6_000, Knob.L3 to 2_000,
            Knob.L5 to 20, Knob.L7 to 2, Knob.L12 to 1, Knob.B1 to 450, Knob.B2M to 400, Knob.B3 to 0, Knob.C1 to 600_000,
            Knob.C3 to 6_000, Knob.C3E to 2_000, Knob.C5 to 300_000, Knob.G1 to 2_000, Knob.G2 to 300, Knob.G3 to 2,
        ),
        Preset.BATTERY to mapOf(
            Knob.V11 to 30_000, Knob.V14 to 1_800_000, Knob.V15 to 30, Knob.A5 to 0, Knob.A8 to 0, Knob.A9 to 0,
            Knob.A10 to 30_000, Knob.L10 to 15, Knob.C1 to 60_000, Knob.C2 to 2, Knob.C5 to 1_200_000, Knob.C7 to 0,
        ),
    )

    fun values(p: Preset): TuningValues = TuningValues(PRESETS[p].orEmpty())

    /** The preset these values are exactly, or null (Custom). */
    fun presetOf(v: TuningValues): Preset? = Preset.values().firstOrNull { values(it) == v }

    /** "Tuning: all defaults" or "Tuning: Reliable preset; changed from defaults: STT budget 10.0 s (6.0 s), …". */
    fun line(v: TuningValues, base: Preset?): String {
        val ch = v.changed
        if (ch.isEmpty()) return "Tuning: all defaults"
        val p = presetOf(v)
        val head = when {
            p != null -> "${p.label} preset"
            base != null && base != Preset.DEFAULT -> "Custom (from ${base.label})"
            else -> "Custom"
        }
        return "Tuning: $head; ${ch.size} changed from defaults: " + ch.joinToString(", ") { "${it.short} ${it.format(v[it])} (${it.format(it.default)})" }
    }

    // ---------------- the share code ----------------

    const val CODE_PREFIX = "P3T1"

    /** P3T1;preset=RELIABLE;V1=8000;A1=10000: only changed rows. */
    fun encode(v: TuningValues, base: Preset?): String = buildString {
        append(CODE_PREFIX)
        val p = presetOf(v) ?: base
        if (p != null && p != Preset.DEFAULT) append(";preset=").append(p.name)
        v.changed.forEach { append(';').append(it.name).append('=').append(v[it]) }
    }

    /** What a pasted code holds: the values (clamped), the preset it names, and what was ignored. */
    class Decoded(val values: TuningValues, val preset: Preset?, val ignored: List<String>, val clamped: List<Knob>)

    class BadCode(message: String) : Exception(message)

    /** Reads a share code (spaces, new lines and a trailing period are fine). Throws [BadCode] when it isn't one. */
    fun decode(text: String): Decoded {
        val t = text.trim().trimEnd('.').replace("\n", ";").replace(" ", "")
        val parts = t.split(';').filter { it.isNotEmpty() }
        if (parts.isEmpty() || !parts[0].equals(CODE_PREFIX, ignoreCase = true)) throw BadCode("That isn't a tuning code (it starts with $CODE_PREFIX).")
        var preset: Preset? = null
        val out = HashMap<Knob, Int>()
        val ignored = ArrayList<String>()
        val clamped = ArrayList<Knob>()
        for (p in parts.drop(1)) {
            val k = p.substringBefore('=', "")
            val raw = p.substringAfter('=', "")
            if (k.equals("preset", ignoreCase = true)) {
                preset = Preset.values().firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: run { ignored += p; null }
                continue
            }
            val knob = Knob.byId(k)
            val n = raw.toLongOrNull()?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
            if (knob == null || n == null) { ignored += p; continue }
            val c = knob.clamp(n)
            if (c != n) clamped += knob
            out[knob] = c
        }
        val base = preset?.let { PRESETS[it] }.orEmpty()
        return Decoded(TuningValues(base + out), preset, ignored, clamped)
    }

    /** "3 rows: STT budget 6.0 s → 10.0 s, …" for the paste dialog. */
    fun diff(from: TuningValues, to: TuningValues): List<String> = Knob.values().filter { from[it] != to[it] }
        .map { "${it.short}: ${it.format(from[it])} → ${it.format(to[it])}" }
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
