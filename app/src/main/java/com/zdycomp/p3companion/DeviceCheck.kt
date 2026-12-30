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
        KEYS, VOICE_CHAT, VOICE_ASSISTANT, CLAUDE_LINK,
        /** 4.5.0: the steps that were marked by hand, now measured from the log (FEATURE-AUDIT F69). */
        HOLD, PHOTO_LOOK, PHOTO_ASK, PHONE_CMDS, MEMORY_PLACES, LOG_BLUR, LOCK_ALERT,
        /** 4.8.0: W1, the glasses' wake word. */
        WAKE }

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
        // 4.5.0: hold to talk had no switch in 4.4.1; I turn it on for this step and put it back after.
        Step("H1", "Hold to talk", "4.5.0", "On the Assistant tab, hold the mic button, say: what is the capital, pause for two seconds, then say: of France. Let go, then come back here.",
            "Both halves are one question (the pause didn't end it)", Auto.HOLD, glasses = false),
        Step("P1", "Background link, reconnect", "1.2", "Lock the phone, fold the glasses until they power off, wait 30 seconds, unfold them, then unlock and come back here.",
            "The link dropped, and it's back within 10 s of your return, no tap needed", Auto.RECONNECT),
        Step("P2", "Tap to talk on each mic", "1.4", "Each time I say go, say: what time is it. I switch the mic between the tries.",
            "Each mic: words heard and the answer spoken; the glasses' try shows Gemini's words", Auto.VOICE_ROUTES),
        // 4.5.0: the photo button's double press is cut (nothing on these glasses sends it).
        Step("P3", "Voice button", "1.4", "Press the glasses' voice button once.",
            "One voice turn starts (not two)", Auto.VOICE_BUTTON),
        // 4.8.0: the glasses' own wake word. The phrase isn't known; the step lists every frame the glasses send.
        // The phrase is shown, never spoken: the phone's voice could wake the glasses itself.
        Step("W1", "Wake word", "4.8.0", "Don't touch the glasses. When I stop talking, say the glasses' wake phrase shown on the screen. I listen for 20 seconds.",
            "A voice turn starts from the glasses by itself; otherwise the frames they sent are listed for the next fix", Auto.WAKE),
        Step("P4", "Rear button repeat or stop", "1.4", "I'll read a long passage. Press the rear button while I speak, then press it again.",
            "Speech stops at once; the second press says the answer again", Auto.REAR_BUTTON),
        Step("P5", "Interrupt by talking", "1.4", "I start voice chat on the glasses' mic and read a long passage. Talk over me: say stop, what time is it.",
            "The answer stops and your words are heard", Auto.BARGE_IN),
        Step("P6", "What am I looking at", "1.3, 1.5", "With live view closed, double tap while looking at something with a label. Then open live view and double tap again.",
            "Two answers: one from a glasses photo, one from the live picture", Auto.PHOTO_LOOK),
        Step("P7", "Ask about a photo, translate, web answers", "1.4", "Say: describe my last photo. Then: how do you say thank you in Spanish. Then: what's the weather today.",
            "Three answers: the photo, the translation and one with Google Search", Auto.PHOTO_ASK, glasses = false),
        Step("P8", "Photo while live view is open, self-timer", "1.2, 1.3", "In live view press Take photo. Then say: take a photo in 5 seconds.",
            "Photo saved whole and live view comes back; the timer photo is saved after 5 s", Auto.PHOTOS),
        Step("P9", "Record live view, save the last 30 s", "1.3", "In live view record 10 seconds. Then say: save that.",
            "Two playable clips in the gallery", Auto.CLIPS, listOf(Experiment.RECORD_LIVE, Experiment.SAVE_CLIP)),
        Step("P10", "Sharpened live view, Sharp shot, burst", "1.3", "Open live view for 10 seconds, hold your head still and press Sharp shot, then take a burst photo.",
            "Live view stays at 20 fps or more sharpened; the Sharp shot is saved within 3 s; the burst is saved", Auto.LIVE_FPS,
            listOf(Experiment.BURST_PHOTO)),
        Step("P11", "Voice memo", "1.2", "Say: start a memo. Talk for 5 seconds. Then: stop the memo.",
            "A playable recording", Auto.MEMO, listOf(Experiment.VOICE_MEMO), glasses = false),
        Step("P12", "Flashlight, timer, volume", "1.8", "Say: flashlight on. Then: set a timer for one minute. Then: volume up.",
            "Each command runs on the phone", Auto.PHONE_CMDS, experiments = listOf(Experiment.FLASHLIGHT), glasses = false),
        Step("P13", "Remember this; parking and where am I", "1.5", "Say: remember my room is 412, then: what's my room number. Then: I parked here, then: where did I park.",
            "The room number comes back as 412; parking saved and found", Auto.MEMORY_PLACES, experiments = listOf(Experiment.MEMORY, Experiment.PLACES)),
        Step("P14", "Inspection log, blur faces", "1.5", "Say: log this: test. Then look at a face and say: what am I looking at.",
            "A log entry with its photo; a face blurred before the picture is sent", Auto.LOG_BLUR, listOf(Experiment.INSPECTION_LOG, Experiment.BLUR_FACES)),
        Step("P15", "Find my glasses tone", "1.5", "Put the glasses down and say on the phone: find my glasses.",
            "The tone plays from the glasses and the volume comes back after", Auto.TONE, listOf(Experiment.FIND_TONE)),
        Step("P16", "Low battery alert, app lock, hide in Recents", "1.6", "I post a test low-battery alert. Then set Lock the app in Settings › Privacy, leave the app, open it again and unlock it.",
            "The test alert posts; the lock asks and unlocks (Recents' blank card you confirm by hand)", Auto.LOCK_ALERT, glasses = false),
        Step("P17", "Gemini's voice", "—", "Only when Gemini's voice is on and not refused for billing.",
            "Gemini's voice speaks a test line", Auto.SETUP_ONLY, setup = Setup.BILLING, glasses = false),
    )

    /** 4.4.1: V1's two questions (the offline commands answer neither, so they reach the AI). */
    const val V1_FIRST = "tell me a short fact about the moon"
    const val V1_SECOND = "and another one"

    /** 4.5.0: what P4 and P5 read aloud (long enough to press a button or talk over it). */
    const val LONG_PASSAGE = "This is a long test answer for the Device check. It goes on for a while so you have time to act. " +
        "The glasses' rear button should stop it at once, and a second press should say it again. If you talk over it in voice chat, " +
        "it should stop and listen to you instead. Here is some more text so the reading lasts about twenty seconds: the quick brown fox " +
        "jumps over the lazy dog, and the lazy dog does not seem to mind at all. One, two, three, four, five, six, seven, eight, nine, ten."

    /** P2 (4.5.0): what the glasses' try wrote down, or why it fell back, from the log. */
    fun sttOutcome(lines: List<String>): String? {
        lines.lastOrNull { "Voice: Gemini wrote down" in it }?.let { l ->
            val words = l.substringAfter(" ms: ", "").trim()
            val ms = Regex("in (\\d+) ms").find(l)?.groupValues?.get(1)
            return "Gemini wrote down \"${words.take(60)}\"" + (ms?.let { " in $it ms" } ?: "")
        }
        return lines.lastOrNull { "listens on the phone's mic for this turn" in it }?.substringAfter("Voice: ")?.substringBefore(";")?.let { "no words from the glasses: $it" }
    }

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
        Auto.WAKE -> WakeWord.TEST_MS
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
        Auto.HOLD -> "\"Voice: hold to talk\" with two parts"
        Auto.PHOTO_LOOK -> "two photo answers (\"photo: glasses\" and \"photo: live frame\")"
        Auto.PHOTO_ASK -> "a photo answer, a translation and a web answer"
        Auto.PHONE_CMDS -> "the flashlight, timer and volume commands"
        Auto.MEMORY_PLACES -> "remember, recall, park and find"
        Auto.LOG_BLUR -> "an inspection log entry and a blurred face"
        Auto.LOCK_ALERT -> "the test alert and the app lock"
        Auto.WAKE -> "a voice turn started by the glasses' wake word"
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
    fun skipReason(s: Step, connected: Boolean, geminiVoiceReady: Boolean, claudeKey: Boolean, anyKey: Boolean = true, geminiKey: Boolean = true): String? = when {
        s.glasses && !connected -> "the glasses aren't connected"
        // 4.5.0: P5 talks over the glasses' mic in voice chat, which only Gemini writes down.
        s.auto == Auto.BARGE_IN && !geminiKey -> "not set up (no Gemini key: interrupting needs the glasses' mic)"
        s.auto == Auto.SETUP_ONLY && !geminiVoiceReady -> "not set up (Gemini's voice is off or refused for billing)"
        s.auto == Auto.CLAUDE_LINK && !claudeKey -> "not set up (no Claude key)"
        s.auto == Auto.KEYS && !anyKey -> "not set up (no AI key saved)"
        else -> null
    }

    /** Whether a skip of [s] counts toward leaving the pass (a missing setup only, never a missing connection). */
    fun setupSkip(s: Step, reason: String?): Boolean = (s.auto == Auto.SETUP_ONLY || s.setup != null || s.auto == Auto.KEYS || s.auto == Auto.BARGE_IN) &&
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
        // 4.5.0: a verdict nobody measured says so (the report shows which steps were only marked by hand).
        val how = when {
            r.auto -> " (measured)"
            r.verdict != Verdict.SKIPPED && r.note?.contains("by you") != true -> " (marked by hand)"
            else -> ""
        }
        return "$tag ${r.id} ${step?.title ?: ""}" + (r.note?.let { ": $it" } ?: "") + how
    }

    fun summary(results: List<Result>): String {
        val n = results.groupingBy { it.verdict }.eachCount()
        return "${n[Verdict.PASS] ?: 0} PASS, ${n[Verdict.FAIL] ?: 0} FAIL, ${n[Verdict.SKIPPED] ?: 0} SKIPPED"
    }

    /** What to fix first: every FAIL, in step order (it moves to the top of the plan's §0.1). */
    fun fixFirst(results: List<Result>): List<String> = results.filter { it.verdict == Verdict.FAIL }.map { line(it).removePrefix("FAIL    ").trim() }

    // ---------------- reading the evidence from the connection log ----------------

    /**
     * P3: the voice button ran once (and not twice within a second). Null: nothing seen yet.
     * 4.5.0: FAIL when the presses started more voice turns than there were presses (a double start).
     */
    fun voiceButton(lines: List<String>): Result? {
        val presses = lines.count { "Gesture: Glasses voice button" in it }
        val dropped = lines.count { "dropped (the same press as the glasses' voice button" in it }
        if (presses == 0) return null
        val turns = lines.count { "Voice: mics to try" in it }
        if (turns > presses) return Result("P3", Verdict.FAIL, "$presses press(es) started $turns voice turns (one press must start one)", auto = true)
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
        val phone = lines.any { "Voice mic: phone" in it || "Voice mic: the phone's mic" in it || "phone mic (the phone's speech recognizer)" in it }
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

    /**
     * W1 (4.8.0): the wake word started a voice turn ([WakeWord.LOG_TURN], or `5760 = 1` running the voice button's
     * action), then "Voice: mics to try". [seen]: the frames the wake test kept; [switchState]: the switch as read.
     * Null while still waiting; when [final], a FAIL that lists every frame seen so the next fix can map them.
     */
    fun wakeTest(lines: List<String>, seen: List<String>, switchState: Boolean?, final: Boolean = false): Result? {
        val sw = "the switch reads " + WakeWord.label(switchState)
        val frames = if (seen.isEmpty()) "no C1xx, 5760, 1F, 2B or other frame came from the glasses"
            else "frames seen: " + seen.joinToString("; ")
        val at = lines.indexOfFirst { WakeWord.LOG_TURN in it || WakeWord.LOG_MIC_STATE in it }
        if (at >= 0 && lines.drop(at).any { "Voice: mics to try" in it }) {
            val how = if (WakeWord.LOG_TURN in lines[at]) "from " + lines[at].substringAfter(WakeWord.LOG_TURN).trim()
                else "from 5760 = 1 (the voice button's path; a press of the voice button looks the same)"
            return Result("W1", Verdict.PASS, "a voice turn started $how; $sw; $frames", auto = true)
        }
        if (!final) return null
        val held = lines.lastOrNull { "Wake word:" in it && ("nothing started" in it || "ignored" in it || "no voice turn" in it) }
            ?.substringAfter("Wake word: ")
        val why = when {
            held != null -> "a wake event came but no turn started ($held)"
            at >= 0 -> "a wake event came but no voice turn followed"
            else -> "no voice turn from the glasses in ${WakeWord.TEST_MS / 1000} s"
        }
        val off = if (switchState == false) " (turn it on in Settings › Glasses, then run W1 again)" else ""
        return Result("W1", Verdict.FAIL, "$why; $sw$off; $frames", auto = true)
    }

    /** P4: the rear button arrived. */
    fun rearButton(lines: List<String>): Boolean = lines.any { "Gesture: Rear button" in it }

    // ---- 4.5.0: the steps that were marked by hand, now measured (FEATURE-AUDIT F69). [final]: the wait is over. ----

    /** A line from the log as written ("12:00:05  text"): its time of day in seconds, or null. */
    fun secondsOf(line: String): Int? = Regex("^(\\d\\d):(\\d\\d):(\\d\\d)").find(line)?.let { m ->
        m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt()
    }

    /** P1: the link really dropped while the step ran ("Link lost: …", or the drop recovery waiting for the glasses). */
    fun dropSeen(lines: List<String>): Boolean = lines.any { "Link lost" in it || "Waiting for the glasses to come back" in it }

    /**
     * P1 (4.5.0): a reconnect counts only after a real drop ([dropped]); 4.4.1 passed when the link never dropped,
     * which tested nothing. [dropToReadyMs]: how long the link was down; [limitMs]: Fine-tuning › Logging.
     */
    fun reconnect(msAfterReturn: Long?, dropped: Boolean, dropToReadyMs: Long? = null, limitMs: Long = RECONNECT_MS): Result {
        if (!dropped) return Result("P1", Verdict.FAIL, "the link never dropped, so the reconnect wasn't tested (fold the glasses until they switch off)", auto = true)
        val r = reconnect(msAfterReturn, limitMs)
        return if (dropToReadyMs == null || r.verdict != Verdict.PASS) r
        else r.copy(note = r.note + String.format(Locale.US, "; the link was down %.1f s", dropToReadyMs / 1000.0))
    }

    /** H1: hold to talk joined the parts across a pause. */
    fun holdToTalk(lines: List<String>, final: Boolean = false): Result? {
        val parts = lines.mapNotNull { Regex("hold to talk: (\\d+) part").find(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull()
        return when {
            parts != null && parts >= 2 -> Result("H1", Verdict.PASS, "$parts parts joined into one question", auto = true)
            !final -> null
            parts == 1 -> Result("H1", Verdict.FAIL, "heard as one part: no pause was kept (pause for 2 s between the halves)", auto = true)
            else -> null
        }
    }

    /** P4 (4.5.0): the first press stopped the speech at once and a press repeated the answer; no press started a voice turn. */
    fun rearRepeat(lines: List<String>, final: Boolean = false): Result? {
        val firstRear = lines.indexOfFirst { "Gesture: Rear button" in it || "Rear button: " in it }
        if (firstRear >= 0 && lines.drop(firstRear).any { "Voice: mics to try" in it })
            return Result("P4", Verdict.FAIL, "a rear button press started a voice turn instead of stopping or repeating", auto = true)
        val stop = lines.firstOrNull { "Rear button: stopped the answer" in it }
        val repeated = lines.any { "Rear button: repeated the answer" in it }
        if (stop != null && "(still speaking)" in stop) return Result("P4", Verdict.FAIL, "the press didn't stop the speech (it went on speaking)", auto = true)
        if (stop != null && repeated) return Result("P4", Verdict.PASS, "the speech stopped at once and the answer was said again", auto = true)
        if (!final) return null
        return when {
            stop != null -> Result("P4", Verdict.FAIL, "the speech stopped, but no press repeated the answer", auto = true)
            repeated -> Result("P4", Verdict.FAIL, "the answer was repeated, but no press stopped the speech", auto = true)
            firstRear >= 0 -> Result("P4", Verdict.FAIL, "the rear button arrived but neither stopped nor repeated (check its action in Settings › Keys)", auto = true)
            else -> null
        }
    }

    /** P5 (4.5.0): a reply was interrupted by your voice, and your words after it were heard. */
    fun bargeIn(lines: List<String>, final: Boolean = false): Result? {
        val i = lines.indexOfFirst { "reply interrupted by your voice" in it }
        if (i < 0) return null
        val heard = lines.drop(i + 1).firstOrNull { "Voice: Gemini wrote down" in it || "Voice: command " in it || AI_LINE.containsMatchIn(it) }
        return when {
            heard != null -> Result("P5", Verdict.PASS, "the reply stopped when you spoke, and your words were heard" +
                (heard.substringAfterLast(": ", "").takeIf { "wrote down" in heard && it.isNotBlank() }?.let { " (\"${it.take(60)}\")" } ?: ""), auto = true)
            final -> Result("P5", Verdict.FAIL, "the reply stopped, but your words after it weren't heard", auto = true)
            else -> null
        }
    }

    private fun answeredLine(l: String): Boolean = AI_LINE.find(l)?.groupValues?.get(3)?.startsWith("failed") == false

    /** P6 (4.5.0): two photo answers, one from a glasses photo and one from the live picture. */
    fun photoLook(lines: List<String>, final: Boolean = false): Result? {
        val photo = lines.filter { "(a photo question" in it && AI_LINE.containsMatchIn(it) }
        photo.firstOrNull { !answeredLine(it) }?.let { return Result("P6", Verdict.FAIL, "a photo question failed: " + it.substringAfter(") failed: ").substringBefore(" in "), auto = true) }
        val glasses = photo.firstOrNull { "photo: glasses" in it }
        val live = photo.firstOrNull { "photo: live frame" in it }
        fun ms(l: String) = AI_LINE.find(l)?.groupValues?.get(5) ?: "?"
        val look = lines.count { "Look with me" in it }
        val extra = if (look > 0) "; look with me logged $look line(s)" else ""
        return when {
            glasses != null && live != null -> Result("P6", Verdict.PASS, "a glasses photo answered in ${ms(glasses)} ms, the live picture in ${ms(live)} ms$extra", auto = true)
            !final -> null
            glasses != null -> Result("P6", Verdict.FAIL, "the glasses photo answered, but no answer used the live picture (was live view open?)", auto = true)
            live != null -> Result("P6", Verdict.FAIL, "the live picture answered, but no answer used a glasses photo", auto = true)
            else -> null
        }
    }

    /** P7 (4.5.0): a photo answer, a translation and a web answer; [webReady]: Google Search can answer (Gemini key, setting on). */
    fun photoAsk(lines: List<String>, webReady: Boolean, final: Boolean = false): Result? {
        val ai = lines.filter { AI_LINE.containsMatchIn(it) }
        ai.firstOrNull { !answeredLine(it) }?.let { return Result("P7", Verdict.FAIL, "an answer failed: " + it.substringAfter(") failed: ").substringBefore(" in "), auto = true) }
        val photo = ai.any { "photo: gallery" in it }
        val translation = ai.any { "(a translation into" in it }
        val web = if (webReady) ai.any { "with Google Search" in it } else ai.any { "(a photo question" !in it && "(a translation into" !in it }
        val missing = listOfNotNull("the photo".takeIf { !photo }, "the translation".takeIf { !translation },
            (if (webReady) "the web answer (with Google Search)" else "the third answer").takeIf { !web })
        return when {
            missing.isEmpty() -> Result("P7", Verdict.PASS, "the photo, the translation and " + if (webReady) "a web answer with Google Search" else "the third question (no Google Search: no Gemini key or the setting is off)", auto = true)
            final && missing.size < 3 -> Result("P7", Verdict.FAIL, "no answer for " + missing.joinToString(" or "), auto = true)
            else -> null
        }
    }

    /** P8: how many photos were saved. */
    fun photosSaved(lines: List<String>): Int = lines.count { it.contains("Saved photo") || it.contains("Photo saved") }

    /**
     * P8 (4.5.0): two photos, the self-timer's saved after its seconds, and live view back within [LIVE_BACK_MS] of the
     * photo taken in it ([liveBackMs]: null when live view wasn't open; -1 when it never came back).
     */
    fun photos(lines: List<String>, liveBackMs: Long?, final: Boolean = false): Result? {
        val saved = photosSaved(lines)
        val timerAt = lines.indexOfLast { it.contains("Self-timer: ") && Regex("Self-timer: \\d+ s").containsMatchIn(it) }
        val secs = if (timerAt >= 0) Regex("Self-timer: (\\d+) s").find(lines[timerAt])!!.groupValues[1].toInt() else 0
        val timerPhoto = if (timerAt >= 0) lines.drop(timerAt + 1).firstOrNull { "Saved photo" in it } else null
        val waited = if (timerPhoto != null) secondsOf(timerPhoto)?.let { b -> secondsOf(lines[timerAt])?.let { a -> (b - a + 86_400) % 86_400 } } else null
        val notes = buildList {
            add("$saved photos saved")
            lines.count { "Photo: from the glasses' photo button" in it }.takeIf { it > 0 }?.let { add("$it from the photo button") }
            lines.count { "Photo: from the Quick Settings tile" in it }.takeIf { it > 0 }?.let { add("$it from the Quick Settings tile") }
            lines.count { "Photo enhanced:" in it }.takeIf { it > 0 }?.let { add("$it enhanced copies") }
            if (waited != null) add("the timer photo $waited s after the $secs s timer")
            when { liveBackMs == null -> add("live view wasn't open"); liveBackMs >= 0 -> add("live view back after ${liveBackMs / 100 / 10.0} s") }
        }.joinToString(", ")
        val timerOk = waited != null && waited >= secs - 1
        val liveOk = liveBackMs == null || liveBackMs in 0..LIVE_BACK_MS
        if (saved >= 2 && timerOk && liveOk && liveBackMs != null) return Result("P8", Verdict.PASS, notes, auto = true)
        if (waited != null && !timerOk) return Result("P8", Verdict.FAIL, "the timer photo came too early: $notes", auto = true)
        if (liveBackMs != null && liveBackMs > LIVE_BACK_MS) return Result("P8", Verdict.FAIL, "live view came back too late: $notes", auto = true)
        if (!final) return null
        return Result("P8", Verdict.FAIL, when {
            saved < 2 -> "only $notes"
            timerAt < 0 -> "no self-timer seen: $notes"
            timerPhoto == null -> "the timer photo wasn't saved: $notes"
            liveBackMs == null -> "take the first photo in live view: $notes"
            else -> "live view never came back after the photo: $notes"
        }, auto = true)
    }

    /** P8: live view must be back this soon after a photo taken in it. */
    const val LIVE_BACK_MS = 5_000L

    /** P10 (4.5.0): what else P10 waits for after the rate: a Sharp shot (4.6.0), and a burst photo when [burstOn]. */
    fun liveExtrasMissing(lines: List<String>, burstOn: Boolean): List<String> = listOfNotNull(
        "a Sharp shot".takeIf { sharpShotMs(lines) == null },
        "a burst photo".takeIf { burstOn && lines.none { "Burst photo saved" in it } })

    /** 4.6.0: how long the last Sharp shot took ("Sharp shot saved: 640×480 from 12 × 320×240 in 1840 ms, …"), or null. */
    fun sharpShotMs(lines: List<String>): Long? = lines.lastOrNull { "Sharp shot saved" in it }
        ?.let { Regex(" in (\\d+) ms").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    /** 4.6.0: a Sharp shot must be saved within this (the target was 2.5 s on the phone). */
    const val SHARP_SHOT_MS = 3_000L

    /** P10 (4.5.0): the rate's verdict with the time to the first picture, then the Sharp shot (and its time) and burst. */
    fun liveStep(fps: Result, firstMs: Long?, lines: List<String>, burstOn: Boolean, final: Boolean = false): Result? {
        val first = firstMs?.let { String.format(Locale.US, "; first picture after %.1f s", it / 1000.0) } ?: ""
        if (fps.verdict != Verdict.PASS) return fps.copy(note = fps.note + first)
        val missing = liveExtrasMissing(lines, burstOn)
        val shot = sharpShotMs(lines)?.let { String.format(Locale.US, "; Sharp shot in %.1f s", it / 1000.0) } ?: ""
        return when {
            missing.isEmpty() && sharpShotMs(lines)!! > SHARP_SHOT_MS ->
                Result("P10", Verdict.FAIL, fps.note + first + shot + String.format(Locale.US, " (over %.0f s)", SHARP_SHOT_MS / 1000.0), auto = true)
            missing.isEmpty() -> fps.copy(note = fps.note + first + shot + if (burstOn) "; burst saved" else "")
            final -> Result("P10", Verdict.FAIL, fps.note + first + shot + "; no " + missing.joinToString(" or ") + " saved", auto = true)
            else -> null
        }
    }

    /** The commands that ran, by id, with what they said ("Voice: command util.torch said: …"). */
    fun commandsSaid(lines: List<String>): Map<String, String> = lines.mapNotNull { l ->
        Regex("Voice: command ([a-z]+\\.[a-z_]+) said: (.*)$").find(l)?.let { it.groupValues[1] to it.groupValues[2] }
    }.toMap()

    /** P12 (4.5.0): the flashlight, timer and volume commands each ran. */
    fun phoneCommands(lines: List<String>, final: Boolean = false): Result? {
        val said = commandsSaid(lines)
        val want = linkedMapOf("util.torch" to "the flashlight", "util.timer" to "the timer", "util.volume" to "the volume")
        val missing = want.filterKeys { it !in said }.values
        return when {
            missing.isEmpty() -> Result("P12", Verdict.PASS, want.keys.joinToString("; ") { "${want[it]}: ${said[it]}" }, auto = true)
            final && missing.size < 3 -> Result("P12", Verdict.FAIL, "no command for " + missing.joinToString(" or "), auto = true)
            else -> null
        }
    }

    /** P13 (4.5.0): the note was saved and came back with 412; the parking spot was saved and found. */
    fun memoryPlaces(lines: List<String>, final: Boolean = false): Result? {
        val said = commandsSaid(lines)
        said["mem.ask"]?.let { if ("412" !in it) return Result("P13", Verdict.FAIL, "the room number came back without 412: $it", auto = true) }
        val missing = listOfNotNull("remember".takeIf { "mem.save" !in said }, "what's my room number".takeIf { "mem.ask" !in said },
            "I parked here".takeIf { "park.save" !in said }, "where did I park".takeIf { "park.find" !in said })
        return when {
            missing.isEmpty() -> Result("P13", Verdict.PASS, "412 came back; parking: ${said["park.find"]}", auto = true)
            final && missing.size < 4 -> Result("P13", Verdict.FAIL, "no answer for: " + missing.joinToString(", "), auto = true)
            else -> null
        }
    }

    /** P14 (4.5.0): an inspection log entry with its photo, and at least one face blurred before a picture was sent. */
    fun logAndBlur(lines: List<String>, final: Boolean = false): Result? {
        val add = lines.indexOfFirst { "Voice: command log.add said" in it }
        val photo = add >= 0 && lines.drop(add).any { "Saved photo" in it }
        val faces = lines.mapNotNull { Regex("Blur: (\\d+) face").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val blurred = faces.any { it > 0 }
        return when {
            photo && blurred -> Result("P14", Verdict.PASS, "log entry saved with its photo; ${faces.max()} face(s) blurred before sending", auto = true)
            !final -> null
            add < 0 && faces.isEmpty() -> null
            add < 0 -> Result("P14", Verdict.FAIL, "no inspection log entry was added", auto = true)
            !photo -> Result("P14", Verdict.FAIL, "the log entry was added but no photo was saved with it", auto = true)
            faces.isEmpty() -> Result("P14", Verdict.FAIL, "the log entry is saved, but no picture was sent with blur on (is Blur faces on?)", auto = true)
            else -> Result("P14", Verdict.FAIL, "the log entry is saved, but no face was found to blur", auto = true)
        }
    }

    /** P16 (4.5.0): the test alert posted, and the app lock asked and unlocked. Recents' blank card stays a hand check. */
    fun lockAlert(lines: List<String>, final: Boolean = false): Result? {
        if (lines.any { "Low battery alert: couldn't be posted" in it }) return Result("P16", Verdict.FAIL, "the test alert couldn't be posted (notifications are off for the app)", auto = true)
        val alert = lines.any { "Low battery alert: posted (test)" in it }
        val asked = lines.any { "App lock: asked" in it }
        val unlocked = lines.any { "App lock: unlocked" in it }
        return when {
            alert && asked && unlocked -> Result("P16", Verdict.PASS, "the test alert posted; the lock asked and unlocked (Recents' blank card: check it by hand)", auto = true)
            !final -> null
            !alert -> Result("P16", Verdict.FAIL, "the test alert didn't post", auto = true)
            !asked -> Result("P16", Verdict.FAIL, "the app lock never asked (is Lock the app on?)", auto = true)
            else -> Result("P16", Verdict.FAIL, "the app lock asked but didn't unlock", auto = true)
        }
    }

    /** P9 / P11: saved clips and memos. */
    fun clipsSaved(lines: List<String>): Int = lines.count { LOG_CLIP in it || LOG_RECORDING in it }

    fun memoSaved(lines: List<String>): Boolean = lines.any { LOG_MEMO in it }

    /** P15: the find tone played (or was stopped by a tap: found). */
    fun tonePlayed(lines: List<String>): Boolean = lines.any { LOG_TONE in it || LOG_FOUND in it }

    /** P15 (4.5.0): the tone's own line, written after it started (it carries the volume), or what went wrong. */
    fun tone(lines: List<String>): Result? {
        lines.firstOrNull { "Find my glasses: the tone couldn't" in it }?.let {
            return Result("P15", Verdict.FAIL, it.substringAfter("Find my glasses: "), auto = true)
        }
        val l = lines.firstOrNull { LOG_TONE in it } ?: lines.firstOrNull { LOG_FOUND in it } ?: return null
        val how = l.substringAfter(LOG_TONE, "").trim().trimStart(',', ';', '(').trimEnd(')').trim()
        return Result("P15", Verdict.PASS, "the tone played" + (if (how.isNotEmpty()) " ($how)" else "") + "; did you hear it?", auto = true)
    }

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

    /**
     * How live sharpening really ran during P10: [wanted] the setting (Fine-tuning "Sharpen live view"), [sdk] Android's
     * API level (the bicubic stretch needs 13+), [running] on the screen.
     */
    fun sharpenNote(wanted: Boolean, sdk: Int, running: Boolean): String = when {
        !wanted -> "with sharpen off"
        !running -> "with sharpen turned off by live view (too slow with it)"
        sdk < 33 -> "with sharpen on (plain stretch: Android 12 and below)"
        else -> "with sharpen on"
    }

    /** P10: the window waits this long for the first shown picture, then counts for [LIVE_WINDOW_MS]. */
    const val LIVE_FIRST_MS = 15_000L
    const val LIVE_WINDOW_MS = 10_000L

    /** P1: reconnected within [RECONNECT_MS] of coming back. */
    const val RECONNECT_MS = 10_000L

    fun reconnect(msAfterReturn: Long?, limitMs: Long = RECONNECT_MS): Result = when {
        msAfterReturn == null -> Result("P1", Verdict.FAIL, "not connected again within ${limitMs / 1000} s of coming back", auto = true)
        msAfterReturn <= limitMs -> Result("P1", Verdict.PASS, "connected ${msAfterReturn / 1000.0} s after coming back", auto = true)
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
    /** 4.5.0: H1 turns hold to talk on for its step; this is what to put back. */
    private var holdBefore: Boolean? = null
    /** 4.5.0: Fine-tuning › Logging: how long a measured step waits. */
    private fun waitMs(a: DeviceCheck.Auto) = DeviceCheck.waitMs(a, Tuning.ms(Knob.G4))

    private fun now() = SystemClock.elapsedRealtime()

    private fun restoreHold() { holdBefore?.let { prefs.holdToTalk = it }; holdBefore = null }

    /** 4.8.0: W1's wake test is running. */
    private var wakeOn = false
    private fun stopWake() { if (wakeOn) { wakeOn = false; g.stopWakeTest() } }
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
        a.assistant.forcedRoute = null
        restoreHold()
        stopWake()
        index++
        val s = current ?: run { finish(); return }
        logMark = g.logCount
        val reason = DeviceCheck.skipReason(s, connected(), geminiVoiceReady(), prefs.aiKey(AiProvider.CLAUDE) != null,
            prefs.aiKey(AiProvider.CLAUDE) != null || prefs.aiKey(AiProvider.GEMINI) != null, prefs.aiKey(AiProvider.GEMINI) != null)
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
            DeviceCheck.Auto.RECONNECT -> { leftAt = 0L; backAt = 0L; downAt = 0L; upAt = 0L; watchReconnect(token, since) }
            DeviceCheck.Auto.VOICE_ROUTES -> voiceRoutes(token)
            DeviceCheck.Auto.LIVE_FPS -> liveFps(token)
            DeviceCheck.Auto.KEYS -> keys(token)
            DeviceCheck.Auto.CLAUDE_LINK -> suggest(DeviceCheck.claudeLink(keyChecks, prefs.aiKey(AiProvider.CLAUDE) != null, voiceLines, expectClaude()))
            // 4.5.0: V1 runs on the glasses' mic first when it can (that is the mode Rick uses), and says which mic it used.
            DeviceCheck.Auto.VOICE_CHAT -> {
                val forced = if (connected() && prefs.aiKey(AiProvider.GEMINI) != null) MicRoute.GLASSES_SPP else null
                a.withMic { a.assistant.startVoiceChat(forced) }
                main.postDelayed({ if (token == stepToken) { notes += "Voice chat on the " + (a.assistant.voiceChatRoute?.label ?: "phone mic"); changed() } }, 3_000)
                poll(s, token, since)
            }
            // 4.8.0: W1 reads the switch (C10A only; the app never changes it here) and listens 20 s.
            DeviceCheck.Auto.WAKE -> {
                wakeOn = true
                // Only what happens from now counts (not a wake during the spoken intro).
                logMark = g.logCount
                g.startWakeTest(DeviceCheck.waitMs(s.auto))
                notes += "Listening ${WakeWord.TEST_MS / 1000} s. Say: ${WakeWord.PHRASE_GUESS} (a guess). If nothing happens, use the phrase on " +
                    "LensMoo's Voice Wake-up screen or in the manual, then run the check again."
                changed()
                g.readWakeWord { v -> if (token == stepToken) { notes += "Wake word on the glasses: " + WakeWord.label(v); changed() } }
                poll(s, token, since)
            }
            DeviceCheck.Auto.HOLD -> { holdBefore = prefs.holdToTalk; prefs.holdToTalk = true; notes += "Hold to talk is on for this step."; changed(); poll(s, token, since) }
            DeviceCheck.Auto.REAR_BUTTON -> { a.assistant.sayAsAnswer(DeviceCheck.LONG_PASSAGE); poll(s, token, since) }
            DeviceCheck.Auto.BARGE_IN -> bargeIn(s, token, since)
            DeviceCheck.Auto.LOCK_ALERT -> {
                val ok = GlassesEvents.testLowBatteryAlert()
                notes += if (ok) "Posted a test low-battery alert." else "The test alert couldn't be posted."
                changed(); poll(s, token, since)
            }
            DeviceCheck.Auto.PHOTOS -> { liveSeen = false; photoAt = 0L; photoPics = 0L; liveBackMs = null; poll(s, token, since) }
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
        val limit = waitMs(s.auto)
        val final = limit > 0 && now() - since >= limit
        if (s.auto == DeviceCheck.Auto.PHOTOS) trackLiveBack(lines)
        val found: DeviceCheck.Result? = verdict(s, lines, false) ?: if (final) verdict(s, lines, true) else null
        if (found != null && suggested == null) {
            if (s.auto == DeviceCheck.Auto.VOICE_CHAT || s.auto == DeviceCheck.Auto.VOICE_ASSISTANT) voiceLines += lines
            if (s.auto == DeviceCheck.Auto.VOICE_CHAT) a.assistant.endVoiceChat("the Device check step is done")
            suggest(found)
        }
        // 4.4.1: nothing measured in time: a FAIL that says what it looked for (Rick can still mark it otherwise).
        if (suggested == null && final) {
            if (s.auto == DeviceCheck.Auto.VOICE_CHAT) { voiceLines += lines; a.assistant.endVoiceChat("the Device check step timed out") }
            suggest(DeviceCheck.timedOut(s.id, s.auto, limit))
        }
        if (suggested != null) return
        main.postDelayed({ poll(s, token, since) }, 500)
    }

    /** The step's verdict from its log lines; [final]: the wait is over, so a partial result becomes a FAIL. */
    private fun verdict(s: DeviceCheck.Step, lines: List<String>, final: Boolean): DeviceCheck.Result? = when (s.auto) {
        DeviceCheck.Auto.VOICE_BUTTON -> DeviceCheck.voiceButton(lines)
        DeviceCheck.Auto.REAR_BUTTON -> DeviceCheck.rearRepeat(lines, final)
        DeviceCheck.Auto.BARGE_IN -> DeviceCheck.bargeIn(lines, final)
        DeviceCheck.Auto.PHOTOS -> DeviceCheck.photos(lines, liveBackMs, final)
        DeviceCheck.Auto.CLIPS -> DeviceCheck.clipsSaved(lines).takeIf { it >= 2 }?.let { DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "$it clips saved", auto = true) }
        DeviceCheck.Auto.MEMO -> if (DeviceCheck.memoSaved(lines)) DeviceCheck.Result(s.id, DeviceCheck.Verdict.PASS, "a memo was saved", auto = true) else null
        DeviceCheck.Auto.TONE -> DeviceCheck.tone(lines)
        DeviceCheck.Auto.VOICE_CHAT -> DeviceCheck.voiceChat(lines, expectClaude())?.let { r ->
            a.assistant.voiceChatRoute?.let { r.copy(note = r.note + "; voice chat on the ${it.label}") } ?: r
        }
        DeviceCheck.Auto.VOICE_ASSISTANT -> DeviceCheck.voiceAssistant(lines, expectClaude())
        DeviceCheck.Auto.HOLD -> DeviceCheck.holdToTalk(lines, final)
        DeviceCheck.Auto.PHOTO_LOOK -> DeviceCheck.photoLook(lines, final)
        DeviceCheck.Auto.PHOTO_ASK -> DeviceCheck.photoAsk(lines, prefs.webAnswers && prefs.aiKey(AiProvider.GEMINI) != null, final)
        DeviceCheck.Auto.PHONE_CMDS -> DeviceCheck.phoneCommands(lines, final)
        DeviceCheck.Auto.MEMORY_PLACES -> DeviceCheck.memoryPlaces(lines, final)
        DeviceCheck.Auto.LOG_BLUR -> DeviceCheck.logAndBlur(lines, final)
        DeviceCheck.Auto.LOCK_ALERT -> DeviceCheck.lockAlert(lines, final)
        DeviceCheck.Auto.WAKE -> DeviceCheck.wakeTest(lines, g.wake.seen(), g.wakeWordState, final)
        else -> null
    }

    // ---- P8: live view back after a photo taken in it ----
    private var liveSeen = false
    private var photoAt = 0L
    private var liveBackMs: Long? = null

    private var photoPics = 0L

    private fun trackLiveBack(lines: List<String>) {
        val pics = a.liveShown()?.first
        if (pics != null && photoAt == 0L) liveSeen = true
        if (liveSeen && photoAt == 0L && DeviceCheck.photosSaved(lines) > 0) { photoAt = now(); photoPics = pics ?: 0L; liveBackMs = -1 }
        // The photo pauses live view; it counts as back once new pictures show again (never back stays -1).
        if (photoAt > 0 && liveBackMs == -1L && pics != null && pics > photoPics + 3) liveBackMs = now() - photoAt
    }

    // ---- P5: voice chat on the glasses' mic, a long reply, and Rick talks over it ----
    private fun bargeIn(s: DeviceCheck.Step, token: Int, since: Long) {
        if (!prefs.voiceBargeIn) { suggest(DeviceCheck.Result("P5", DeviceCheck.Verdict.SKIPPED, "Interrupt by voice is off in Settings")); return }
        a.withMic { a.assistant.startVoiceChat(MicRoute.GLASSES_SPP) }
        waitFor(15_000, { a.assistant.voiceChatOn && a.assistant.phase == Assistant.Phase.LISTENING }) {
            if (token != stepToken) return@waitFor
            notes += "Voice chat on the " + (a.assistant.voiceChatRoute?.label ?: "?") + "; reading a long reply now. Talk over it."
            changed()
            a.assistant.sayAsAnswer(DeviceCheck.LONG_PASSAGE)
            poll(s, token, since)
        }
    }

    // ---- P1: back on screen, connected again within 10 s ----
    private var leftAt = 0L
    private var backAt = 0L

    /** The screen showing the check came back (unlock): P1 measures from here. */
    fun resumed() { backAt = now() }

    /** The screen showing the check went away (lock). */
    fun paused() { leftAt = now() }

    private var downAt = 0L
    private var upAt = 0L

    /** 4.5.0: P1 needs a real drop (4.4.1 passed when the link never dropped) and says how long it was down. */
    private fun watchReconnect(token: Int, since: Long) {
        if (token != stepToken) return
        val ready = g.state == XkGlasses.State.READY
        if (!ready && downAt == 0L) downAt = now()
        if (ready && downAt > 0 && upAt == 0L) upAt = now()
        val back = backAt
        val limit = Tuning.ms(Knob.G6)
        val dropped = downAt > 0 || DeviceCheck.dropSeen(stepLines())
        val down = if (downAt > 0 && upAt > downAt) upAt - downAt else null
        if (leftAt > 0 && back > leftAt) {
            if (ready) { suggest(DeviceCheck.reconnect((maxOf(upAt, back) - back).coerceAtLeast(0), dropped, down, limit)); return }
            if (now() - back > limit) { suggest(DeviceCheck.reconnect(null, dropped, null, limit)); return }
        } else if (now() - since >= waitMs(DeviceCheck.Auto.RECONNECT)) {
            suggest(DeviceCheck.timedOut("P1", DeviceCheck.Auto.RECONNECT, waitMs(DeviceCheck.Auto.RECONNECT))); return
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
            val checks = runCatching { KeyTestRun.run(prefs, { line -> main.post { g.addLog(line) } }, VoiceClips.lastOgg(a.context)) }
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
            // 4.5.0: the call-audio mic is tried too when Fine-tuning › Voice › Glasses' mic chooses it (experimental).
            if (connected() && prefs.aiKey(AiProvider.GEMINI) != null && Tuning.now[Knob.V21] == 1) add(MicRoute.GLASSES_SCO)
        }
        val tries = ArrayList<DeviceCheck.VoiceTry>()
        // 4.5.0 (F26): a failed glasses try is tried once more with the voice chain off; both results are in the line.
        var retried = false
        val chainWas = prefs.voiceChain
        fun one(i: Int) {
            if (token != stepToken) { prefs.voiceChain = chainWas; return }
            val r = mics.getOrNull(i) ?: run { prefs.voiceChain = chainWas; suggest(DeviceCheck.voiceRoutes(tries)); return }
            notes += "Try ${i + 1} of ${mics.size}: the ${r.label}" + if (retried && r == MicRoute.GLASSES_SPP) " (voice chain off)" else ""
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
                    // 4.5.0: the glasses' data-link try counts only when Gemini wrote down its audio (not the phone's fallback).
                    val stt = if (r == MicRoute.GLASSES_SPP) DeviceCheck.sttOutcome(lines) else null
                    val wrote = r != MicRoute.GLASSES_SPP || lines.any { "Voice: Gemini wrote down" in it }
                    val note = (if (!failed) (stage?.let { VoiceStamps.endToAudio(it)?.let { ms -> "answered, end of speech → first audio $ms ms" } } ?: "answered") +
                        (used?.let { " on the $it" } ?: "")
                    else (a.assistant.lastVoiceError ?: "no answer") + (used?.let { " (used the $it)" } ?: "")) + (stt?.let { "; $it" } ?: "") +
                        if (retried && r == MicRoute.GLASSES_SPP) " (voice chain off)" else ""
                    val heard = !failed && used == r.label && wrote
                    val label = if (retried && r == MicRoute.GLASSES_SPP) "${r.label}, voice chain off" else r.label
                    tries += DeviceCheck.VoiceTry(label, heard, note)
                    notes += "$label: $note"
                    changed()
                    if (!heard && r == MicRoute.GLASSES_SPP && !retried && chainWas) {
                        retried = true
                        prefs.voiceChain = false
                        main.postDelayed({ one(i) }, 1_000)
                    } else {
                        if (r == MicRoute.GLASSES_SPP) prefs.voiceChain = chainWas
                        main.postDelayed({ one(i + 1) }, 1_000)
                    }
                }
            }
        }
        one(0)
    }

    // ---- P10: live view's rate as the screen shows it, with the experiments on ----
    private fun liveFps(token: Int) {
        if (!connected()) { suggest(DeviceCheck.Result("P10", DeviceCheck.Verdict.SKIPPED, "the glasses aren't connected")); return }
        val wanted = Tuning.on(Knob.L13)
        // 4.5.0: Fine-tuning › Logging sets the pass rate and the window; the time to the first picture is reported.
        val window = Tuning.ms(Knob.G5W)
        val minFps = Tuning.now[Knob.G5].toDouble()
        val burst = prefs.experiment(Experiment.BURST_PHOTO)
        val mark0 = g.logCount
        notes += "Opening live view; measuring ${window / 1000} seconds from the first picture shown…"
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
                    else if (now() - t0 > DeviceCheck.LIVE_FIRST_MS) { suggest(DeviceCheck.liveFps(0.0, DeviceCheck.sharpenNote(wanted, Build.VERSION.SDK_INT, false), minFps)); return }
                } else if (now() - w0 >= window) {
                    val fps = if (shown == null) 0.0 else (n - p0) * 1000.0 / (now() - w0).coerceAtLeast(1)
                    val rate = DeviceCheck.liveFps(fps, DeviceCheck.sharpenNote(wanted, Build.VERSION.SDK_INT, shown?.second == true), minFps)
                    val first = w0 - t0
                    notes += "Measured: " + DeviceCheck.line(rate) + "; now hold still and press Sharp shot" + if (burst) ", then take a burst photo." else "."
                    changed()
                    liveExtras(token, rate, first, mark0, burst, now())
                    return
                }
                main.postDelayed(this, 250)
            }
        }
        main.postDelayed(tick, 250)
    }

    /** 4.5.0: after the rate, P10 waits for the Sharp shot (and the burst photo when that experiment is on). */
    private fun liveExtras(token: Int, rate: DeviceCheck.Result, firstMs: Long, mark0: Long, burst: Boolean, since: Long) {
        if (token != stepToken) return
        val lines = g.logSince(mark0)
        val final = now() - since >= Tuning.ms(Knob.G4)
        val r = DeviceCheck.liveStep(rate, firstMs, lines, burst, final)
        if (r != null) { suggest(r); return }
        main.postDelayed({ liveExtras(token, rate, firstMs, mark0, burst, since) }, 500)
    }

    private fun finish() {
        if (finished) return
        finished = true
        stepToken++
        index = steps.size
        a.assistant.forcedRoute = null
        restoreHold()
        stopWake()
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
            // 4.5.0: the Fine-tuning values in effect (only the changed ones), and the voice chain (F26).
            Tuning.line(Tuning.now) + "; voice chain: " + if (prefs.voiceChain) "on" else "off",
        )
        val text = DeviceCheck.report(header, results, timings, DeviceCheck.leftOut(prefs.deviceCheckSkips), g.logLines(Tuning.reportLines()))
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
