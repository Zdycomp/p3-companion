package com.zdycomp.p3companion

import java.util.Locale

/*
 * 4.4.0: voice with both keys. Rick's 4.3.0 glasses log (Dec 6): every Gemini transcription stopped at the app's own
 * 15 s limit (code 408 is the app's, not Google's), the glasses' mic over call audio (SCO) was silent every time, the
 * glasses' mic over the data link worked, and the saved Claude key was never called because one hidden "AI provider"
 * choice (default Gemini) decided everything. This file is the pure part of the fix (JVM-tested):
 *
 * - [AiRoute]: who answers and who transcribes, from the keys that are saved (Claude answers when its key is there,
 *   Gemini writes down the glasses' audio), with Settings › Advanced › "Answers from" as the override.
 * - [VoicePlan]: the mics a voice question or voice chat uses: the glasses' data-link mic, then the phone. Never SCO.
 * - [SttPlan]: Gemini transcription of the glasses' own Ogg Opus within 6 s, else the phone's recognizer that turn.
 * - [ClaudeStream] and [ClaudeEffort]: Claude's streamed answers with tool calls, at low effort for voice.
 * - [KeyTest]: "Test both keys" in AI setup and the Device check.
 */

/** Settings › Advanced › AI › "Answers from". Automatic: Claude when its key is saved, else Gemini. */
enum class AnswersFrom(val label: String) { AUTO("Automatic"), CLAUDE("Claude"), GEMINI("Gemini") }

object AiRoute {
    /**
     * Who answers (text, photos and the app's functions). The override wins only when its key is saved; with one key,
     * that key does everything it can. Null: no key at all.
     */
    fun answers(choice: AnswersFrom, hasGemini: Boolean, hasClaude: Boolean): AiProvider? = when (choice) {
        AnswersFrom.CLAUDE, AnswersFrom.AUTO -> if (hasClaude) AiProvider.CLAUDE else if (hasGemini) AiProvider.GEMINI else null
        AnswersFrom.GEMINI -> if (hasGemini) AiProvider.GEMINI else if (hasClaude) AiProvider.CLAUDE else null
    }

    /** The glasses' own audio is written down by Gemini only (Claude takes no audio); without it the phone's recognizer listens. */
    fun geminiTranscribes(hasGemini: Boolean): Boolean = hasGemini

    /** A question about today goes to Gemini with Google Search when that key is saved and the setting is on, whoever answers otherwise. */
    fun webSearch(hasGemini: Boolean, webOn: Boolean, looksCurrent: Boolean, withPicture: Boolean): Boolean =
        hasGemini && webOn && looksCurrent && !withPicture

    /** The plan in one line, for AI setup, the log and the Device check header. */
    fun line(choice: AnswersFrom, hasGemini: Boolean, hasClaude: Boolean): String {
        val who = answers(choice, hasGemini, hasClaude) ?: return "No AI key saved: only the offline voice commands work."
        val by = if (who == AiProvider.CLAUDE) "Claude" else "Gemini"
        return "$by answers and runs the app's functions" +
            (if (choice != AnswersFrom.AUTO) " (Answers from: ${choice.label})" else "") + "; " +
            (if (hasGemini) "Gemini writes down the glasses' mic" else "the phone's recognizer listens on the phone's mic (no Gemini key)") + "."
    }
}

/** The three things Rick asked to work, each with its own routing test and its own Device check line. */
enum class VoiceItem(val label: String) { VOICE_CHAT("Voice chat"), VOICE_ASSISTANT("Voice assistant"), CLAUDE_LINK("Claude link") }

object VoicePlan {
    /**
     * How long the glasses' data-link mic may take to send its first sound after the tap before the phone's mic is
     * used. The 4.3.0 log: 5750 accepted at once, the first Opus packets 3.5-4.5 s later; so not ~1 s, which would never
     * let the glasses' mic be used. Voice chat keeps the stream warm, so only its first turn waits.
     */
    const val FIRST_SOUND_MS = 6_000L

    /**
     * The mics one voice question (or voice chat) tries, in order. The glasses' data-link mic first when the glasses are
     * connected, the setting allows it and Gemini can write it down; then the phone (its recognizer). Call audio (SCO)
     * is never used: it was silent on every try in the 4.3.0 log. [liveView]: live view stays open and the phone's mic
     * listens (whether the glasses can send mic and video at once is unproven, T6; 4.3.0 closed live view for every
     * question). [phoneOnly]: the route policy wants the glasses' radio free (a photo coming over, low battery, a fresh
     * link). [forced]: the Device check's choice.
     */
    fun micOrder(glassesReady: Boolean, useGlasses: Boolean, geminiKey: Boolean, choice: Prefs.MicChoice, phoneOnly: Boolean,
                 forced: MicRoute? = null, liveView: Boolean = false, callAudio: Boolean = false): List<MicRoute> {
        val glassesOk = glassesReady && useGlasses && geminiKey && !liveView
        // 4.5.0: Fine-tuning's opt-in call audio goes first; the data-link mic and the phone stay behind it.
        val glassesFirst = if (callAudio) listOf(MicRoute.GLASSES_SCO, MicRoute.GLASSES_SPP, MicRoute.PHONE) else listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE)
        if (forced != null) return when {
            // Call audio only ever when Fine-tuning chose it (default: never, as in 4.4.x).
            forced == MicRoute.GLASSES_SCO && glassesOk && callAudio -> listOf(MicRoute.GLASSES_SCO, MicRoute.PHONE)
            forced == MicRoute.GLASSES_SPP && glassesOk -> listOf(MicRoute.GLASSES_SPP, MicRoute.PHONE)
            else -> listOf(MicRoute.PHONE)
        }
        if (choice == Prefs.MicChoice.PHONE) return listOf(MicRoute.PHONE)
        if (glassesOk && (!phoneOnly || choice == Prefs.MicChoice.GLASSES)) return glassesFirst
        return listOf(MicRoute.PHONE)
    }

    /** Why [micOrder] gave the phone only, in plain words for the log. */
    fun phoneWhy(glassesReady: Boolean, useGlasses: Boolean, geminiKey: Boolean, choice: Prefs.MicChoice, liveView: Boolean, policyWhy: String?): String = when {
        choice == Prefs.MicChoice.PHONE -> "Settings › Microphone is Phone"
        !glassesReady -> "the glasses aren't connected"
        !useGlasses -> "the glasses' mic is turned off in Settings"
        !geminiKey -> "no Gemini key to write down the glasses' audio"
        liveView -> "live view is open and stays open"
        else -> policyWhy ?: "the glasses are busy"
    }

    /** Never call audio, whatever an older order (scores, Test voice) says. */
    fun noSco(routes: List<MicRoute>): List<MicRoute> = routes.filter { it != MicRoute.GLASSES_SCO }.ifEmpty { listOf(MicRoute.PHONE) }

    /** How voice chat listens on [route]: the glasses' warm Opus stream (Gemini writes it down) or the phone's recognizer, turn after turn. */
    enum class ChatMode { GLASSES_STREAM, PHONE_RECOGNIZER }

    fun chatMode(route: MicRoute): ChatMode = if (streamed(route)) ChatMode.GLASSES_STREAM else ChatMode.PHONE_RECOGNIZER

    /** 4.5.0: a route the app records itself (the data link, or the opt-in call audio) rather than the phone's recognizer. */
    fun streamed(route: MicRoute?): Boolean = route == MicRoute.GLASSES_SPP || route == MicRoute.GLASSES_SCO

    /** Voice chat on the phone's recognizer ends after this many turns in a row with nothing heard. */
    const val CHAT_MISSES_TO_END = 3

    /**
     * Whether a voice turn's words go to the offline commands first. The Device check's assistant step skips them so
     * the request reaches the AI with its functions.
     */
    fun offlineFirst(commandsOn: Boolean, skipOffline: Boolean): Boolean = commandsOn && !skipOffline
}

object SttPlan {
    /** Gemini gets this long for one turn's words (4.3.0 waited 15 s); past it the phone's recognizer listens. */
    const val BUDGET_MS = 6_000L

    /** The transcription model: a current Flash-Lite from discovery, else the chat model, else the built-in one (4.7.0: hydrogen). */
    fun model(sttAuto: String?, textAuto: String?): String = sttAuto ?: textAuto ?: AiWire.TRANSCRIBE_MODEL

    /**
     * 4.5.0: with Fine-tuning A4: Automatic (0) uses Gemini's own transcription model when discovery found one
     * ([transcribeAuto]) and it hasn't failed in this run ([transcribeBroken]); then [model]. Flash-Lite (1) skips the
     * transcription model; Same as answers (2) uses [answerModel].
     */
    fun model(choice: Int, transcribeAuto: String?, sttAuto: String?, textAuto: String?, answerModel: String, transcribeBroken: Boolean): String = when (choice) {
        2 -> answerModel
        1 -> model(sttAuto, textAuto)
        else -> transcribeAuto?.takeIf { !transcribeBroken } ?: model(sttAuto, textAuto)
    }

    /** 4.5.0: a transcription model id (no prompt, no thinking, audioTranscriptionConfig). */
    fun isTranscribeModel(model: String): Boolean = "transcribe" in model.lowercase(Locale.US)

    /** 4.5.0: a transcription model that failed this way is skipped for the rest of the run (Flash-Lite writes it down). */
    fun transcribeFailed(code: Int): Boolean = code == 400 || code == 403 || code == 404

    /** 4.5.0: the app's command words, as custom vocabulary for the transcription model (it follows them better). */
    val VOCABULARY = listOf("photo", "picture", "live view", "glasses", "battery", "Gemini", "Claude", "voice chat", "flashlight",
        "timer", "alarm", "volume", "memo", "gallery", "selfie", "snapshot", "burst", "translate", "remember", "parked", "NovaSight")

    /** An answer cap that fits [audioMs] of speech (about 4 words a second, a few tokens each) with room to spare. */
    fun maxOutputTokens(audioMs: Long): Int = (64 + (audioMs.coerceAtLeast(0) / 1000) * 16).toInt().coerceIn(64, 400)

    /** 4.4.1: room for thinking when it can't be turned off (Gemini 3 "minimal" still thinks; a refused or unknown setting). */
    const val THINKING_ROOM = 1_024

    /**
     * 4.7.0: room for thinking at "low" (gemini-4-hydrogen has no "minimal", so it always thinks at least this much) or at
     * the model's own level on a model that can't turn thinking off (Gemini 4).
     */
    const val LOW_THINKING_ROOM = 2_048

    /**
     * 4.4.1: the whole maxOutputTokens of a transcription: the words' cap ([maxOutputTokens]) and, unless [thinking]
     * turns thinking fully off (thinkingBudget 0), room for it: thinking tokens count against the cap, and a small cap
     * used up by thinking gives "MAX_TOKENS, 0 out" and no words. 4.7.0: "low" (hydrogen's lowest) gets
     * [LOW_THINKING_ROOM], and so does no setting on a Gemini 4 [model] (it thinks at its default level then).
     */
    fun transcriptCap(audioMs: Long, thinking: Map<String, Any?>?, model: String? = null): Int =
        maxOutputTokens(audioMs) + thinkingRoom(thinking, model)

    /** 4.7.0: the thinking part of [transcriptCap]. */
    fun thinkingRoom(thinking: Map<String, Any?>?, model: String? = null): Int {
        if ((thinking?.get("thinkingBudget") as? Number)?.toInt() == 0) return 0
        val level = thinking?.get("thinkingLevel") as? String
        if (level == "low") return LOW_THINKING_ROOM
        if (level == null && thinking.isNullOrEmpty() && model != null && !isTranscribeModel(model) &&
            (GeminiVoice.version(model.trim().lowercase(Locale.US).removePrefix("models/"))?.firstOrNull() ?: 0) >= 4) return LOW_THINKING_ROOM
        return THINKING_ROOM
    }

    /** generationConfig for transcription: the cap, thinking off, and temperature 0 only below Gemini 3. */
    fun generationConfig(model: String, thinking: Map<String, Any?>?, maxTokens: Int): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        val major = GeminiVoice.version(model.trim().lowercase(Locale.US).removePrefix("models/"))?.firstOrNull()
        if (major == null || major < 3) put("temperature", 0)
        put("maxOutputTokens", maxTokens)
        if (thinking != null) put("thinkingConfig", thinking)
    }

    /** What the turn does after Gemini's tries: use the words, or let the phone's recognizer listen (on the phone's mic). */
    enum class Next { USE_WORDS, PHONE_RECOGNIZER }

    fun after(text: String?): Next = if (!text.isNullOrBlank()) Next.USE_WORDS else Next.PHONE_RECOGNIZER

    /** Why the phone's recognizer took over, for the log: the app's own time limit is named as such (not Google's 408). */
    fun why(run: GeminiStt.Run, budgetMs: Long = BUDGET_MS): String {
        val e = run.error
        val code = (e as? AiException)?.httpCode ?: 0
        return when {
            run.outcomes.isEmpty() -> "no time left to ask Gemini"
            code == GeminiStt.TIMEOUT_CODE -> "Gemini took over ${Knob.A1.format(budgetMs.toInt())} (the app's own time limit, not an error from Google)"
            e != null -> "Gemini failed: " + (if (code != 0) "HTTP $code from Google, " else "") + (e.message ?: e.javaClass.simpleName)
            else -> "Gemini heard no words although the app heard speech"
        }
    }
}

/**
 * 4.4.0: reads Claude's streamed answer (server-sent events), with tool calls: a tool_use block's input arrives as
 * input_json_delta pieces and is complete at content_block_stop. One instance per stream.
 */
class ClaudeStream {
    private val tools = HashMap<Int, Pair<String, StringBuilder>>()
    /** 4.5.0: message_start's usage (input, cache read and cache creation tokens), or null. */
    var usage: Map<*, *>? = null; private set

    fun feed(data: String): List<AiWire.StreamEvent> {
        val d = data.trim()
        if (d.isEmpty() || d == "[DONE]") return emptyList()
        val root = runCatching { Json.parse(d) as? Map<*, *> }.getOrNull() ?: return emptyList()
        val out = ArrayList<AiWire.StreamEvent>()
        val index = (root["index"] as? Number)?.toInt() ?: -1
        when (root["type"]) {
            "message_start" -> usage = (root["message"] as? Map<*, *>)?.get("usage") as? Map<*, *>
            "content_block_start" -> {
                val b = root["content_block"] as? Map<*, *>
                if (b?.get("type") == "tool_use") {
                    val name = (b["name"] as? String)?.trim().orEmpty()
                    val start = StringBuilder()
                    // A start block may already carry a whole input (non-empty); pieces follow otherwise.
                    (b["input"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { start.append(Json.write(it)) }
                    tools[index] = name to start
                }
            }
            "content_block_delta" -> {
                val delta = root["delta"] as? Map<*, *>
                when (delta?.get("type")) {
                    "text_delta" -> (delta["text"] as? String)?.takeIf { it.isNotEmpty() }?.let { out += AiWire.StreamEvent.Text(it) }
                    "input_json_delta" -> tools[index]?.second?.append(delta["partial_json"] as? String ?: "")
                }
            }
            "content_block_stop" -> tools.remove(index)?.let { (name, json) ->
                if (name.isNotEmpty()) {
                    @Suppress("UNCHECKED_CAST")
                    val args = runCatching { Json.parse(json.toString().ifBlank { "{}" }) as? Map<String, Any?> }.getOrNull()
                    // An input that doesn't parse (cut off) is not run: the app asks back instead of guessing.
                    out += AiWire.StreamEvent.Call(FnCall(name, args ?: mapOf(BROKEN to true)))
                }
            }
            "message_delta" -> {
                val reason = (root["delta"] as? Map<*, *>)?.get("stop_reason") as? String
                if (reason == "refusal") out += AiWire.StreamEvent.Failed("Claude declined to answer that. Try asking another way.")
                else if (reason != null) out += AiWire.StreamEvent.Stop(reason)
            }
            "error" -> {
                val e = root["error"] as? Map<*, *>
                val type = e?.get("type") as? String
                out += AiWire.StreamEvent.Failed(
                    if (type == "overloaded_error") "Anthropic Claude is busy right now. Try again in a moment."
                    else "Claude stopped: " + ((e?.get("message") as? String)?.let { if (it.length > 160) it.take(157) + "…" else it } ?: "unknown error") + "."
                )
            }
        }
        return out
    }

    companion object {
        /** The argument a call gets when its input JSON couldn't be read; [FnCalls.toMatches] then asks back. */
        const val BROKEN = "_unreadable_input"
    }
}

/** 4.4.0: output_config.effort for Claude voice turns (less thinking, sooner first word). Pure Kotlin. */
object ClaudeEffort {
    const val VOICE = "low"

    private val SUPPORTED = Regex("^claude-(opus|sonnet|haiku|fable|mythos)-(\\d+)(?:-(\\d+))?")

    /** Models that take effort: the 5.x family and Opus 4.5+ / Sonnet 4.6+; older ones (Haiku 4.5, Sonnet 4.5) refuse it. */
    fun supported(model: String): Boolean {
        val m = SUPPORTED.find(model.trim().lowercase(Locale.US)) ?: return false
        val family = m.groupValues[1]
        val major = m.groupValues[2].toIntOrNull() ?: return false
        val minor = m.groupValues[3].toIntOrNull() ?: 0
        return when {
            major >= 5 -> true
            major == 4 && family == "opus" -> minor >= 5
            major == 4 && family == "sonnet" -> minor >= 6
            else -> false
        }
    }

    /** 4.5.0: Fine-tuning A6: 0 low (default), 1 medium, 2 the model's own default (none sent). */
    fun forVoice(model: String, choice: Int = 0): String? = if (!supported(model)) null else when (choice) { 0 -> VOICE; 1 -> "medium"; else -> null }

    /** A 400 about effort or output_config: ask again without it (remembered for the run). */
    fun refused(code: Int, body: String?): Boolean =
        code == 400 && (body ?: "").lowercase(Locale.US).let { "effort" in it || "output_config" in it }
}

/**
 * 4.4.0: "Test both keys" (AI setup) and the Device check's key step: a tiny text request to each saved key, Claude's
 * tool call (the voice assistant's path), and a 2 s audio clip to Gemini (the transcription path), each with its time
 * and the exact error. Pure part; [KeyTestRun] makes the requests.
 */
object KeyTest {
    data class Check(val item: String, val model: String?, val ok: Boolean, val ms: Long, val detail: String)

    const val CLAUDE_TEXT = "Claude text"
    const val CLAUDE_TOOLS = "Claude app functions"
    const val GEMINI_TEXT = "Gemini text"
    const val GEMINI_AUDIO = "Gemini transcription"
    /** 4.5.0: the same with Ogg Opus, the format every glasses voice turn sends. */
    const val GEMINI_OGG = "Gemini transcription (Ogg Opus)"

    /** The tool question: Claude should call open_screen(name=gallery). */
    const val TOOL_QUESTION = "Open the gallery."

    fun line(c: Check): String = (if (c.ok) "PASS " else "FAIL ") + c.item + (c.model?.let { " ($it)" } ?: "") + ": ${c.ms} ms" +
        (if (c.detail.isNotEmpty()) ", ${c.detail}" else "")

    fun summary(checks: List<Check>): String = if (checks.isEmpty()) "No AI key saved." else checks.joinToString("\n") { line(it) }

    /** Claude's tool test passed when it chose open_screen with name=gallery. */
    fun toolOk(calls: List<FnCall>): Boolean = calls.any { it.name == "open_screen" && (it.args["name"] as? String) == "gallery" }

    /** A 2 s, 16 kHz mono clip: a quiet 440 Hz tone (Gemini should hear no words, and must still answer in time). */
    fun toneWav(ms: Int = 2_000, rate: Int = MicCapture.RATE): ByteArray {
        val n = rate * ms / 1000
        val pcm = ShortArray(n) { i -> (Math.sin(2 * Math.PI * 440 * i / rate) * 3000).toInt().toShort() }
        return Wav.pcm16(pcm, rate)
    }

    /** The Device check result for one of the three items, from the key checks (Claude link) or null when it needs a voice turn. */
    fun claudeLink(checks: List<Check>, hasClaude: Boolean): DeviceCheck.Result {
        if (!hasClaude) return DeviceCheck.Result("V3", DeviceCheck.Verdict.SKIPPED, "not set up (no Claude key)")
        val mine = checks.filter { it.item == CLAUDE_TEXT || it.item == CLAUDE_TOOLS }
        val bad = mine.filter { !it.ok }
        return if (mine.size == 2 && bad.isEmpty()) DeviceCheck.Result("V3", DeviceCheck.Verdict.PASS, mine.joinToString("; ") { "${it.item} ${it.ms} ms" }, auto = true)
        else DeviceCheck.Result("V3", DeviceCheck.Verdict.FAIL, (bad.ifEmpty { mine }).joinToString("; ") { line(it) }.ifEmpty { "no Claude request was made" }, auto = true)
    }

    fun keysResult(checks: List<Check>): DeviceCheck.Result = when {
        checks.isEmpty() -> DeviceCheck.Result("K1", DeviceCheck.Verdict.SKIPPED, "not set up (no AI key saved)")
        checks.all { it.ok } -> DeviceCheck.Result("K1", DeviceCheck.Verdict.PASS, checks.joinToString("; ") { "${it.item} ${it.ms} ms" }, auto = true)
        else -> DeviceCheck.Result("K1", DeviceCheck.Verdict.FAIL, checks.filter { !it.ok }.joinToString("; ") { line(it) }, auto = true)
    }
}
