package com.zdycomp.p3companion

import java.util.Base64
import java.util.Locale

/*
 * Everything about talking to an AI service that doesn't need Android: request bodies, response
 * parsing, error wording, system prompts and the language table. Kept free of android.* and
 * org.json so plain JVM unit tests exercise exactly the code the app runs.
 */

enum class AiProvider(val label: String, val defaultModel: String) {
    // 4.7.0: Gemini answers come from gemini-4-hydrogen (text out only; thinking "low" for voice turns). Discovery
    // keeps hydrogen when the key's model list has it, else the newest current Flash.
    GEMINI("Google Gemini", AiWire.HYDROGEN),
    // 4.4.0: Claude answers voice turns now, so the default is the fast current Haiku; a model saved in AI setup wins.
    CLAUDE("Anthropic Claude", "claude-haiku-5-5"),
}

/** One message in a conversation. [fromUser] false means the AI said it. */
data class AiTurn(val fromUser: Boolean, val text: String)

/** A finished HTTP request description, ready for any HTTP client. */
data class AiHttpRequest(val url: String, val headers: List<Pair<String, String>>, val body: String)

/** Thrown with a message that can be shown to the user as is. */
class AiException(message: String, val httpCode: Int = 0, val detail: String? = null) : Exception(message)

/**
 * 4.3.0: what else a Gemini request carries: [functions] (with tools), [thinking] ([Thinking.config]; null = the
 * model's default) and [audio] (bytes, MIME type) on the last user turn, the glasses' audio sent with the question.
 */
data class AiOptions(
    val functions: List<Map<String, Any?>>? = null,
    val thinking: Map<String, Any?>? = null,
    val audio: Pair<ByteArray, String>? = null,
    /** 4.4.0: Claude's output_config.effort for voice turns ([ClaudeEffort]); null sends none. */
    val effort: String? = null,
    /** 4.5.0: Claude prompt caching on the tools and the system prompt (Fine-tuning A13). */
    val claudeCache: Boolean = false,
    /** 4.5.0: Claude thinking off (Fine-tuning A12); only sent with an effort of high or below. */
    val claudeThinkingOff: Boolean = false,
)

/**
 * 4.3.0, faster answers: thinking off (or as low as the model allows) for voice turns and transcription, since a
 * spoken answer gains little from it and pays 0.5-2 s before the first word. Chosen by the model id from
 * discovery; a model that refuses the setting is asked again without it (AiClient remembers it). Pure Kotlin.
 */
object Thinking {
    private val VERSION = Regex("^gemini-(\\d+)(?:\\.(\\d+))?")

    /** 4.5.0: Fine-tuning A5: the lowest level each model takes (default), "low", or the model's own default (null). */
    const val LOWEST = 0
    const val LOW = 1
    const val MODEL_DEFAULT = 2

    /**
     * The generationConfig.thinkingConfig for [model], or null to send none (models that don't think, or unknown).
     * 4.5.0 (Google's thinking docs, Dec 2026): what each model accepts, so the first request is never refused:
     * - "minimal" only on 3.x Flash-Lite and 3.0-3.6 Flash; 3.7+ Flash, every 3.x Pro and all of Gemini 4 take "low" at least;
     * - thinkingBudget only on ids that really are 2.5: 2.5 Flash-Lite (0) and 2.5 Pro (128). gemini-2.5-flash itself is
     *   answered by 3.5 Flash-Lite since Dec 1, 2026, where thinkingLevel replaces the budget, so it gets "minimal";
     * - never both fields (always 400), never a budget to a 3+ id (intermittent 400s).
     * - 4.7.0: gemini-4-hydrogen takes low, medium, high or xhigh (no "minimal"): it always gets "low".
     * [choice] [LOW] sends "low" (a 2.5 budget of 1024); [MODEL_DEFAULT] sends nothing.
     */
    fun config(model: String, choice: Int = LOWEST): Map<String, Any?>? {
        val m = model.trim().lowercase(Locale.US).removePrefix("models/")
        if ("transcribe" in m) return null // the transcription models don't think at all
        if (AiWire.isHydrogen(m)) return if (choice == MODEL_DEFAULT) null else mapOf("thinkingLevel" to "low")
        val v = VERSION.find(m) ?: return null
        val major = v.groupValues[1].toIntOrNull() ?: return null
        val minor = v.groupValues[2].toIntOrNull() ?: 0
        val pro = "-pro" in m
        val lite = "lite" in m
        if (major < 2 || (major == 2 && minor < 5) || choice == MODEL_DEFAULT) return null
        if (major == 2) {
            val routed = !pro && !lite // 2.5 Flash, now 3.5 Flash-Lite
            if (routed) return mapOf("thinkingLevel" to if (choice == LOW) "low" else "minimal")
            return mapOf("thinkingBudget" to if (choice == LOW) 1_024 else if (pro) 128 else 0)
        }
        if (choice == LOW) return mapOf("thinkingLevel" to "low")
        val minimal = major == 3 && !pro && (lite || minor <= 6)
        return mapOf("thinkingLevel" to if (minimal) "minimal" else "low")
    }

    /**
     * 4.5.0: what to send after a 400 that names thinking: "low" when a lower level was refused (a newer model than this
     * table knows), else nothing (the model's default).
     */
    fun fallback(sent: Map<String, Any?>?): Map<String, Any?>? =
        if (sent != null && sent["thinkingLevel"] != null && sent["thinkingLevel"] != "low") mapOf("thinkingLevel" to "low") else null

    /** A 400 that says the thinking setting isn't accepted: ask again without it. */
    fun refused(code: Int, body: String?): Boolean =
        code == 400 && (body ?: "").lowercase(Locale.US).let { "thinking" in it }
}

/** 4.3.0: when an HTTPS connection may go back to the pool for the next request (no TLS handshake then). Pure Kotlin. */
object KeepAlive {
    /** Reusable only after the whole body was read, with no early stop, no hard-limit close and no network error. */
    fun reusable(bodyRead: Boolean, cancelled: Boolean, timedOut: Boolean, failed: Boolean): Boolean =
        bodyRead && !cancelled && !timedOut && !failed

    /**
     * A warm-up request opens the connection at most this often. 4.4.1: the stale limit (4.4.0 used a minute, so a
     * question 15-60 s after the last got no warm-up and a connection too old to reuse: a new TLS handshake each time).
     */
    const val WARM_EVERY_MS = 10_000L // = STALE_MS

    fun warmDue(lastAt: Long, now: Long, everyMs: Long = WARM_EVERY_MS): Boolean = lastAt == 0L || now - lastAt >= everyMs || now < lastAt

    /** The cheap GET that opens a connection to Gemini (no key sent; the answer is read and thrown away). */
    const val WARM_URL = "https://generativelanguage.googleapis.com/"

    /**
     * 4.4.0 (the 4.3.0 log: a 1.3 s and a 2.0 s WAV both sat until the 15 s limit): a pooled connection that has been
     * idle this long may have been dropped silently by the mobile network; the request then goes out on it and no
     * answer ever comes. Older than this, a fresh connection is made (one TLS handshake, about 0.2-0.4 s).
     */
    const val STALE_MS = 10_000L

    fun stale(lastIoAt: Long, now: Long, staleMs: Long = STALE_MS): Boolean = lastIoAt == 0L || now - lastIoAt > staleMs || now < lastIoAt

    /**
     * 4.4.1: one host's idle clock ([AiClient]'s pool keeps one per host). It is stamped when a request starts on a
     * connection and when an answer (the warm-up's too) has been read; [renew] says whether the next request needs a
     * fresh connection and stamps the start. Thread-safe.
     */
    class HostClock {
        @Volatile var lastIoAt = 0L
            private set

        @Synchronized fun isStale(now: Long, staleMs: Long = STALE_MS): Boolean = stale(lastIoAt, now, staleMs)

        @Synchronized fun renew(now: Long, staleMs: Long = STALE_MS): Boolean { val r = stale(lastIoAt, now, staleMs); lastIoAt = now; return r }

        @Synchronized fun used(now: Long) { if (now > lastIoAt) lastIoAt = now }
    }

    /**
     * 4.4.0: a request with a time limit of at least [GUARD_NEEDS_MS] that went out on a reused connection and has no
     * response headers [GUARD_MS] in may be on a dead connection. 4.4.1: counted from the end of the upload (not before
     * connect), and the first request is never closed for it ([AiClient] asks again on a fresh connection alongside it
     * and uses whichever answers first), so a slow but healthy transcription isn't cut. 0: no guard.
     */
    const val GUARD_MS = 2_500L
    const val GUARD_NEEDS_MS = 5_000L
    /** The second request is only sent with at least this much of the time limit left. */
    const val HEDGE_MIN_LEFT_MS = 1_500L

    fun headerGuardMs(timeoutMs: Long, guardMs: Long = GUARD_MS): Long = if (guardMs > 0 && timeoutMs >= GUARD_NEEDS_MS) guardMs else 0L

    /** Whether to send the second request now: the upload ended at [sentAt], no headers yet, [guardMs] since ([nowAt]: same clock). */
    fun hedgeNow(sentAt: Long, headersAt: Long, nowAt: Long, guardMs: Long): Boolean =
        guardMs > 0 && sentAt >= 0 && headersAt < 0 && nowAt - sentAt >= guardMs

    /** The error code [AiClient] gave a request the header guard closed (4.4.0; 4.4.1 never closes one). */
    const val STALE_CODE = -2

    /** 4.4.0: the same for Anthropic when Claude will answer the turn. */
    const val CLAUDE_WARM_URL = "https://api.anthropic.com/"
}

/** A spoken or written language: name for people, BCP 47 tag for speech engines. */
data class Language(val name: String, val tag: String)

object Languages {
    val all: List<Language> = listOf(
        Language("English", "en-US"),
        Language("Spanish", "es-ES"),
        Language("French", "fr-FR"),
        Language("German", "de-DE"),
        Language("Italian", "it-IT"),
        Language("Portuguese", "pt-BR"),
        Language("Dutch", "nl-NL"),
        Language("Polish", "pl-PL"),
        Language("Russian", "ru-RU"),
        Language("Ukrainian", "uk-UA"),
        Language("Turkish", "tr-TR"),
        Language("Arabic", "ar-SA"),
        Language("Hebrew", "he-IL"),
        Language("Hindi", "hi-IN"),
        Language("Bengali", "bn-IN"),
        Language("Chinese (Mandarin)", "zh-CN"),
        Language("Cantonese", "zh-HK"),
        Language("Japanese", "ja-JP"),
        Language("Korean", "ko-KR"),
        Language("Vietnamese", "vi-VN"),
        Language("Thai", "th-TH"),
        Language("Indonesian", "id-ID"),
        Language("Filipino", "fil-PH"),
        Language("Greek", "el-GR"),
        Language("Swedish", "sv-SE"),
    )

    val names: List<String> get() = all.map { it.name }

    /** Finds a language by its name (any case), falling back to English. */
    fun byName(name: String?): Language =
        all.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: all[0]
}

object AiWire {

    const val GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta/models/"
    const val CLAUDE_URL = "https://api.anthropic.com/v1/messages"
    const val CLAUDE_VERSION = "2023-06-01"
    private const val CLAUDE_FALLBACK_BETA = "server-side-fallback-2026-07-01"

    /** How many earlier messages travel with a voice question, so follow-ups make sense. */
    const val HISTORY_LIMIT = 12

    // ---------------- prompts ----------------

    /**
     * System prompt for chat and photo questions. The reply-language rule is always present, so
     * answers never drift into Chinese (or any other language) because of the question, earlier
     * messages or text inside a photo.
     */
    fun systemPrompt(replyLanguage: String, spoken: Boolean): String {
        val lang = Languages.byName(replyLanguage).name
        return buildString {
            append("You are the helpful assistant built into the user's camera glasses (P3 Companion app). ")
            append("Be accurate, friendly and practical. If you're not sure, say so.\n")
            append(languageRule(lang))
            if (spoken) {
                append("\nYour answer will be read aloud through the glasses, so keep it short: ")
                append("one to three sentences of plain text, with no lists, headings, markdown, emoji or links.")
            } else {
                append("\nKeep answers concise and easy to read on a phone screen. Use plain text with short paragraphs.")
            }
        }
    }

    /** The rule itself, shared by every prompt. */
    fun languageRule(lang: String): String =
        "LANGUAGE RULE: Always write your whole answer in $lang only. Never answer in Chinese or any other " +
            "language, even if the question, earlier messages, or text in a photo are in another language. " +
            "Quote foreign text only when asked to read it, and always explain it in $lang."

    /** System prompt for one live-translation turn. */
    fun translationPrompt(from: String, to: String): String {
        val a = Languages.byName(from).name
        val b = Languages.byName(to).name
        return "You are a live interpreter. The user's message is speech recognised in $a. " +
            "Translate it into natural, spoken $b. Output only the $b translation: no notes, quotes, " +
            "romanisation or explanations, and never use any language other than $b. " +
            "If the input is already in $b, repeat it in $b."
    }

    /** The preset photo questions, worded for the chosen reply language. */
    fun photoPreset(index: Int, replyLanguage: String): String {
        require(index in PRESET_QUESTIONS.indices) { "no preset $index" }
        return fillLanguage(PRESET_QUESTIONS[index], replyLanguage)
    }

    val photoPresetLabels = listOf(
        "Describe what I see",
        "Identify this plant or animal",
        "Food and calories estimate",
        "Read and translate the text",
    )

    /** "{language}" in a saved quick question becomes the reply language. */
    const val LANGUAGE_TOKEN = "{language}"

    fun fillLanguage(template: String, replyLanguage: String): String =
        template.replace(LANGUAGE_TOKEN, Languages.byName(replyLanguage).name)

    /** The built-in quick photo questions as (label, template) pairs, for the editable list. */
    fun photoPresetTemplates(): List<Pair<String, String>> = photoPresetLabels.zip(PRESET_QUESTIONS)

    private val PRESET_QUESTIONS = listOf(
        "Describe what I'm looking at in this photo, briefly and clearly. Mention anything important or unusual.",
        "Identify the plant or animal in this photo. Give its common name, its scientific name, how sure you are, " +
            "and one or two useful facts, such as whether it is safe to touch or eat.",
        "Identify the food in this photo and estimate its calories. List each item with the portion size you assumed " +
            "and its estimated calories, then the total. Make clear these are estimates.",
        "Read all the text in this photo exactly as written, then translate it into $LANGUAGE_TOKEN. " +
            "If it is already in $LANGUAGE_TOKEN, just give the text.",
    )

    // ---------------- speech ----------------

    /** Turns a written answer into text that sounds right when read aloud (no markdown symbols). */
    fun speakable(text: String): String =
        text.lines().joinToString("\n") { line ->
            line.trim()
                .replace(Regex("^#{1,6}\\s*"), "")
                .replace(Regex("^[-*•]\\s+"), "")
                .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
                .replace(Regex("[*_`#>|]+"), "")
                .replace(Regex("\\s{2,}"), " ")
        }.replace(Regex("\n{2,}"), "\n").trim()

    /** Splits text into pieces a speech engine accepts, breaking at sentence ends where it can. */
    fun speechChunks(text: String, max: Int): List<String> {
        val limit = max.coerceAtLeast(20)
        val out = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > limit) {
            val window = rest.substring(0, limit)
            val cut = listOf(". ", "! ", "? ", "\n", "; ", ", ", " ")
                .map { window.lastIndexOf(it).let { i -> if (i > limit / 3) i + it.length else -1 } }
                .firstOrNull { it > 0 } ?: limit
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out.filter { it.isNotEmpty() }
    }

    // ---------------- requests ----------------

    /** Removes "models/" and anything that can't be in a model name. */
    fun cleanModel(raw: String, provider: AiProvider): String {
        val m = raw.trim().removePrefix("models/").filter { it.isLetterOrDigit() || it in "-._:" }
        return m.ifBlank { provider.defaultModel }
    }

    /** Makes a valid conversation: starts with the user, roles alternate, no blank turns. */
    fun normalize(turns: List<AiTurn>): List<AiTurn> {
        val out = mutableListOf<AiTurn>()
        for (t in turns) {
            val text = t.text.trim()
            if (text.isEmpty()) continue
            if (out.isEmpty() && !t.fromUser) continue
            if (out.isNotEmpty() && out.last().fromUser == t.fromUser) {
                out[out.size - 1] = AiTurn(t.fromUser, out.last().text + "\n" + text)
            } else out += AiTurn(t.fromUser, text)
        }
        if (out.isEmpty() || !out.last().fromUser) throw AiException("There's no question to send.")
        return out
    }

    fun build(
        provider: AiProvider,
        apiKey: String,
        model: String,
        system: String,
        turns: List<AiTurn>,
        imageJpeg: ByteArray? = null,
        tools: Boolean = false,
        opts: AiOptions = AiOptions(),
    ): AiHttpRequest {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("Add your ${provider.label} key first.")
        val m = cleanModel(model, provider)
        return when (provider) {
            AiProvider.GEMINI -> AiHttpRequest(
                GEMINI_BASE + m + ":generateContent",
                listOf("x-goog-api-key" to key, "Content-Type" to "application/json"),
                geminiBody(system, turns, imageJpeg, tools, opts.functions ?: GEMINI_FUNCTIONS, opts.thinking, opts.audio),
            )
            AiProvider.CLAUDE -> AiHttpRequest(
                CLAUDE_URL,
                buildList {
                    add("x-api-key" to key)
                    add("anthropic-version" to CLAUDE_VERSION)
                    add("Content-Type" to "application/json")
                    if (claudeFallbackSupported(m)) add("anthropic-beta" to CLAUDE_FALLBACK_BETA)
                },
                claudeBody(m, system, turns, imageJpeg, tools = if (tools) claudeTools(opts.functions ?: GEMINI_FUNCTIONS) else null, effort = opts.effort,
                    cache = opts.claudeCache, thinkingOff = opts.claudeThinkingOff),
            )
        }
    }

    // ---------------- 3.7: transcribing the glasses' own audio ----------------

    /** 4.7.0: the Gemini text model the app uses (Rick's choice): text out only, thinking low/medium/high/xhigh. */
    const val HYDROGEN = "gemini-4-hydrogen"

    /**
     * The model that transcribes the glasses' data-link audio (Claude doesn't take audio) when discovery found none.
     * 4.7.0: gemini-2.5-flash-lite is retired; hydrogen (thinking "low") writes it down until discovery finds Gemini's
     * transcription model or a current Flash-Lite.
     */
    const val TRANSCRIBE_MODEL = HYDROGEN

    /** 4.7.0: [model] is gemini-4-hydrogen (any "models/" prefix, case or version suffix). */
    fun isHydrogen(model: String?): Boolean =
        model != null && model.trim().lowercase(Locale.US).removePrefix("models/").startsWith(HYDROGEN)

    /** What Gemini says when the clip has no speech in it. */
    const val NO_SPEECH = "(no speech)"

    /** 4.0: the strict prompt ([GeminiVoice.transcribePrompt]). */
    fun transcribeInstruction(languageName: String): String = GeminiVoice.transcribePrompt(languageName)

    /** 4.0: the function calls in a Gemini answer (docs/SIMPLE-COMMANDS.md §3). */
    fun parseGeminiCalls(body: String): List<FnCall> = FnCalls.parse(body)

    /**
     * A Gemini request with a clip inline ([mime]: the glasses' own Ogg Opus, or WAV) and the transcribe instruction.
     * [thinking] off by default for transcription ([Thinking.config]); null sends the model's default.
     * 4.4.0 (the 15 s stall in the 4.3.0 log): the answer is capped at [maxTokens] (a short command needs a few dozen
     * tokens; with no cap a model that starts repeating itself writes until its default limit), and temperature 0 is
     * sent only to 2.x models: Gemini 3 models are meant to run at their default temperature and can loop below it.
     */
    fun geminiTranscribe(apiKey: String, wav: ByteArray, languageName: String, model: String = TRANSCRIBE_MODEL, mime: String = "audio/wav",
                         thinking: Map<String, Any?>? = Thinking.config(model), maxTokens: Int = SttPlan.transcriptCap(0, thinking, model),
                         vocabulary: List<String> = SttPlan.VOCABULARY): AiHttpRequest {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("Add your ${AiProvider.GEMINI.label} key first.")
        // 4.5.0: Gemini's own transcription model takes the audio alone, with the language and the app's command words as
        // custom vocabulary in generationConfig.audioTranscriptionConfig; no prompt, no thinking, no token cap.
        if (SttPlan.isTranscribeModel(model)) return AiHttpRequest(
            GEMINI_BASE + cleanModel(model, AiProvider.GEMINI) + ":generateContent",
            listOf("x-goog-api-key" to key, "Content-Type" to "application/json"),
            Json.write(mapOf(
                "contents" to listOf(mapOf("role" to "user", "parts" to listOf(mapOf("inline_data" to mapOf("mime_type" to mime, "data" to b64(wav)))))),
                "generationConfig" to mapOf("audioTranscriptionConfig" to linkedMapOf<String, Any?>(
                    "languageCodes" to listOf(Languages.byName(languageName).tag),
                    "customVocabulary" to vocabulary.take(1000),
                    "mode" to "VERBATIM",
                )),
            )),
        )
        val body = Json.write(
            mapOf(
                "contents" to listOf(
                    mapOf(
                        "role" to "user",
                        "parts" to listOf(
                            mapOf("inline_data" to mapOf("mime_type" to mime, "data" to b64(wav))),
                            mapOf("text" to GeminiVoice.transcribePrompt(languageName)),
                        ),
                    )
                ),
                "generationConfig" to SttPlan.generationConfig(model, thinking, maxTokens),
            )
        )
        return AiHttpRequest(
            GEMINI_BASE + cleanModel(model, AiProvider.GEMINI) + ":generateContent",
            listOf("x-goog-api-key" to key, "Content-Type" to "application/json"),
            body,
        )
    }

    /** 4.4.0: the finish reason and token counts of a transcription answer, for the stage log ("STOP, 9 out, 0 thinking"). */
    fun transcriptMeta(body: String): String? = runCatching {
        val root = parseObject(body)
        val finish = (((root["candidates"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("finishReason") as? String) ?: "no finish reason"
        val u = root["usageMetadata"] as? Map<*, *>
        val out = (u?.get("candidatesTokenCount") as? Number)?.toLong()
        val think = (u?.get("thoughtsTokenCount") as? Number)?.toLong() ?: 0L
        val inTok = (u?.get("promptTokenCount") as? Number)?.toLong()
        finish + (out?.let { ", $it out" } ?: "") + ", $think thinking" + (inTok?.let { ", $it in" } ?: "")
    }.getOrNull()

    /** The words Gemini heard, or null when it heard none (an empty answer or [NO_SPEECH]). */
    fun parseTranscript(body: String): String? {
        val text = try {
            parseGemini(body)
        } catch (e: AiException) {
            val root = runCatching { parseObject(body) }.getOrNull()
            val first = (root?.get("candidates") as? List<*>)?.firstOrNull() as? Map<*, *>
            val finish = first?.get("finishReason") as? String
            if (first != null && (finish == null || finish == "STOP")) return null
            throw e
        }
        val clean = text.trim().trim('"', '“', '”').trim()
        val letters = clean.filter { it.isLetter() }.lowercase(Locale.US)
        if (clean.isEmpty() || letters == "nospeech") return null
        return clean
    }

    /** 4.3.0: the 12 core Gemini functions; the opt-in ones are added per request ([FnCalls.declarations]). */
    val GEMINI_FUNCTIONS: List<Map<String, Any?>> get() = FnCalls.FUNCTIONS

    /**
     * [functions]: the declarations sent with [tools] (default the 12 core ones). [thinking]: the thinkingConfig to send
     * ([Thinking.config]), or null for the model's default. [audio] (bytes and MIME type) rides on the last user turn
     * before its text: 4.3.0 sends the glasses' own audio inside the chat request instead of transcribing it first.
     */
    fun geminiBody(
        system: String, turns: List<AiTurn>, imageJpeg: ByteArray?, tools: Boolean = false,
        functions: List<Map<String, Any?>> = GEMINI_FUNCTIONS, thinking: Map<String, Any?>? = null,
        audio: Pair<ByteArray, String>? = null,
    ): String {
        val conv = normalize(turns)
        val contents = conv.mapIndexed { i, t ->
            val parts = mutableListOf<Any?>()
            if (imageJpeg != null && i == conv.lastIndex) {
                parts += mapOf("inline_data" to mapOf("mime_type" to "image/jpeg", "data" to b64(imageJpeg)))
            }
            if (audio != null && i == conv.lastIndex) {
                parts += mapOf("inline_data" to mapOf("mime_type" to audio.second, "data" to b64(audio.first)))
            }
            parts += mapOf("text" to t.text)
            mapOf("role" to (if (t.fromUser) "user" else "model"), "parts" to parts)
        }
        val body = linkedMapOf<String, Any?>(
            "system_instruction" to mapOf("parts" to listOf(mapOf("text" to system))),
            "contents" to contents,
        )
        // 4.0 simple commands: the app's functions, AUTO (the model calls one or answers in words, never forced).
        if (tools) {
            // 4.2: one tool with every declaration (the 15 simple commands first, then the feature functions);
            // Gemini may refuse several functionDeclarations tools in one request. Names must be unique.
            body["tools"] = listOf(mapOf("functionDeclarations" to functions))
            body["toolConfig"] = mapOf("functionCallingConfig" to mapOf("mode" to "AUTO"))
        }
        if (thinking != null) body["generationConfig"] = mapOf("thinkingConfig" to thinking)
        return Json.write(body)
    }

    /**
     * 4.4.0: [tools] are the app's functions as Claude tools ([claudeTools]); Claude picks one (tool_choice auto) or
     * answers in words, exactly like Gemini's function calling. [effort] is output_config.effort ([ClaudeEffort]).
     */
    fun claudeBody(model: String, system: String, turns: List<AiTurn>, imageJpeg: ByteArray?, stream: Boolean = false,
                   tools: List<Map<String, Any?>>? = null, effort: String? = null, cache: Boolean = false, thinkingOff: Boolean = false): String {
        val conv = normalize(turns)
        val messages = conv.mapIndexed { i, t ->
            val content: Any = if (imageJpeg != null && i == conv.lastIndex) {
                listOf(
                    mapOf(
                        "type" to "image",
                        "source" to mapOf("type" to "base64", "media_type" to "image/jpeg", "data" to b64(imageJpeg)),
                    ),
                    mapOf("type" to "text", "text" to t.text),
                )
            } else t.text
            mapOf("role" to (if (t.fromUser) "user" else "assistant"), "content" to content)
        }
        val body = linkedMapOf<String, Any?>(
            "model" to model,
            "max_tokens" to 4096,
            // 4.5.0: with caching, the system prompt is a block marked for the cache (tools → system is the cached prefix).
            "system" to if (cache) listOf(mapOf("type" to "text", "text" to system, "cache_control" to CACHE)) else system,
            "messages" to messages,
        )
        if (!tools.isNullOrEmpty()) body["tools"] = if (cache) tools.dropLast(1) + (tools.last() + ("cache_control" to CACHE)) else tools
        if (effort != null) body["output_config"] = mapOf("effort" to effort)
        if (thinkingOff) body["thinking"] = mapOf("type" to "disabled")
        if (claudeFallbackSupported(model)) body["fallbacks"] = "default"
        if (stream) body["stream"] = true
        return Json.write(body)
    }

    /** 4.5.0: Anthropic's 5-minute prompt cache marker. */
    val CACHE: Map<String, Any?> = mapOf("type" to "ephemeral")

    /** 4.5.0: the cache counts in a Claude usage object ("cache read 3120 tokens"), for the AI log line, or null. */
    fun claudeCacheNote(usage: Map<*, *>?): String? {
        val read = (usage?.get("cache_read_input_tokens") as? Number)?.toLong() ?: return null
        val made = (usage["cache_creation_input_tokens"] as? Number)?.toLong() ?: 0L
        return "cache read $read tokens" + if (made > 0) ", cached $made" else ""
    }

    /** 4.4.0: the app's function declarations (Gemini's shape) as Claude tools: name, description, input_schema. */
    fun claudeTools(functions: List<Map<String, Any?>>): List<Map<String, Any?>> = functions.map { f ->
        linkedMapOf(
            "name" to f["name"],
            "description" to f["description"],
            "input_schema" to (f["parameters"] ?: mapOf("type" to "object", "properties" to emptyMap<String, Any?>())),
        )
    }

    /** 4.4.0: the tool calls in a whole (non-streamed) Claude answer, in order. */
    fun parseClaudeCalls(body: String): List<FnCall> = runCatching {
        (parseObject(body)["content"] as? List<*>).orEmpty().mapNotNull { b ->
            val m = b as? Map<*, *> ?: return@mapNotNull null
            if (m["type"] != "tool_use") return@mapNotNull null
            val name = (m["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            @Suppress("UNCHECKED_CAST")
            FnCall(name, (m["input"] as? Map<String, Any?>) ?: emptyMap())
        }
    }.getOrDefault(emptyList())

    /** The words of a Claude answer that may hold only tool calls (then ""). */
    fun parseClaudeText(body: String): String = runCatching {
        (parseObject(body)["content"] as? List<*>).orEmpty().mapNotNull { b ->
            val m = b as? Map<*, *> ?: return@mapNotNull null
            if (m["type"] == "text") m["text"] as? String else null
        }.joinToString("").trim()
    }.getOrDefault("")

    // ---------------- streaming (3.1) ----------------

    /**
     * The same question as [build], asked as a stream so the first sentence can be spoken while the
     * rest is still being written: Gemini streamGenerateContent with alt=sse, Claude with stream=true.
     */
    /**
     * 4.2: [image] rides on the last user turn (look with me); [search] sends Google Search grounding instead of
     * the app's functions (live web answers, Gemini only; one tool type per request).
     */
    fun buildStream(
        provider: AiProvider, apiKey: String, model: String, system: String, turns: List<AiTurn>, tools: Boolean = false,
        image: ByteArray? = null, search: Boolean = false, opts: AiOptions = AiOptions(),
    ): AiHttpRequest {
        val gemini = provider == AiProvider.GEMINI
        val base = build(provider, apiKey, model, system, turns, image, tools && !search, opts)
        val m = cleanModel(model, provider)
        val headers = base.headers + ("Accept" to "text/event-stream")
        return when (provider) {
            AiProvider.GEMINI -> base.copy(url = GEMINI_BASE + m + ":streamGenerateContent?alt=sse", headers = headers,
                body = if (search) FeatureWire.searchBody(system, turns, opts.thinking) else base.body)
            AiProvider.CLAUDE -> base.copy(headers = headers, body = claudeBody(m, system, turns, image, stream = true,
                tools = if (tools && !search) claudeTools(opts.functions ?: GEMINI_FUNCTIONS) else null, effort = opts.effort,
                cache = opts.claudeCache, thinkingOff = opts.claudeThinkingOff))
        }
    }

    /** One thing a stream said: more answer text, the reason it stopped, or a failure for people. */
    sealed class StreamEvent {
        data class Text(val text: String) : StreamEvent()
        data class Stop(val reason: String?) : StreamEvent()
        data class Failed(val message: String) : StreamEvent()
        /** 4.0: the model chose one of the app's functions (it arrives whole, in one chunk). */
        data class Call(val call: FnCall) : StreamEvent()
    }

    /** Reads one server-sent event's data (a JSON object) from Gemini or Claude. */
    fun parseStreamData(provider: AiProvider, data: String): List<StreamEvent> {
        val d = data.trim()
        if (d.isEmpty() || d == "[DONE]") return emptyList()
        val root = runCatching { Json.parse(d) as? Map<*, *> }.getOrNull() ?: return emptyList()
        val out = mutableListOf<StreamEvent>()
        when (provider) {
            AiProvider.GEMINI -> {
                (root["error"] as? Map<*, *>)?.let { e ->
                    out += StreamEvent.Failed("Gemini stopped: " + ((e["message"] as? String)?.let { clip(it) } ?: "unknown error") + ".")
                    return out
                }
                val first = (root["candidates"] as? List<*>)?.firstOrNull() as? Map<*, *>
                if (first == null) {
                    val reason = (root["promptFeedback"] as? Map<*, *>)?.get("blockReason") as? String
                    if (reason != null) out += StreamEvent.Failed("Gemini wouldn't answer that (${reason.lowercase(Locale.US)}). Try asking another way.")
                    return out
                }
                val parts = (first["content"] as? Map<*, *>)?.get("parts") as? List<*>
                val text = parts.orEmpty().mapNotNull { p ->
                    val m = p as? Map<*, *> ?: return@mapNotNull null
                    if (m["thought"] == true) null else m["text"] as? String
                }.joinToString("")
                if (text.isNotEmpty()) out += StreamEvent.Text(text)
                FnCalls.callsIn(root).forEach { out += StreamEvent.Call(it) }
                (first["finishReason"] as? String)?.let { out += StreamEvent.Stop(it) }
            }
            AiProvider.CLAUDE -> out += ClaudeStream().feed(d)
        }
        return out
    }

    /** Why a stream that ended with no text gave none, in plain words. */
    fun emptyStreamMessage(provider: AiProvider, reason: String?): String = when (provider) {
        AiProvider.GEMINI -> when (reason) {
            "SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY" -> "Gemini wouldn't answer that for safety reasons. Try asking another way."
            "RECITATION" -> "Gemini stopped because the answer would copy protected text."
            "MAX_TOKENS" -> "Gemini ran out of room before answering. Try a shorter question."
            else -> "Gemini sent back an empty answer. Try again."
        }
        AiProvider.CLAUDE -> if (reason == "max_tokens") "Claude ran out of room before answering. Try a shorter question."
        else "Claude sent back an empty answer. Try again."
    }

    /** Models that accept server-side fallback when a safety check declines a request. */
    fun claudeFallbackSupported(model: String): Boolean =
        model in setOf("claude-sonnet-5-5", "claude-opus-5-5", "claude-opus-5", "claude-fable-5-1", "claude-fable-5-2")

    private fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)

    // ---------------- responses ----------------

    /** The answer text, or an [AiException] that explains in plain words why there is none. */
    fun parseGemini(body: String): String {
        val root = parseObject(body)
        val candidates = root["candidates"] as? List<*>
        val first = candidates?.firstOrNull() as? Map<*, *>
        if (first == null) {
            val reason = (root["promptFeedback"] as? Map<*, *>)?.get("blockReason") as? String
            throw AiException(
                if (reason != null) "Gemini wouldn't answer that (${reason.lowercase(Locale.US)}). Try asking another way."
                else "Gemini sent back an empty answer. Try again."
            )
        }
        val parts = (first["content"] as? Map<*, *>)?.get("parts") as? List<*>
        val text = parts.orEmpty().mapNotNull { p ->
            val m = p as? Map<*, *> ?: return@mapNotNull null
            if (m["thought"] == true) null else m["text"] as? String
        }.joinToString("").trim()
        if (text.isNotEmpty()) return text
        val finish = first["finishReason"] as? String
        throw AiException(
            when (finish) {
                "SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY" ->
                    "Gemini wouldn't answer that for safety reasons. Try asking another way."
                "RECITATION" -> "Gemini stopped because the answer would copy protected text."
                "MAX_TOKENS" -> "Gemini ran out of room before answering. Try a shorter question."
                else -> "Gemini sent back an empty answer. Try again."
            }
        )
    }

    fun parseClaude(body: String): String {
        val root = parseObject(body)
        if (root["stop_reason"] == "refusal") {
            throw AiException("Claude declined to answer that. Try asking another way.")
        }
        val content = root["content"] as? List<*>
        val text = content.orEmpty().mapNotNull { b ->
            val m = b as? Map<*, *> ?: return@mapNotNull null
            if (m["type"] == "text") m["text"] as? String else null
        }.joinToString("").trim()
        if (text.isEmpty()) {
            if (root["stop_reason"] == "max_tokens") throw AiException("Claude ran out of room before answering. Try a shorter question.")
            throw AiException("Claude sent back an empty answer. Try again.")
        }
        return text
    }

    fun parse(provider: AiProvider, body: String): String =
        when (provider) { AiProvider.GEMINI -> parseGemini(body); AiProvider.CLAUDE -> parseClaude(body) }

    /**
     * 4.2.5: the service's own error message and status ("RESOURCE_EXHAUSTED: …"), key masked, or null.
     * 4.4.1: kept to [max] characters (600, not 160): Google's 429 text names the quota ("limit: 0" or "limit: 10")
     * after its first 160 characters, and [TtsBilling] needs that part to tell a rate limit from no quota at all.
     */
    fun errorDetail(body: String?, apiKey: String? = null, max: Int = DETAIL_MAX): String? = runCatching {
        val err = parseObject(body ?: "")["error"] as? Map<*, *>
        listOfNotNull(err?.get("status") as? String, (err?.get("message") as? String)?.trim()).joinToString(": ").takeIf { it.isNotEmpty() }
    }.getOrNull()?.let { redact(if (it.length > max) it.take(max - 1) + "…" else it, apiKey) }

    const val DETAIL_MAX = 600

    /** 4.4.1: Google's "limit: 0": this key has no quota at all for the model (not a rate limit that passes). */
    fun quotaZero(text: String?): Boolean = text != null && Regex("limit:\\s*0\\b").containsMatchIn(text.lowercase(Locale.US))

    /** Plain-English explanation of an HTTP error, never including the key. */
    fun errorMessage(provider: AiProvider, code: Int, body: String?, apiKey: String? = null): String {
        val detail = runCatching {
            val err = parseObject(body ?: "")["error"] as? Map<*, *>
            (err?.get("message") as? String)?.trim()
        }.getOrNull()
        val lower = detail?.lowercase(Locale.US) ?: ""
        val name = provider.label
        val friendly = when {
            lower.contains("api key not valid") || lower.contains("api_key_invalid") || code == 401 ->
                "$name didn't accept your key. Check it in Settings, or make a new one."
            code == 403 && provider == AiProvider.GEMINI && lower.contains("location") ->
                "Gemini isn't available in your country yet. Try Anthropic Claude instead."
            code == 403 && (lower.contains("billing") || lower.contains("credit")) ->
                "Your $name account needs credit or billing set up before it can answer."
            code == 403 -> "Your $name key isn't allowed to do this. Check the key's permissions."
            // 4.4.1: a 429 is a rate limit (Google's own 429 text always says "check your plan and billing details"),
            // so it never says billing, unless the quota is 0 (the key can't use this model at all).
            code == 429 && quotaZero(lower) ->
                "Your $name key has no quota for this model (limit 0). It needs billing set up on your Google account, or another model."
            code == 429 -> "You've hit your $name limit for now. Wait a minute and try again."
            code == 402 || lower.contains("credit balance") || lower.contains("billing") ->
                "Your $name account needs credit or billing set up before it can answer."
            code == 429 || lower.contains("quota") || lower.contains("resource_exhausted") ->
                "You've hit your $name limit for now. Wait a minute and try again, or check your plan's quota."
            code == 404 -> "$name doesn't know the model name in Settings. Check it, or put back the default."
            code == 413 -> "That photo was too big to send. Try another one."
            code == 529 || code == 503 -> "$name is busy right now. Try again in a moment."
            code >= 500 -> "$name had a problem on its side (error $code). Try again in a moment."
            code == 400 -> "$name couldn't use that request" + (detail?.let { ": ${clip(it)}" } ?: ".")
            else -> "$name answered with error $code" + (detail?.let { ": ${clip(it)}" } ?: ".")
        }
        return redact(friendly, apiKey)
    }

    private fun clip(s: String) = if (s.length > 160) s.take(157) + "…" else s

    /** Makes sure a key can never appear in text shown on screen or in a log. */
    fun redact(text: String, apiKey: String?): String {
        val k = apiKey?.trim()
        return if (k.isNullOrEmpty() || k.length < 6) text else text.replace(k, maskKey(k))
    }

    /** Shows only the start and end of a secret, like "AIza…x9Q2". */
    fun maskKey(key: String): String {
        val k = key.trim()
        return if (k.length <= 10) "••••" else k.take(4) + "…" + k.takeLast(4)
    }

    private fun parseObject(body: String): Map<*, *> =
        Json.parse(body) as? Map<*, *> ?: throw AiException("The AI sent back something unexpected. Try again.")
}

/** A small, strict JSON reader and writer (maps, lists, strings, numbers, booleans, null). */
object Json {

    fun write(v: Any?): String = StringBuilder().also { write(v, it) }.toString()

    private fun write(v: Any?, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(v, sb)
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Number -> {
                val d = v.toDouble()
                require(!d.isNaN() && !d.isInfinite()) { "bad number" }
                sb.append(if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString())
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    quote(k.toString(), sb)
                    sb.append(':')
                    write(value, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(item, sb)
                }
                sb.append(']')
            }
            else -> quote(v.toString(), sb)
        }
    }

    private fun quote(s: String, sb: StringBuilder) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ' || c == ' ' || c == ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    /** Parses JSON text. Numbers come back as Long when whole, otherwise Double. */
    fun parse(text: String): Any? {
        val p = Reader(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) throw AiException("The AI sent back something unexpected. Try again.")
        return v
    }

    private class Reader(val s: String) {
        var i = 0

        fun fail(): Nothing = throw AiException("The AI sent back something unexpected. Try again.")

        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }

        fun value(depth: Int): Any? {
            if (depth > 64 || i >= s.length) fail()
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> num()
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail()
            i += word.length
            return v
        }

        fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail()
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail()
                i++; ws()
                m[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail()
                when (s[i++]) { ',' -> continue; '}' -> return m; else -> fail() }
            }
        }

        fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                ws()
                l += value(depth + 1)
                ws()
                if (i >= s.length) fail()
                when (s[i++]) { ',' -> continue; ']' -> return l; else -> fail() }
            }
        }

        fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail()
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) fail()
                        when (s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail()
                                sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail())
                                i += 4
                            }
                            else -> fail()
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        fun num(): Number {
            val start = i
            if (i < s.length && s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(start, i)
            if (t.isEmpty() || t == "-") fail()
            return t.toLongOrNull() ?: t.toDoubleOrNull() ?: fail()
        }
    }
}

/**
 * Collects server-sent event lines ("data: …", blank line ends the event) and hands back each
 * event's data. Comment lines and "event:" names are skipped; the JSON says what it is.
 */
class SseParser {
    private val data = StringBuilder()
    private var has = false

    /** Feed one line without its line break; returns an event's data when a blank line ends it. */
    fun line(raw: String): String? {
        val l = raw.removeSuffix("\r")
        if (l.isEmpty()) return flush()
        if (l.startsWith(":")) return null
        if (l.startsWith("data:")) {
            if (has) data.append('\n')
            data.append(l.removePrefix("data:").removePrefix(" "))
            has = true
        }
        return null
    }

    /** The data of an event the stream ended in the middle of, if any. */
    fun flush(): String? {
        if (!has) return null
        val s = data.toString()
        data.setLength(0)
        has = false
        return s
    }
}

/**
 * Cuts streamed answer text into sentences, so each can be spoken the moment it's complete. A
 * sentence ends at . ! ? … followed by a space or line break (not "Dr. " or "e.g. "), at a line
 * break, or after CJK end punctuation. Very long runs without an end are cut at a comma.
 */
class SentenceSplitter(private val softLimit: Int = 200) {
    private val buf = StringBuilder()

    fun feed(delta: String): List<String> {
        buf.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val end = boundary() ?: break
            val sentence = buf.substring(0, end).trim()
            buf.delete(0, end)
            if (sentence.any { it.isLetterOrDigit() }) out += sentence
        }
        if (buf.length > softLimit) {
            val window = buf.substring(0, softLimit)
            val cut = listOf(", ", "; ", ": ", " - ", " ").map { window.lastIndexOf(it) }.firstOrNull { it > softLimit / 2 }
            if (cut != null) {
                val piece = buf.substring(0, cut + 1).trim()
                buf.delete(0, cut + 1)
                if (piece.isNotEmpty()) out += piece
            }
        }
        return out
    }

    /** Whatever is left when the answer is complete. */
    fun flush(): String? {
        val rest = buf.toString().trim()
        buf.setLength(0)
        return rest.takeIf { r -> r.any { it.isLetterOrDigit() } }
    }

    private fun boundary(): Int? {
        var i = 0
        while (i < buf.length) {
            val c = buf[i]
            if (c == '\n') { if (i > 0) return i + 1; i++; continue }
            if (c == '。' || c == '！' || c == '？') return i + 1
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                var j = i + 1
                while (j < buf.length && buf[j] in CLOSERS) j++
                if (j >= buf.length) return null // wait: the next delta may continue it
                if (buf[j] == ' ' || buf[j] == '\n') {
                    if (c == '.' && abbreviation(i)) { i = j; continue }
                    return j
                }
            }
            i++
        }
        return null
    }

    private fun abbreviation(dot: Int): Boolean {
        var k = dot - 1
        while (k >= 0 && (buf[k].isLetter() || buf[k] == '.')) k--
        val word = buf.substring(k + 1, dot).lowercase(Locale.ROOT)
        return word.length == 1 || word in ABBREV
    }

    private companion object {
        const val CLOSERS = "\"')]”’"
        val ABBREV = setOf("mr", "mrs", "ms", "dr", "st", "vs", "e.g", "i.e", "etc", "no", "jr", "sr", "approx", "fig", "mt")
    }
}
