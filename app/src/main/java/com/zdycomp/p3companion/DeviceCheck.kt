package com.zdycomp.p3companion

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale

/**
 * 4.3.0 (plan §0.2): Advanced › Device check, the one pass on the glasses that proves the rest. About 15 minutes,
 * steps P1-P17: each is spoken, waits for the result (some are measured, the rest Rick marks), is marked PASS, FAIL or
 * SKIPPED, logs the voice timings (§2.8), and the pass ends with one report to share. A FAIL goes to the top of the
 * fix list for the next release; a step skipped twice for lack of a setup (no billing, no Claude key) leaves the pass.
 *
 * [DeviceCheck] is the pure part (JVM-tested); [DeviceCheckRun] drives the phone and the glasses for any screen.
 */
object DeviceCheck {

    enum class Verdict { PASS, FAIL, SKIPPED }

    /** What a step needs that a person sets up once; two skips for one of these take the step out of the pass. */
    enum class Setup(val label: String) {
        BILLING("billing on the Google account (Gemini's voice)"),
        CLAUDE("a Claude key"),
    }

    /** How the runner can tell the result itself. */
    enum class Auto { NONE, RECONNECT, VOICE_ROUTES, VOICE_BUTTON, REAR_BUTTON, BARGE_IN, PHOTOS, CLIPS, LIVE_FPS, MEMO, TONE, SETUP_ONLY,
        /** 4.4.0: "Test both keys", voice chat, the voice assistant and the Claude link, each measured. */
        KEYS, VOICE_CHAT, VOICE_ASSISTANT, CLAUDE_LINK }

    data class Step(
        val id: String,
        val title: String,
        /** The plan section it proves. */
        val section: String,
        /** What Rick does (spoken and shown). */
        val prompt: String,
        /** When it passes (shown). */
        val passWhen: String,
        val auto: Auto = Auto.NONE,
        /** Experiments this step checks; off ones are offered "Turn on for this check". */
        val experiments: List<Experiment> = emptyList(),
        val setup: Setup? = null,
        /** Needs the glasses connected. */
        val glasses: Boolean = true,
    )

    val STEPS: List<Step> = listOf(
        // 4.4.0: Rick's three items first, each its own line, after the keys they need.
        Step("K1", "Test both keys", "4.4.0", "Nothing to do: I send a tiny request to each saved key, Claude's app functions, and a short clip to Gemini.",
            "Every saved key answers; times and the exact error are in the line", Auto.KEYS, glasses = false),
        // 4.4.1: questions only the AI answers (4.4.0 asked the time and the day, which the offline commands answer).
        Step("V1", VoiceItem.VOICE_CHAT.label, "4.4.0", "I start voice chat. Ask: $V1_FIRST. When I answer, ask: $V1_SECOND.",
            "Two questions heard and answered in one voice chat", Auto.VOICE_CHAT, glasses = false),
        // The question needs an app function (the AI can't know the battery) and leaves this screen open.
        Step("V2", VoiceItem.VOICE_ASSISTANT.label, "4.4.0", "Tap the glasses once, or press the glasses' voice button, and ask: how much battery do my glasses have.",
            "Your words are heard, the AI chooses the app function and the battery is spoken", Auto.VOICE_ASSISTANT, glasses = false),
        Step("V3", VoiceItem.CLAUDE_LINK.label, "4.4.0", "Nothing to do: this checks that your Claude key answered, with the app's functions.",
            "Claude answered text and chose open_screen; voice turns are answered by Claude", Auto.CLAUDE_LINK, setup = Setup.CLAUDE, glasses = false),
        Step("P1", "Background link, reconnect", "1.2", "Lock the phone for 30 seconds, fold and unfold the glasses, then unlock and come back here.",
            "Connected again within 10 s, no tap needed", Auto.RECONNECT),
        Step("P2", "Tap to talk on each mic", "1.4", "Each time I say go, say: what time is it. I switch the mic between the tries.",
            "Each mic: words heard and the answer spoken", Auto.VOICE_ROUTES),
        Step("P3", "Voice button and photo button double press", "1.4", "Press the glasses' voice button once. Then double-press the photo button.",
            "One voice turn starts (not two); the double press shows what it sends", Auto.VOICE_BUTTON),
        Step("P4", "Rear button repeat or stop", "1.4", "Ask: say a long sentence. Press the rear button while it speaks, then press it again.",
            "Speech stops; the second press repeats the answer", Auto.REAR_BUTTON),
        Step("P5", "Interrupt by talking", "1.4", "Ask something with a long answer, then talk over it.",
            "The answer stops and your new question is heard", Auto.BARGE_IN),
        Step("P6", "What am I looking at", "1.3, 1.5", "Double tap while looking at something with a label. Then open live view and ask: what is this.",
            "The answer names the object; with live view the picture is the live frame"),
        Step("P7", "Ask about a photo, translate, web answers", "1.4", "Say: describe my last photo. Then: how do you say thank you in Spanish. Then: what's the weather today.",
            "Three spoken answers; the web answer names a source", glasses = false),
        Step("P8", "Photo while live view is open, self-timer", "1.2, 1.3", "In live view press Take photo. Then say: take a photo in 5 seconds.",
            "Photo saved whole and live view comes back; the timer photo is saved after 5 s", Auto.PHOTOS),
        Step("P9", "Record live view, save the last 30 s", "1.3", "In live view record 10 seconds. Then say: save that.",
            "Two playable clips in the gallery", Auto.CLIPS, listOf(Experiment.RECORD_LIVE, Experiment.SAVE_CLIP)),
        Step("P10", "Live sharpen, last 16 pictures, sharp snapshot, burst", "1.3", "Open live view for 10 seconds, then take a sharp snapshot and a burst photo.",
            "Each saves a picture; live view stays at 20 fps or more with sharpen on", Auto.LIVE_FPS,
            listOf(Experiment.SHARPEN_LIVE, Experiment.KEEP_LIVE_PICTURES, Experiment.BURST_PHOTO)),
        Step("P11", "Voice memo", "1.2", "Say: start a memo. Talk for 5 seconds. Then: stop the memo.",
            "A playable recording", Auto.MEMO, listOf(Experiment.VOICE_MEMO), glasses = false),
        Step("P12", "Flashlight, timer, alarm, volume", "1.8", "Say: flashlight on. Then: set a timer for one minute. Then: volume up.",
            "Each happens on the phone", experiments = listOf(Experiment.FLASHLIGHT), glasses = false),
        Step("P13", "Remember this; parking and where am I", "1.5", "Say: remember my room is 412, then: what's my room number. Then: I parked here, then: where did I park.",
            "Correct spoken answers; the map opens", experiments = listOf(Experiment.MEMORY, Experiment.PLACES)),
        Step("P14", "Inspection log, blur faces", "1.5", "Say: log this: test. Then ask about a photo with a face in it.",
            "A log entry with photo and place; the picture sent has the face blurred", experiments = listOf(Experiment.INSPECTION_LOG, Experiment.BLUR_FACES)),
        Step("P15", "Find my glasses tone", "1.5", "Put the glasses down and say on the phone: find my glasses.",
            "The tone plays from the glasses and the volume comes back after", Auto.TONE, listOf(Experiment.FIND_TONE)),
        Step("P16", "Low battery alert, app lock, hide in Recents", "1.6", "Lock the app in Settings › Privacy, leave the app and open it again.",
            "The lock asks for your fingerprint; Recents shows a blank card", glasses = false),
        Step("P17", "Gemini's voice", "—", "Only when Gemini's voice is on and not refused for billing.",
            "Gemini's voice speaks a test line", Auto.SETUP_ONLY, setup = Setup.BILLING, glasses = false),
    )

    /** 4.4.1: V1's two questions (the offline commands answer neither, so they reach the AI). */
    const val V1_FIRST = "tell me a short fact about the moon"
    const val V1_SECOND = "and another one"

    /** 4.4.1: the log lines P9, P11 and P15 look for; the app writes them where it saves or plays. */
    const val LOG_RECORDING = "Live view: Recording saved"
    const val LOG_CLIP = "Live view: clip saved"
    const val LOG_MEMO = "Voice memo: saved"
    const val LOG_TONE = "Find my glasses: playing a loud tone"
    const val LOG_FOUND = "Find my glasses: Found them"

    /**
     * 4.4.1: how long a measured step waits for its evidence before it suggests FAIL with what it looked for (4.4.0
     * waited for ever, so a step that saw nothing had no verdict but Rick's).
     */
    fun waitMs(a: Auto, baseMs: Long = 120_000L): Long = when (a) {
        Auto.NONE, Auto.SETUP_ONLY, Auto.KEYS, Auto.CLAUDE_LINK, Auto.VOICE_ROUTES, Auto.LIVE_FPS -> 0L
        // 4.5.0: Fine-tuning G4 is the base; the reconnect gets 60 s more and voice chat 30 s more, as in 4.4.1.
        Auto.RECONNECT -> baseMs + 60_000L
        Auto.VOICE_CHAT -> baseMs + 30_000L
        else -> baseMs
    }

    /** What a measured step looked for, for its FAIL line when nothing came. */
    fun lookedFor(a: Auto): String = when (a) {
        Auto.RECONNECT -> "leaving the app and coming back"
        Auto.VOICE_BUTTON -> "the glasses' voice button"
        Auto.REAR_BUTTON -> "the rear button"
        Auto.BARGE_IN -> "a reply interrupted by your voice"
        Auto.PHOTOS -> "two saved photos"
        Auto.CLIPS -> "two saved clips (\"$LOG_RECORDING\" / \"$LOG_CLIP\")"
        Auto.MEMO -> "a saved memo (\"$LOG_MEMO\")"
        Auto.TONE -> "the find tone (\"$LOG_TONE\")"
        Auto.VOICE_CHAT -> "two answered turns in one voice chat"
        Auto.VOICE_ASSISTANT -> "an AI answer that chose an app function"
        else -> "its evidence"
    }

    /** 4.4.1: P17 plays Gemini's voice preview itself; [error] is what went wrong, or null when it played. */
    fun geminiVoice(error: String?): Result =
        if (error == null) Result("P17", Verdict.PASS, "Gemini's voice played its test line (did you hear it?)", auto = true)
        else Result("P17", Verdict.FAIL, error, auto = true)

    fun timedOut(id: String, a: Auto, ms: Long): Result = Result(id, Verdict.FAIL, "nothing measured in ${ms / 1000} s (looked for ${lookedFor(a)})", auto = true)

    /** 4.4.1: the line a step marked by hand gets: who marked it, and what was measured when that differs. */
    fun marked(id: String, v: Verdict, note: String?, suggested: Result?, measured: Boolean): Result {
        if (suggested != null && suggested.id == id && suggested.verdict == v) return suggested
        val base = note ?: when (v) { Verdict.SKIPPED -> "skipped by you"; else -> "marked by you" }
        val extra = when {
            suggested != null && suggested.id == id -> "; measured: ${suggested.verdict} ${suggested.note ?: ""}".trimEnd()
            measured -> " (nothing measured yet)"
            else -> ""
        }
        return Result(id, v, base + extra)
    }

    /** The pass: every step that wasn't skipped twice for lack of a setup. */
    fun plan(skips: Map<String, Int>): List<Step> = STEPS.filter { (skips[it.id] ?: 0) < 2 }

    /** The steps left out, for the report: "P17 (skipped twice: no billing, no Claude key)". */
    fun leftOut(skips: Map<String, Int>): List<String> = STEPS.filter { (skips[it.id] ?: 0) >= 2 }.map { "${it.id} ${it.title} (skipped twice for lack of a setup; stays in Advanced)" }

    /**
     * Why [s] is skipped before it starts, or null when it can run: the glasses aren't connected, or (P17) neither
     * Gemini's voice with billing nor a Claude key is set up.
     */
    fun skipReason(s: Step, connected: Boolean, geminiVoiceReady: Boolean, claudeKey: Boolean, anyKey: Boolean = true): String? = when {
        s.glasses && !connected -> "the glasses aren't connected"
        s.auto == Auto.SETUP_ONLY && !geminiVoiceReady -> "not set up (Gemini's voice is off or refused for billing)"
        s.auto == Auto.CLAUDE_LINK && !claudeKey -> "not set up (no Claude key)"
        s.auto == Auto.KEYS && !anyKey -> "not set up (no AI key saved)"
        else -> null
    }

    /** Whether a skip of [s] counts toward leaving the pass (a missing setup only, never a missing connection). */
    fun setupSkip(s: Step, reason: String?): Boolean = (s.auto == Auto.SETUP_ONLY || s.setup != null || s.auto == Auto.KEYS) &&
        reason != null && reason.startsWith("not set up")

    /** The skip counts after a pass: each setup skip adds one; a step that ran starts again from 0. */
    fun afterRun(skips: Map<String, Int>, results: List<Result>): Map<String, Int> {
        val out = HashMap(skips)
        for (r in results) {
            val step = STEPS.firstOrNull { it.id == r.id } ?: continue
            if (r.verdict == Verdict.SKIPPED && setupSkip(step, r.note)) out[r.id] = (out[r.id] ?: 0) + 1
            else if (r.verdict != Verdict.SKIPPED) out.remove(r.id)
        }
        return out
    }

    /** One step's outcome; [note] says why (the evidence, or the skip reason); [auto] when the app measured it. */
    data class Result(val id: String, val verdict: Verdict, val note: String?, val auto: Boolean = false)

    fun line(r: Result): String {
        val step = STEPS.firstOrNull { it.id == r.id }
        val tag = when (r.verdict) { Verdict.PASS -> "PASS   "; Verdict.FAIL -> "FAIL   "; Verdict.SKIPPED -> "SKIPPED" }
        return "$tag ${r.id} ${step?.title ?: ""}" + (r.note?.let { ": $it" } ?: "") + if (r.auto) " (measured)" else ""
    }

    fun summary(results: List<Result>): String {
        val n = results.groupingBy { it.verdict }.eachCount()
        return "${n[Verdict.PASS] ?: 0} PASS, ${n[Verdict.FAIL] ?: 0} FAIL, ${n[Verdict.SKIPPED] ?: 0} SKIPPED"
    }

    /** What to fix first: every FAIL, in step order (it moves to the top of the plan's §0.1). */
    fun fixFirst(results: List<Result>): List<String> = results.filter { it.verdict == Verdict.FAIL }.map { line(it).removePrefix("FAIL    ").trim() }

    // ---------------- reading the evidence from the connection log ----------------

    /** P3: the voice button ran once (and not twice within a second). Null: nothing seen yet. */
    fun voiceButton(lines: List<String>): Result? {
        val presses = lines.count { "Gesture: Glasses voice button" in it }
        val dropped = lines.count { "dropped (the same press as the glasses' voice button" in it }
        if (presses == 0) return null
        return Result("P3", Verdict.PASS, "voice button seen $presses time(s)" + if (dropped > 0) ", the same press's media key dropped $dropped time(s)" else "", auto = true)
    }

    // ---- 4.4.0: the three items, from the log lines the app writes ----

    private val AI_LINE = Regex("AI: (Anthropic Claude|Google Gemini) \\(([^)]*)\\) (answered|chose ([^ ]+(?:, [^ ]+)*)|failed: .*) in (\\d+) ms")

    /** One "AI: …" line read back: who, which model, what (answered, chose …, failed …), in how many ms. */
    data class AiAnswer(val provider: String, val model: String, val what: String, val ms: Long, val search: Boolean = false) {
        val failed: Boolean get() = what.startsWith("failed")
        val claude: Boolean get() = provider == AiProvider.CLAUDE.label
    }

    fun aiAnswers(lines: List<String>): List<AiAnswer> = lines.mapNotNull { l ->
        AI_LINE.find(l)?.let { m -> AiAnswer(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[5].toLongOrNull() ?: 0, "with Google Search" in l) }
    }

    /** Which mic and transcription the turns used, in a few words, from the log. */
    fun micNote(lines: List<String>): String {
        val glasses = lines.any { "Voice: Gemini wrote down" in it }
        val fellBack = lines.count { "listens on the phone's mic for this turn" in it }
        val phone = lines.any { "Voice mic: phone" in it || "phone mic (the phone's speech recognizer)" in it }
        return when {
            glasses && fellBack == 0 -> "glasses' mic, Gemini wrote it down"
            glasses -> "glasses' mic; $fellBack turn(s) fell back to the phone's recognizer"
            fellBack > 0 -> "the phone's recognizer after the glasses' mic gave no words"
            phone -> "the phone's mic"
            else -> "mic not logged"
        }
    }

    /**
     * V2: the voice assistant: the words reached the AI and it chose an app function. Null: still waiting.
     * 4.4.1: [claudeKey] means "Claude is the one that answers" (Answers from), not just "a Claude key is saved".
     */
    fun voiceAssistant(lines: List<String>, claudeKey: Boolean): Result? {
        val answers = aiAnswers(lines)
        answers.firstOrNull { it.failed }?.let { return Result("V2", Verdict.FAIL, "${it.provider} (${it.model}) ${it.what}; ${micNote(lines)}", auto = true) }
        if (lines.any { "No mic worked" in it }) return Result("V2", Verdict.FAIL, "no mic worked", auto = true)
        val chose = answers.firstOrNull { it.what.startsWith("chose") } ?: return null
        if (claudeKey && !chose.claude) return Result("V2", Verdict.FAIL, "${chose.provider} answered although Claude should answer", auto = true)
        return Result("V2", Verdict.PASS, "${chose.provider} (${chose.model}) ${chose.what} in ${chose.ms} ms; ${micNote(lines)}", auto = true)
    }

    /** The offline command answers in [lines] ("Voice timing: command util.time: first audio …"). */
    fun commandAnswers(lines: List<String>): Int = lines.count { "Voice timing: command " in it && "nothing to say" !in it }

    /**
     * V1: voice chat: two questions answered in one chat (by the AI or, 4.4.1, by the offline commands). Null: still
     * waiting. [claudeKey]: Claude is the one that answers ([voiceAssistant]).
     */
    fun voiceChat(lines: List<String>, claudeKey: Boolean): Result? {
        val on = lines.any { "Voice chat on:" in it }
        val answers = aiAnswers(lines)
        answers.firstOrNull { it.failed }?.let { return Result("V1", Verdict.FAIL, "${it.provider} (${it.model}) ${it.what}; ${micNote(lines)}", auto = true) }
        val ok = answers.filter { !it.failed }
        val commands = commandAnswers(lines)
        if (on && ok.size + commands >= 2) {
            if (claudeKey && ok.any { !it.claude && !it.search }) return Result("V1", Verdict.FAIL, "a turn was answered by Gemini although Claude should answer", auto = true)
            val ai = if (ok.isNotEmpty()) "by ${ok.first().provider} (" + ok.joinToString { "${it.ms} ms" } + ")" else null
            val who = if (commands == 0) ai!! else listOfNotNull(ai?.let { "${ok.size} $it" }, "$commands by the offline commands").joinToString(", ")
            return Result("V1", Verdict.PASS, "${ok.size + commands} turns answered $who; ${micNote(lines)}", auto = true)
        }
        lines.firstOrNull { "Voice chat ended (" in it }?.let { l ->
            return Result("V1", Verdict.FAIL, "voice chat ended after ${ok.size + commands} answer(s): " + l.substringAfter("Voice chat ended (").substringBefore(")") + "; ${micNote(lines)}", auto = true)
        }
        if (lines.any { "No mic worked for voice chat" in it }) return Result("V1", Verdict.FAIL, "no mic worked for voice chat", auto = true)
        return null
    }

    /**
     * V3: the Claude link: both Claude key checks passed, and no voice turn of this pass went to Gemini instead.
     * 4.4.1: with "Answers from: Gemini" ([expectClaude] false) Gemini's turns are by choice: noted, not a FAIL.
     */
    fun claudeLink(checks: List<KeyTest.Check>, hasClaude: Boolean, lines: List<String>, expectClaude: Boolean = true): Result {
        val base = KeyTest.claudeLink(checks, hasClaude)
        if (base.verdict != Verdict.PASS) return base
        val answers = aiAnswers(lines)
        if (!expectClaude) return base.copy(note = base.note + "; Answers from: Gemini, so voice turns go to Gemini by your choice")
        // A question about today goes to Gemini with Google Search by design; anything else must be Claude's.
        val notClaude = answers.filter { !it.claude && !it.failed && !it.search }
        if (notClaude.isNotEmpty()) return Result("V3", Verdict.FAIL, "Claude's key works, but ${notClaude.size} voice turn(s) were answered by Gemini", auto = true)
        val voice = answers.count { it.claude && !it.failed }
        return base.copy(note = base.note + if (voice > 0) "; $voice voice turn(s) answered by Claude" else "")
    }

    /** P4: the rear button arrived. */
    fun rearButton(lines: List<String>): Boolean = lines.any { "Gesture: Rear button" in it }

    /** P5: a reply was interrupted by voice. */
    fun bargeIn(lines: List<String>): Boolean = lines.any { "reply interrupted by your voice" in it }

    /** P8: how many photos were saved. */
    fun photosSaved(lines: List<String>): Int = lines.count { it.contains("Saved photo") || it.contains("Photo saved") }

    /** P9 / P11: saved clips and memos. */
    fun clipsSaved(lines: List<String>): Int = lines.count { LOG_CLIP in it || LOG_RECORDING in it }

    fun memoSaved(lines: List<String>): Boolean = lines.any { LOG_MEMO in it }

    /** P15: the find tone played (or was stopped by a tap: found). */
    fun tonePlayed(lines: List<String>): Boolean = lines.any { LOG_TONE in it || LOG_FOUND in it }

    /** P10: live view's rate with sharpen on; FAIL below [MIN_FPS]. */
    const val MIN_FPS = 20.0

    fun liveFps(fps: Double, sharpen: Boolean): Result = liveFps(fps, if (sharpen) "with sharpen on" else "")

    /**
     * 4.4.1: [fps] is what the screen showed, measured from the first picture (4.4.0 counted pictures received over
     * Bluetooth from before the open, so a slow start failed a healthy stream and sharpening's cost never showed);
     * [sharpen] says how sharpening really ran ([sharpenNote]).
     */
    fun liveFps(fps: Double, sharpen: String, minFps: Double = MIN_FPS): Result {
        val how = if (sharpen.isEmpty()) "" else " $sharpen"
        return if (fps <= 0.0) Result("P10", Verdict.FAIL, "no live pictures shown$how", auto = true)
        else if (fps < minFps) Result("P10", Verdict.FAIL, String.format(Locale.US, "%.1f fps shown%s (under %.0f)", fps, how, minFps), auto = true)
        else Result("P10", Verdict.PASS, String.format(Locale.US, "%.1f fps shown%s", fps, how), auto = true)
    }

    /** How live sharpening really ran during P10: [wanted] the setting, [sdk] Android's API level, [running] on the screen. */
    fun sharpenNote(wanted: Boolean, sdk: Int, running: Boolean): String = when {
        !wanted -> "with sharpen off"
        sdk < 33 -> "with sharpen unavailable (Android 12 and below)"
        running -> "with sharpen on"
        else -> "with sharpen turned off by live view (too slow with it)"
    }

    /** P10: the window waits this long for the first shown picture, then counts for [LIVE_WINDOW_MS]. */
    const val LIVE_FIRST_MS = 15_000L
    const val LIVE_WINDOW_MS = 10_000L

    /** P1: reconnected within [RECONNECT_MS] of coming back. */
    const val RECONNECT_MS = 10_000L

    fun reconnect(msAfterReturn: Long?): Result = when {
        msAfterReturn == null -> Result("P1", Verdict.FAIL, "not connected again", auto = true)
        msAfterReturn <= RECONNECT_MS -> Result("P1", Verdict.PASS, "connected ${msAfterReturn / 1000.0} s after coming back", auto = true)
        else -> Result("P1", Verdict.FAIL, "connected only after ${msAfterReturn / 1000} s", auto = true)
    }

    /** P2: one try per mic, each "mic: heard … → first audio N ms" or what went wrong. */
    data class VoiceTry(val mic: String, val heard: Boolean, val note: String)

    fun voiceRoutes(tries: List<VoiceTry>): Result {
        val ok = tries.count { it.heard }
        val text = tries.joinToString("; ") { "${it.mic}: ${it.note}" }
        return when {
            tries.isEmpty() -> Result("P2", Verdict.SKIPPED, "no mic to try")
            ok == tries.size -> Result("P2", Verdict.PASS, text, auto = true)
            else -> Result("P2", Verdict.FAIL, "$ok of ${tries.size} mics worked: $text", auto = true)
        }
    }

    /** The report to share: the phone and glasses, every step's line, the voice timings, what to fix first, the log. */
    fun report(header: List<String>, results: List<Result>, timings: List<String>, leftOut: List<String>, log: List<String>): String = buildString {
        appendLine("P3 Companion · Device check")
        header.forEach { appendLine(it) }
        appendLine()
        appendLine(summary(results))
        results.forEach { appendLine(line(it)) }
        if (leftOut.isNotEmpty()) { appendLine(); appendLine("Not in this pass:"); leftOut.forEach { appendLine("  $it") } }
        appendLine()
        appendLine("Voice timings (plan §2.8):")
        VoiceStamps.summary(timings)?.let { appendLine("  $it") }
        if (timings.isEmpty()) appendLine("  none recorded") else timings.forEach { appendLine("  " + it.substringAfter("Voice stages: ", it).let { s -> "Voice stages: $s" }) }
        val fix = fixFirst(results)
        if (fix.isNotEmpty()) { appendLine(); appendLine("Fix first (next release, plan §0.1):"); fix.forEach { appendLine("  $it") } }
        appendLine()
        appendLine("Connection log (last lines):")
        log.forEach { appendLine(it) }
    }
}

/**
 * 4.3.0: runs the Device check on the main thread for whichever screen shows it ([onChange] after every change).
 * Each step is spoken; measured steps mark themselves, the others wait for [mark] (Pass, Fail or Skip). [turnOn]
 * switches on a step's experiments. [done] when the last step is marked.
 * 4.4.1: one run per process ([active]): a screen rebuilt by a theme change or a recreated activity [attach]es to it
 * again instead of losing it (4.4.0 lost the whole pass when P16's "Hide in Recents" rebuilt the screen).
 */
class DeviceCheckRun(host: AppHost, onChange: () -> Unit) {
    private var a: AppHost = host
    private var onChange: () -> Unit = onChange
    private val main = Handler(Looper.getMainLooper())
    private val g get() = a.glasses
    private val prefs get() = a.prefs
    private val startedAt = SystemClock.elapsedRealtime()
    private var logMark = 0L
    private var stepToken = 0
    val steps: List<DeviceCheck.Step> = DeviceCheck.plan(prefs.deviceCheckSkips)
    val results = ArrayList<DeviceCheck.Result>()
    var index = -1; private set
    val current: DeviceCheck.Step? get() = steps.getOrNull(index)
    /** Live lines about the step on screen (what was measured so far). */
    val notes = ArrayList<String>()
    /** A verdict the app measured for the step on screen, waiting for Rick to confirm or change. */
    var suggested: DeviceCheck.Result? = null; private set
    var finished = false; private set
    var report: String? = null; private set
    private val timings = ArrayList<String>()

    private fun now() = SystemClock.elapsedRealtime()
    private fun changed() = onChange()

    /** 4.4.1: a new screen (after the activity was rebuilt) takes over this run. */
    fun attach(host: AppHost, onChange: () -> Unit) { a = host; this.onChange = onChange }

    fun start() {
        active = this
        g.addLog("Device check: started, ${steps.size} steps")
        next()
    }

    /** The screen left: the check stops where it is (its results so far make the report). */
    fun stop() {
        if (finished) return
        stepToken++
        a.assistant.forcedRoute = null
        if (index >= 0 && index < steps.size && results.none { it.id == steps[index].id }) results += DeviceCheck.Result(steps[index].id, DeviceCheck.Verdict.SKIPPED, "the check was left")
        finish()
    }

    /** Rick's answer for the step on screen. 4.4.1: a measured verdict counts only for the step it was measured for. */
    fun mark(v: DeviceCheck.Verdict, note: String? = null) {
        val s = current ?: return
        if (results.any { it.id == s.id }) return
        results += DeviceCheck.marked(s.id, v, note, suggested, s.auto != DeviceCheck.Auto.NONE)
        next()
    }

    /** Switches on the experiments the step on screen checks. */
    fun turnOn() {
        current?.experiments?.forEach { prefs.setExperiment(it, true) }
        notes += "Turned on: " + (current?.experiments?.joinToString { it.label } ?: "")
        changed()
    }

    private fun next() {
        stepToken++
        suggested = null
        notes.clear()
        // 4.4.1: a step's voice chat (V1) never runs on into the next step.
        if (a.assistant.voiceChatOn) a.assistant.endVoiceChat("the Device check step is done")
        a.assistant.skipOfflineOnce = false
        index++
        val s = current ?: run { finish(); return }
        logMark = g.logCount
        val reason = DeviceCheck.skipReason(s, connected(), geminiVoiceReady(), prefs.aiKey(AiProvider.CLAUDE) != null,
            prefs.aiKey(AiProvider.CLAUDE) != null || prefs.aiKey(AiProvider.GEMINI) != null)
        if (reason != null) {
            results += DeviceCheck.Result(s.id, DeviceCheck.Verdict.SKIPPED, reason)
            g.addLog("Device check: ${s.id} skipped ($reason)")
            changed()
            main.postDelayed({ next() }, 400)
            return
        }
        changed()
        g.addLog("Device check: ${s.id} ${s.title}")
        // 4.4.1: the token is taken now: a step skipped while its intro was spoken never runs during the next one.
        val token = stepToken
        say("${s.id}. ${s.title}. ${s.prompt}") { if (token == stepToken) watch(s, token) }
    }

    private fun connected() = g.state == XkGlasses.State.READY || g.state == XkGlasses.State.BUSY

    /** 4.4.1: who answers voice turns now (Answers from), not just whether a Claude key is saved. */
    private fun expectClaude() = prefs.aiProvider == AiProvider.CLAUDE

    private fun geminiVoiceReady(): Boolean = prefs.geminiVoiceOn && prefs.aiKey(AiProvider.GEMINI) != null &&
        !TtsBilling.blocked(TtsBilling.blockedThisRun, prefs.geminiVoiceRefusedKey, prefs.aiKey(AiProvider.GEMINI))

    /** The connection log lines since the step started. */
    private fun stepLines(): List<String> = g.logSince(logMark).also { l ->
        l.filter { VoiceStamps.isStagesLine(it) && it !in timings }.forEach { timings += it }
    }

    private fun suggest(r: DeviceCheck.Result) {
        suggested = r
        notes += "Measured: " + DeviceCheck.line(r)
        changed()
    }

    /** Watches the log (and the link) for the step's evidence until it's marked. */
    private fun watch(s: DeviceCheck.Step, token: Int) {
        val since = now()
        when (s.auto) {
            DeviceCheck.Auto.RECONNECT -> { leftAt = 0L; backAt = 0L; watchReconnect(token, since) }
            DeviceCheck.Auto.VOICE_ROUTES -> voiceRoutes(token)
            DeviceCheck.Auto.LIVE_FPS -> liveFps(token)
            DeviceCheck.Auto.KEYS -> keys(token)
            DeviceCheck.Auto.CLAUDE_LINK -> suggest(DeviceCheck.claudeLink(keyChecks, prefs.aiKey(AiProvider.CLAUDE) != null, voiceLines, expectClaude()))
            DeviceCheck.Auto.VOICE_CHAT -> { a.withMic { a.assistant.startVoiceChat() }; poll(s, token, since) }
            DeviceCheck.Auto.VOICE_ASSISTANT -> { a.assistant.skipOfflineOnce = true; poll(s, token, since) }
            // 4.4.1: P17 plays the test line itself (4.4.0 only waited for a mark).
            DeviceCheck.Auto.SETUP_ONLY -> a.assistant.speech.previewGemini(prefs.geminiVoice, Languages.byName(prefs.replyLanguage).tag) { err ->
                main.post { if (token == stepToken) suggest(DeviceCheck.geminiVoice(err)) }
            }
            else -> poll(s, token, since)
        }
    }

    private fun poll(s: DeviceCheck.Step, token: Int, since: Long) {
        if (token != stepToken) return
        val lines = stepLines()
        val found: DeviceCheck.Result? = when (s.auto) {
            DeviceCheck.Auto.VOICE_BUTTON -> DeviceCheck.voiceButton(lines)
            DeviceCheck.Auto.REAR_BUTTON -> if (DeviceCheck.rearButton(lines)) DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "the rear button arrived", auto = true) else null
            DeviceCheck.Auto.BARGE_IN -> if (DeviceCheck.bargeIn(lines)) DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "a reply was interrupted by your voice", auto = true) else null
            DeviceCheck.Auto.PHOTOS -> DeviceCheck.photosSaved(lines).takeIf { it >= 2 }?.let { DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "$it photos saved", auto = true) }
            DeviceCheck.Auto.CLIPS -> DeviceCheck.clipsSaved(lines).takeIf { it >= 2 }?.let { DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "$it clips saved", auto = true) }
            DeviceCheck.Auto.MEMO -> if (DeviceCheck.memoSaved(lines)) DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "a memo was saved", auto = true) else null
            DeviceCheck.Auto.TONE -> if (DeviceCheck.tonePlayed(lines)) DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "the tone played (did you hear it?)", auto = true) else null
            DeviceCheck.Auto.VOICE_CHAT -> DeviceCheck.voiceChat(lines, expectClaude())
            DeviceCheck.Auto.VOICE_ASSISTANT -> DeviceCheck.voiceAssistant(lines, expectClaude())
            else -> null
        }
        if (found != null && suggested == null) {
            if (s.auto == DeviceCheck.Auto.VOICE_CHAT || s.auto == DeviceCheck.Auto.VOICE_ASSISTANT) voiceLines += lines
            if (s.auto == DeviceCheck.Auto.VOICE_CHAT) a.assistant.endVoiceChat("the Device check step is done")
            suggest(found)
        }
        // 4.4.1: nothing measured in time: a FAIL that says what it looked for (Rick can still mark it otherwise).
        val limit = DeviceCheck.waitMs(s.auto)
        if (suggested == null && limit > 0 && now() - since >= limit) {
            if (s.auto == DeviceCheck.Auto.VOICE_CHAT) { voiceLines += lines; a.assistant.endVoiceChat("the Device check step timed out") }
            suggest(DeviceCheck.timedOut(s.id, s.auto, limit))
        }
        if (suggested != null) return
        main.postDelayed({ poll(s, token, since) }, 500)
    }

    // ---- P1: back on screen, connected again within 10 s ----
    private var leftAt = 0L
    private var backAt = 0L

    /** The screen showing the check came back (unlock): P1 measures from here. */
    fun resumed() { backAt = now() }

    /** The screen showing the check went away (lock). */
    fun paused() { leftAt = now() }

    private fun watchReconnect(token: Int, since: Long) {
        if (token != stepToken) return
        val back = backAt
        if (leftAt > 0 && back > leftAt) {
            if (g.state == XkGlasses.State.READY) { suggest(DeviceCheck.reconnect((now() - back).coerceAtLeast(0))); return }
            if (now() - back > DeviceCheck.RECONNECT_MS) { suggest(DeviceCheck.reconnect(null)); return }
        } else if (now() - since >= DeviceCheck.waitMs(DeviceCheck.Auto.RECONNECT)) {
            suggest(DeviceCheck.timedOut("P1", DeviceCheck.Auto.RECONNECT, DeviceCheck.waitMs(DeviceCheck.Auto.RECONNECT))); return
        }
        main.postDelayed({ watchReconnect(token, since) }, 250)
    }

    // ---- 4.4.0: K1, the keys; their checks feed V3 (the Claude link) ----
    private val keyChecks = ArrayList<KeyTest.Check>()
    /** The voice steps' log lines, for V3 (which provider answered the voice turns). */
    private val voiceLines = ArrayList<String>()

    private fun keys(token: Int) {
        notes += "Testing both keys…"
        changed()
        Thread {
            val checks = runCatching { KeyTestRun.run(prefs) { line -> main.post { g.addLog(line) } } }
            main.post {
                if (token != stepToken) return@post
                val list = checks.getOrElse { emptyList() }
                keyChecks.clear(); keyChecks += list
                list.forEach { notes += KeyTest.line(it) }
                suggest(checks.exceptionOrNull()?.let { e -> DeviceCheck.Result("K1", DeviceCheck.Verdict.FAIL, "the key test stopped: ${e.message ?: e.javaClass.simpleName}", auto = true) }
                    ?: KeyTest.keysResult(list))
            }
        }.start()
    }

    // ---- P2: one voice turn on each mic (4.4.0: the phone and the glasses' data link; call audio is out of voice) ----
    private fun voiceRoutes(token: Int) {
        val mics = buildList {
            add(MicRoute.PHONE)
            if (connected() && prefs.aiKey(AiProvider.GEMINI) != null) add(MicRoute.GLASSES_SPP)
        }
        val tries = ArrayList<DeviceCheck.VoiceTry>()
        fun one(i: Int) {
            if (token != stepToken) return
            val r = mics.getOrNull(i) ?: run { suggest(DeviceCheck.voiceRoutes(tries)); return }
            notes += "Try ${i + 1} of ${mics.size}: the ${r.label}"
            changed()
            say("Go: what time is it.") {
                if (token != stepToken) return@say
                val t0 = now()
                val mark0 = g.logCount
                a.assistant.forcedRoute = r
                a.assistant.markKey()
                a.withMic { a.assistant.voiceChat() }
                waitFor(30_000, { now() - t0 > 1_500 && a.assistant.phase == Assistant.Phase.IDLE }) {
                    if (token != stepToken) return@waitFor
                    val lines = g.logSince(mark0)
                    val stage = lines.lastOrNull { VoiceStamps.isStagesLine(it) }
                    val failed = lines.any { "No mic worked" in it } || a.assistant.lastVoiceError != null || stage == null
                    val used = a.assistant.micInUse
                    val note = if (!failed) (stage?.let { VoiceStamps.endToAudio(it)?.let { ms -> "answered, end of speech → first audio $ms ms" } } ?: "answered") +
                        (used?.let { " on the $it" } ?: "")
                    else (a.assistant.lastVoiceError ?: "no answer") + (used?.let { " (used the $it)" } ?: "")
                    tries += DeviceCheck.VoiceTry(r.label, !failed && used == r.label, note)
                    notes += "${r.label}: $note"
                    changed()
                    main.postDelayed({ one(i + 1) }, 1_000)
                }
            }
        }
        one(0)
    }

    // ---- P10: live view's rate as the screen shows it, with the experiments on ----
    private fun liveFps(token: Int) {
        if (!connected()) { suggest(DeviceCheck.Result("P10", DeviceCheck.Verdict.SKIPPED, "the glasses aren't connected")); return }
        val wanted = prefs.experiment(Experiment.SHARPEN_LIVE)
        notes += "Opening live view; measuring 10 seconds from the first picture shown…"
        changed()
        a.whenConnected("open live view") { a.show(Route.LIVE) }
        val t0 = now()
        var p0 = -1L
        var w0 = 0L
        val tick = object : Runnable {
            override fun run() {
                if (token != stepToken) return
                val shown = a.liveShown()
                val n = shown?.first ?: -1L
                if (p0 < 0) {
                    // The window starts at the first picture on screen (the open handshake doesn't count).
                    if (shown != null && n > 0) { p0 = n; w0 = now() }
                    else if (now() - t0 > DeviceCheck.LIVE_FIRST_MS) { suggest(DeviceCheck.liveFps(0.0, DeviceCheck.sharpenNote(wanted, Build.VERSION.SDK_INT, false))); return }
                } else if (now() - w0 >= DeviceCheck.LIVE_WINDOW_MS) {
                    val fps = if (shown == null) 0.0 else (n - p0) * 1000.0 / (now() - w0).coerceAtLeast(1)
                    suggest(DeviceCheck.liveFps(fps, DeviceCheck.sharpenNote(wanted, Build.VERSION.SDK_INT, shown?.second == true)))
                    return
                }
                main.postDelayed(this, 250)
            }
        }
        main.postDelayed(tick, 250)
    }

    private fun finish() {
        if (finished) return
        finished = true
        stepToken++
        index = steps.size
        a.assistant.forcedRoute = null
        stepLines()
        prefs.deviceCheckSkips = DeviceCheck.afterRun(prefs.deviceCheckSkips, results)
        val header = listOf(
            "Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
            "Glasses: ${g.model ?: "?"}, firmware ${g.firmware ?: "?"}, ${if (connected()) "connected" else "not connected"}",
            "Gemini key: ${if (prefs.aiKey(AiProvider.GEMINI) != null) "set" else "not set"}; Claude key: ${if (prefs.aiKey(AiProvider.CLAUDE) != null) "set" else "not set"}; " +
                AiRoute.line(prefs.answersFrom, prefs.aiKey(AiProvider.GEMINI) != null, prefs.aiKey(AiProvider.CLAUDE) != null) + " " +
                "microphone: ${prefs.micChoice.label}; Gemini's voice: ${if (prefs.geminiVoiceOn) "on" else "off"}",
            "Low battery alert at ${if (prefs.lowBatteryAt == 0) "off" else "${prefs.lowBatteryAt}%"}; app lock: ${if (prefs.appLock) "on" else "off"}; " +
                "hide in Recents: ${if (prefs.secureWindow) "on" else "off"}",
            "Took ${(now() - startedAt) / 60_000} min",
        )
        val text = DeviceCheck.report(header, results, timings, DeviceCheck.leftOut(prefs.deviceCheckSkips), g.logLines(80))
        report = text
        prefs.deviceCheckReport = text
        g.addLog("Device check: " + DeviceCheck.summary(results))
        if (a.assistant.voiceChatOn) a.assistant.endVoiceChat("the Device check is done")
        if (a.assistant.phase == Assistant.Phase.IDLE) a.assistant.say("Device check done. " + DeviceCheck.summary(results) + ".")
        changed()
    }

    /** Speaks [text], then [then] once it's quiet again (at most 20 s). */
    private fun say(text: String, then: () -> Unit) {
        if (a.assistant.phase != Assistant.Phase.IDLE) a.assistant.stop()
        a.assistant.say(text)
        main.postDelayed({ waitFor(20_000, { a.assistant.phase == Assistant.Phase.IDLE }) { then() } }, 150)
    }

    private fun waitFor(ms: Long, cond: () -> Boolean, then: () -> Unit) {
        val end = now() + ms
        val check = object : Runnable {
            override fun run() {
                if (runCatching(cond).getOrDefault(false) || now() >= end) then() else main.postDelayed(this, 150)
            }
        }
        check.run()
    }

    companion object {
        /** 4.4.1: the run in progress (or the last finished one, for its report), kept across a rebuilt activity. */
        @Volatile var active: DeviceCheckRun? = null
    }
}
