package com.zdycomp.p3companion

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory

/**
 * Sends one question to Gemini or Claude and returns the answer text. Blocking: call it from a
 * background thread. Every failure becomes an [AiException] with a message for people.
 *
 * [askStreaming] (3.1) reads the answer as it's written, so the first sentence can be spoken
 * straight away; it falls back to [ask] when the service won't stream.
 *
 * 4.3.0, faster answers: a connection whose answer was read to the end goes back to Android's pool instead of being
 * closed ([KeepAlive]), so the next request (speech, chat, voice) skips the TCP and TLS setup; [warmUp] opens one
 * when a voice turn starts; voice turns and transcription ask for no thinking ([Thinking]).
 */
object AiClient {

    private const val TIMEOUT_MS = 60_000

    /**
     * 4.3.0: Gemini models that refused a thinkingConfig in this run. 4.5.0: what they get instead ([Thinking.fallback]:
     * "low" after a refused "minimal", then nothing), by model id.
     */
    private val thinkingAfterRefusal = java.util.concurrent.ConcurrentHashMap<String, Map<String, Any?>>()
    private val NONE = emptyMap<String, Any?>()

    /** The thinking setting to send for [model] ([Thinking.config], Fine-tuning A5), or what it takes after a refusal. */
    fun thinkingFor(model: String): Map<String, Any?>? =
        thinkingAfterRefusal[model.lowercase()]?.let { if (it === NONE || it.isEmpty()) null else it } ?: Thinking.config(model, Tuning.now[Knob.A5])

    /** A model refused [sent]: what it gets from now on (this run). */
    private fun refusedThinking(model: String, sent: Map<String, Any?>?): Map<String, Any?>? {
        val next = Thinking.fallback(sent)
        thinkingAfterRefusal[model.lowercase()] = next ?: NONE
        return next
    }

    /** 4.5.0: the last Claude stream's prompt-cache counts ("cache read 3120 tokens"), for the AI log line. */
    @Volatile var lastClaudeCache: String? = null

    @Volatile private var warmedAt = 0L
    @Volatile private var claudeWarmedAt = 0L

    /**
     * 4.4.0: the connection pool's identity. Android pools HTTPS connections per socket factory, so a new factory means
     * new connections: after [KeepAlive.STALE_MS] with no request (a pooled connection the network may have dropped)
     * the next request gets a new factory and so a fresh connection, and the warm-up's connection is the one reused.
     * 4.4.1: one factory and one idle clock per host ([KeepAlive.HostClock]): 4.4.0 shared one clock, so Gemini's traffic
     * kept an idle Anthropic connection "fresh" and the warm-up (which never stamped the clock) was thrown away.
     */
    private object Pool {
        private class Host(@Volatile var factory: SSLSocketFactory?, val clock: KeepAlive.HostClock = KeepAlive.HostClock())
        private val hosts = java.util.concurrent.ConcurrentHashMap<String, Host>()

        private fun fresh(): SSLSocketFactory? = runCatching { SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory }.getOrNull()

        private fun host(name: String) = hosts.getOrPut(name) { Host(null) }

        fun forRequest(name: String): SSLSocketFactory? {
            val h = host(name)
            synchronized(h) {
                if (h.factory == null || h.clock.renew(System.currentTimeMillis(), Tuning.ms(Knob.A7))) h.factory = fresh()
                return h.factory
            }
        }

        /** Whether the next request to [name] would go out on a pooled connection (one that may have been dropped). */
        fun wouldReuse(name: String): Boolean {
            val h = hosts[name] ?: return false
            synchronized(h) { return h.factory != null && !h.clock.isStale(System.currentTimeMillis(), Tuning.ms(Knob.A7)) }
        }

        fun rotate(name: String) { val h = host(name); synchronized(h) { h.factory = fresh(); h.clock.used(System.currentTimeMillis()) } }

        fun used(name: String) { host(name).clock.used(System.currentTimeMillis()) }
    }

    private fun usePool(conn: HttpsURLConnection) { Pool.forRequest(conn.url.host)?.let { conn.sslSocketFactory = it } }

    /**
     * 4.3.0: opens a pooled connection to Gemini in the background (a GET with no key; the answer is read and dropped)
     * so the first request of a voice turn needn't pay the TLS handshake. At most once a minute.
     * 4.4.0: called when the mic opens, for each service the turn will use ([claude]: Anthropic's host too); it runs on
     * its own thread (4.3.0 ran it on the watchdog thread, where a slow warm-up could hold back a request's time limit).
     * 4.4.1: at most once per [KeepAlive.WARM_EVERY_MS] (the stale limit, not a minute), and its connection's clock is
     * stamped when its answer was read, so the turn's request reuses it.
     */
    fun warmUp(gemini: Boolean = true, claude: Boolean = false) {
        val now = System.currentTimeMillis()
        val urls = ArrayList<String>()
        val every = Tuning.ms(Knob.A7)
        if (gemini && KeepAlive.warmDue(warmedAt, now, every)) { warmedAt = now; urls += KeepAlive.WARM_URL }
        if (claude && KeepAlive.warmDue(claudeWarmedAt, now, every)) { claudeWarmedAt = now; urls += KeepAlive.CLAUDE_WARM_URL }
        for (u in urls) warmers.execute {
            var conn: HttpsURLConnection? = null
            var clean = false
            try {
                conn = URL(u).openConnection() as HttpsURLConnection
                usePool(conn)
                conn.requestMethod = "GET"
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.useCaches = false
                val code = conn.responseCode
                (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() }
                clean = true
                Pool.used(conn.url.host)
            } catch (_: Exception) {
            } finally {
                if (!clean) conn?.disconnect()
            }
        }
    }

    private val warmers = java.util.concurrent.Executors.newFixedThreadPool(2) { r -> Thread(r, "p3-ai-warm").apply { isDaemon = true } }

    /** 4.4.0: Claude models that refused output_config.effort in this run; they're asked without it. */
    private val noEffort = java.util.Collections.synchronizedSet(HashSet<String>())

    /** The effort to send a Claude voice turn on [model], unless it refused one before. */
    fun effortFor(model: String): String? = if (model.lowercase() in noEffort) null else ClaudeEffort.forVoice(model, Tuning.now[Knob.A6])

    /** 4.5.0: Claude's caching (A13) and thinking (A12) for a voice turn; thinking off only with an effort sent (high or below). */
    private fun claudeOpts(o: AiOptions, gemini: Boolean): AiOptions = if (gemini) o else
        o.copy(claudeCache = Tuning.on(Knob.A13), claudeThinkingOff = Tuning.now[Knob.A12] == 1 && o.effort != null)

    /** Closes [conn] for good only when it can't be reused ([KeepAlive.reusable]); otherwise it goes back to the pool. */
    private fun done(conn: HttpsURLConnection?, reusable: Boolean) {
        if (conn != null && !reusable) runCatching { conn.disconnect() }
    }

    /** Streaming didn't work for a reason a plain request may not share. [thinkingRefused]: the 400 was about thinking. */
    private class StreamUnsupported(message: String, val thinkingRefused: Boolean = false, val effortRefused: Boolean = false) : IOException(message)

    fun ask(
        provider: AiProvider,
        apiKey: String,
        model: String,
        system: String,
        turns: List<AiTurn>,
        imageJpeg: ByteArray? = null,
        fast: Boolean = false,
        /** 4.5.0: a hard limit for the whole request (0: none). */
        limitMs: Long = 0,
    ): String {
        val thinking = if (fast && provider == AiProvider.GEMINI) thinkingFor(model) else null
        val effort = if (fast && provider == AiProvider.CLAUDE) effortFor(model) else null
        val req = AiWire.build(provider, apiKey, model, system, turns, imageJpeg, opts = AiOptions(thinking = thinking, effort = effort))
        var (code, body) = post(req, provider, apiKey, limitMs)
        if ((thinking != null && Thinking.refused(code, body)) || (effort != null && ClaudeEffort.refused(code, body))) {
            val next = if (thinking != null) refusedThinking(model, thinking) else { noEffort += model.lowercase(); null }
            val again = post(AiWire.build(provider, apiKey, model, system, turns, imageJpeg, opts = AiOptions(thinking = next)), provider, apiKey, limitMs)
            code = again.first; body = again.second
        }
        if (code !in 200..299) throw AiException(AiWire.errorMessage(provider, code, body, apiKey), code, AiWire.errorDetail(body, apiKey))
        return AiWire.parse(provider, body)
    }

    /** 4.0: an answer that may be words, the app functions the model chose, or both. */
    class Answer(val text: String, val calls: List<FnCall>)

    /**
     * 4.0 simple commands: a voice-chat turn with the app's functions (AUTO). Streams the words to [onText] like
     * [askStreaming]; function calls come back in [Answer.calls] (an answer may be only calls). 4.4.0: [provider]
     * Claude sends the same functions as Claude tools (Messages API tool use) at low effort; Gemini as before.
     */
    fun askWithTools(
        apiKey: String, model: String, system: String, turns: List<AiTurn>,
        onCall: (FnCall) -> Unit = {}, image: ByteArray? = null, functions: List<Map<String, Any?>>? = null,
        audio: Pair<ByteArray, String>? = null, fast: Boolean = true, provider: AiProvider = AiProvider.GEMINI,
        /** 4.5.0: Fine-tuning A10: give up when nothing new came for this long (0: no limit). */
        limitMs: Long = 0, onText: (String) -> Unit,
    ): Answer {
        val calls = ArrayList<FnCall>()
        var got = false
        val gemini = provider == AiProvider.GEMINI
        var opts = claudeOpts(AiOptions(functions = functions, thinking = if (fast && gemini) thinkingFor(model) else null, audio = if (gemini) audio else null,
            effort = if (fast && !gemini) effortFor(model) else null), gemini)
        return try {
            val text = try {
                stream(provider, apiKey, model, system, turns, tools = true, onCall = { calls += it; onCall(it) }, image = image, opts = opts, limitMs = limitMs) { got = true; onText(it) }
            } catch (e: StreamUnsupported) {
                // 4.3.0: a model that refuses the thinking (4.4.0: or effort) setting is asked once more without it, and remembered.
                if (got || calls.isNotEmpty()) throw e
                if (opts.thinking != null && e.thinkingRefused) opts = opts.copy(thinking = refusedThinking(model, opts.thinking))
                else if (opts.claudeThinkingOff && e.thinkingRefused) opts = opts.copy(claudeThinkingOff = false)
                else if (opts.effort != null && e.effortRefused) { noEffort += model.lowercase(); opts = opts.copy(effort = null, claudeThinkingOff = false) }
                else throw e
                stream(provider, apiKey, model, system, turns, tools = true, onCall = { calls += it; onCall(it) }, image = image, opts = opts, limitMs = limitMs) { got = true; onText(it) }
            }
            Answer(text, calls)
        } catch (e: StreamUnsupported) {
            if (got || calls.isNotEmpty()) throw AiException(AiWire.redact("${provider.label} stopped in the middle of the answer.", apiKey))
            val req = AiWire.build(provider, apiKey, model, system, turns, image, tools = true, opts = opts.copy(thinking = null, effort = null, claudeThinkingOff = false))
            val (code, body) = post(req, provider, apiKey, limitMs)
            if (code !in 200..299) throw AiException(AiWire.errorMessage(provider, code, body, apiKey), code, AiWire.errorDetail(body, apiKey))
            val found = if (gemini) AiWire.parseGeminiCalls(body) else AiWire.parseClaudeCalls(body)
            val text = when {
                !gemini -> AiWire.parseClaudeText(body).also { if (it.isEmpty() && found.isEmpty()) AiWire.parseClaude(body) }
                found.isNotEmpty() -> runCatching { AiWire.parseGemini(body) }.getOrDefault("")
                else -> AiWire.parseGemini(body)
            }
            if (text.isNotEmpty()) onText(text)
            Answer(text, found)
        }
    }

    // ---------------- 4.0: Gemini's model list ----------------

    /** Every model this key can see (up to three pages). */
    fun listModels(apiKey: String): List<GeminiVoice.Model> {
        val out = ArrayList<GeminiVoice.Model>()
        var token: String? = null
        repeat(3) {
            val (code, body) = get(GeminiVoice.modelsRequest(apiKey, token), AiProvider.GEMINI, apiKey)
            if (code !in 200..299) throw AiException(AiWire.errorMessage(AiProvider.GEMINI, code, body, apiKey), code)
            val (page, next) = GeminiVoice.parseModels(body)
            out += page
            token = next ?: return out
        }
        return out
    }

    /**
     * Reads the model list (at most once a week unless [force]) and keeps the chat model (4.7.0: gemini-4-hydrogen when
     * the key has it, else the newest current Flash) and the speech model in [prefs]. Returns a line for people.
     * Blocking; never logs the key. 4.7.0: a saved automatic model that Google has deprecated is read again at once.
     */
    fun refreshGeminiModels(prefs: Prefs, force: Boolean = false): String? {
        val key = prefs.aiKey(AiProvider.GEMINI) ?: return null
        val now = System.currentTimeMillis()
        if (!force && !modelsStale(prefs.geminiTextAuto, prefs.geminiSttAuto, prefs.geminiTranscribeKnown, prefs.geminiModelsAt, now))
            return prefs.geminiModelsReport
        return try {
            val models = listModels(key)
            val text = GeminiVoice.pickText(models)
            val tts = GeminiVoice.pickTts(models)
            // 4.4.0: the fastest suitable model writes down speech (a current Flash-Lite when the key has one, else the chat model).
            val stt = GeminiVoice.pickLite(models) ?: text
            if (text != null) prefs.geminiTextAuto = text
            if (stt != null) prefs.geminiSttAuto = stt
            if (tts != null) prefs.geminiTtsAuto = tts
            // 4.5.0: Gemini's own transcription model, tried first for the glasses' mic (Flash-Lite after it).
            val tr = GeminiVoice.pickTranscribe(models)
            prefs.geminiTranscribeAuto = tr
            prefs.geminiModelsAt = now
            val line = "${models.size} models: chat ${text ?: "no current chat model found (using ${AiProvider.GEMINI.defaultModel})"}, writing down speech ${tr?.let { "$it, then " } ?: ""}${stt ?: "built-in"}, voice ${tts ?: "no speech model found"}"
            prefs.geminiModelsReport = line
            line
        } catch (e: AiException) {
            prefs.geminiModelsReport = "Couldn't read the model list: ${e.message}"
            null
        }
    }

    private const val MODELS_EVERY_MS = 7L * 24 * 3600 * 1000

    /**
     * 4.7.0: whether the model list must be read again: never read, or read before 4.7.0's migration (time 0), a week
     * old, or a saved automatic model (chat or writing down speech) that Google has deprecated. Pure; JVM-tested.
     */
    fun modelsStale(textAuto: String?, sttAuto: String?, transcribeKnown: Boolean, modelsAt: Long, now: Long): Boolean =
        textAuto == null || sttAuto == null || !transcribeKnown || modelsAt <= 0L || now - modelsAt >= MODELS_EVERY_MS || now < modelsAt ||
            GeminiVoice.deprecated(textAuto) || GeminiVoice.deprecated(sttAuto)

    /** A Gemini model that's gone (404) when the app picked it: read the list again and say whether a new one was found. */
    fun modelGone(e: Throwable, prefs: Prefs): Boolean {
        if (e !is AiException || e.httpCode != 404 || prefs.aiModelTyped(AiProvider.GEMINI) != null) return false
        val before = prefs.geminiTextAuto to prefs.geminiSttAuto
        refreshGeminiModels(prefs, force = true)
        return (prefs.geminiTextAuto != null && prefs.geminiTextAuto != before.first) || (prefs.geminiSttAuto != null && prefs.geminiSttAuto != before.second)
    }

    // ---------------- 4.0: Gemini's voice ----------------

    /**
     * Speaks [text] with Gemini's voice: a streamed request whose audio pieces go to [onAudio] as they
     * arrive (16-bit PCM). If the stream isn't accepted, one plain request is made instead. [cancelled]
     * stops reading early. Blocking.
     */
    fun speakGemini(apiKey: String, model: String, text: String, voice: String, languageTag: String, cancelled: () -> Boolean, onAudio: (GeminiVoice.Audio) -> Unit) {
        val req = GeminiVoice.ttsRequest(apiKey, model, text, voice, languageTag, stream = true)
        var conn: HttpsURLConnection? = null
        var got = false
        var reusable = false
        try {
            conn = open(req)
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code == 405 || code == 415 || code == 501) { speakGeminiUnary(apiKey, model, text, voice, languageTag, onAudio); return }
                throw AiException(AiWire.errorMessage(AiProvider.GEMINI, code, body, apiKey), code, AiWire.errorDetail(body, apiKey))
            }
            val type = conn.contentType?.lowercase() ?: ""
            if (!type.contains("event-stream")) {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                reusable = true
                onAudio(GeminiVoice.parseUnary(body))
                return
            }
            val sse = SseParser()
            fun handle(data: String) {
                for (ev in GeminiVoice.parseStreamEvent(data)) when (ev) {
                    is GeminiVoice.Event.Chunk -> { got = true; onAudio(ev.audio) }
                    is GeminiVoice.Event.Failed -> throw AiException(AiWire.redact(ev.message, apiKey))
                    is GeminiVoice.Event.Stop -> {}
                }
            }
            var ended = false
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                while (!cancelled()) {
                    val line = r.readLine() ?: run { ended = true; null } ?: break
                    sse.line(line)?.let { handle(it) }
                }
            }
            reusable = KeepAlive.reusable(bodyRead = ended, cancelled = cancelled(), timedOut = false, failed = false)
            if (reusable) Pool.used(conn.url.host)
            if (!cancelled()) sse.flush()?.let { handle(it) }
            if (!got && !cancelled()) throw AiException("Gemini's voice sent back no audio.")
        } catch (e: AiException) {
            throw e
        } catch (e: IOException) {
            reusable = false
            throw netError(e, AiProvider.GEMINI, apiKey)
        } finally {
            done(conn, reusable)
        }
    }

    private fun speakGeminiUnary(apiKey: String, model: String, text: String, voice: String, languageTag: String, onAudio: (GeminiVoice.Audio) -> Unit) {
        val req = GeminiVoice.ttsRequest(apiKey, model, text, voice, languageTag, stream = false)
        val (code, body) = post(req, AiProvider.GEMINI, apiKey)
        if (code !in 200..299) throw AiException(AiWire.errorMessage(AiProvider.GEMINI, code, body, apiKey), code, AiWire.errorDetail(body, apiKey))
        onAudio(GeminiVoice.parseUnary(body))
    }

    /**
     * 3.7: transcribes a WAV clip of the glasses' own mic with Gemini ([AiWire.TRANSCRIBE_MODEL]). Null
     * when nothing was said. Blocking.
     */
    // ---------------- 4.2: requests the features need ----------------

    private fun geminiPost(apiKey: String, model: String, body: String): String {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("Add your Google Gemini key first.")
        val req = AiHttpRequest(AiWire.GEMINI_BASE + AiWire.cleanModel(model, AiProvider.GEMINI) + ":generateContent",
            listOf("x-goog-api-key" to key, "Content-Type" to "application/json"), body)
        val (code, resp) = post(req, AiProvider.GEMINI, apiKey)
        if (code !in 200..299) throw AiException(AiWire.errorMessage(AiProvider.GEMINI, code, resp, apiKey), code)
        return resp
    }

    /** A question answered with Google Search grounding; the cited sites come back too. */
    fun askSearch(apiKey: String, model: String, system: String, question: String): Pair<String, List<String>> {
        val body = geminiPost(apiKey, model, FeatureWire.searchBody(system, listOf(AiTurn(true, question))))
        val sites = runCatching { (Json.parse(body) as? Map<*, *>)?.let { WebAnswers.sources(it) } }.getOrNull().orEmpty()
        return AiWire.parseGemini(body) to sites
    }

    /**
     * 4.2.5: [timeoutMs] (> 0) is a hard limit for the whole request: connecting, sending and the answer. Past it the
     * connection is closed and an [AiException] with [GeminiStt.TIMEOUT_CODE] is thrown (the app's own code, not an
     * HTTP status from Google). 4.4.0: the answer is capped for [audioMs] of speech ([SttPlan.maxOutputTokens]) and
     * [stages] gets one line per request: bytes sent, when the upload ended, when Google's headers came, when the body
     * was read, and the finish reason and token counts ("STOP, 9 out, 0 thinking"), so a stall shows where it is.
     */
    fun transcribe(apiKey: String, wav: ByteArray, languageName: String, model: String = AiWire.TRANSCRIBE_MODEL, mime: String = "audio/wav",
                   timeoutMs: Long = 0, audioMs: Long = 0, vocabulary: List<String> = SttPlan.VOCABULARY, stages: ((String) -> Unit)? = null): String? {
        // 4.3.0: no thinking for transcription (0.3-1.5 s less on models that think by default). 4.5.0: always the lowest
        // level the model takes, whatever Fine-tuning A5 says for answers.
        val thinking = thinkingAfterRefusal[model.lowercase()]?.let { if (it.isEmpty()) null else it } ?: Thinking.config(model)
        // 4.4.1: room for the model's thinking on top of the words when thinking can't be turned off ("MAX_TOKENS, 0 out").
        // 4.7.0: hydrogen's lowest level is "low", which gets more room than "minimal" (SttPlan.thinkingRoom).
        val cap = SttPlan.transcriptCap(audioMs, thinking, model)
        val t0 = System.currentTimeMillis()
        val timing = Timing()
        val notes = ArrayList<String>()
        fun left(): Long = if (timeoutMs > 0) timeoutMs - (System.currentTimeMillis() - t0) else 0L
        val req = AiWire.geminiTranscribe(apiKey, wav, languageName, model, mime, thinking, cap, vocabulary)
        var (code, body) = try {
            postHedged(req, apiKey, timeoutMs, timing, notes)
        } catch (e: AiException) {
            stages?.invoke("$model: " + (notes.joinToString("; ").takeIf { it.isNotEmpty() }?.let { "$it; " } ?: "") + timing.line() + ", ${e.message}")
            throw e
        }
        if (thinking != null && Thinking.refused(code, body)) {
            val next = refusedThinking(model, thinking)
            val rest = left()
            if (timeoutMs > 0 && rest <= 0) throw tooSlow(AiProvider.GEMINI, timeoutMs)
            val again = post(AiWire.geminiTranscribe(apiKey, wav, languageName, model, mime, next, SttPlan.transcriptCap(audioMs, next, model), vocabulary),
                AiProvider.GEMINI, apiKey, rest, timing)
            code = again.first; body = again.second
        }
        stages?.invoke("$model, ${(wav.size + 1023) / 1024} KB $mime, cap $cap tokens: " + (notes.joinToString("; ").takeIf { it.isNotEmpty() }?.let { "$it; " } ?: "") +
            timing.line() + ", HTTP $code" + (AiWire.transcriptMeta(body)?.let { ", $it" } ?: ""))
        if (code !in 200..299) throw AiException(AiWire.errorMessage(AiProvider.GEMINI, code, body, apiKey), code, AiWire.errorDetail(body, apiKey))
        return AiWire.parseTranscript(body)
    }

    /**
     * 4.4.1: a request that may have gone out on a dead pooled connection. A non-streamed generateContent sends its
     * headers only when the whole answer is ready, so "no headers yet" is normal while Gemini works and the first
     * request is never closed for it (4.4.0 closed it 3.5 s after connecting, counting connect and upload, and the
     * retry had too little time left). Instead, when the request reused a pooled connection and no headers came
     * [KeepAlive.GUARD_MS] after its upload ended, the same request goes out once more on a fresh connection, and the
     * first answer from either is used (the other is closed). [timing] is the first request's; [notes] says what happened.
     */
    private fun postHedged(req: AiHttpRequest, apiKey: String, timeoutMs: Long, timing: Timing, notes: MutableList<String>): Pair<Int, String> {
        val host = runCatching { URL(req.url).host }.getOrDefault("")
        val guard = KeepAlive.headerGuardMs(timeoutMs, Tuning.ms(Knob.A9))
        if (guard <= 0 || !Pool.wouldReuse(host)) return post(req, AiProvider.GEMINI, apiKey, timeoutMs, timing)
        val t0 = System.currentTimeMillis()
        val results = java.util.concurrent.LinkedBlockingQueue<Pair<Int, Result<Pair<Int, String>>>>()
        val conns = java.util.concurrent.atomic.AtomicReferenceArray<HttpsURLConnection?>(2)
        hedgers.execute { results.put(0 to runCatching { post(req, AiProvider.GEMINI, apiKey, timeoutMs, timing) { conns.set(0, it) } }) }
        var started = 1
        var finished = 0
        var hedged = false
        var lastError: Throwable? = null
        while (true) {
            val r = results.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (r != null) {
                finished++
                r.second.onSuccess { v ->
                    if (hedged) notes += (if (r.first == 0) "the first connection answered" else "the fresh connection answered")
                    conns.get(1 - r.first)?.let { c -> runCatching { c.disconnect() } }
                    return v
                }
                lastError = r.second.exceptionOrNull()
                if (finished >= started) throw lastError ?: AiException("Couldn't reach Google Gemini.")
                continue
            }
            if (!hedged && KeepAlive.hedgeNow(timing.sentAt, timing.headersAt, timing.at(), guard)) {
                hedged = true
                val leftMs = timeoutMs - (System.currentTimeMillis() - t0)
                if (leftMs >= KeepAlive.HEDGE_MIN_LEFT_MS) {
                    notes += "no headers ${guard} ms after the upload ended (" + timing.line() + "), asked again on a fresh connection; the first stays open"
                    Pool.rotate(host)
                    val second = Timing()
                    started++
                    hedgers.execute { results.put(1 to runCatching { post(req, AiProvider.GEMINI, apiKey, leftMs, second) { conns.set(1, it) } }) }
                }
            }
        }
    }

    /** 4.4.1: runs the two requests of [postHedged]. */
    private val hedgers = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "p3-ai-hedge").apply { isDaemon = true } }

    /** 4.4.0: when one request's stages happened, in ms from its start. */
    class Timing {
        val start = System.currentTimeMillis()
        @Volatile var sentAt = -1L
        @Volatile var headersAt = -1L
        @Volatile var bodyAt = -1L
        @Volatile var timedOutAt = -1L
        fun at() = System.currentTimeMillis() - start
        fun line(): String = listOfNotNull(
            if (sentAt >= 0) "upload done $sentAt ms" else "upload not done",
            if (headersAt >= 0) "headers $headersAt ms" else "no headers",
            if (bodyAt >= 0) "body $bodyAt ms" else null,
            if (timedOutAt >= 0) "closed by the app's time limit at $timedOutAt ms" else null,
        ).joinToString(", ")
    }

    /**
     * Asks with a streamed answer. [onText] gets each new piece of text on this (background) thread,
     * in order. Returns the whole answer. If the stream can't be used and nothing was received yet,
     * the question is asked again the plain way and [onText] gets the whole answer at once.
     */
    fun askStreaming(
        provider: AiProvider,
        apiKey: String,
        model: String,
        system: String,
        turns: List<AiTurn>,
        image: ByteArray? = null,
        search: Boolean = false,
        onSources: ((List<String>) -> Unit)? = null,
        fast: Boolean = false,
        /** 4.5.0: Fine-tuning A10 ([askWithTools]). */
        limitMs: Long = 0,
        onText: (String) -> Unit,
    ): String {
        var got = false
        val thinking = if (fast && provider == AiProvider.GEMINI) thinkingFor(model) else null
        val effort = if (fast && provider == AiProvider.CLAUDE) effortFor(model) else null
        return try {
            try {
                stream(provider, apiKey, model, system, turns, image = image, search = search && provider == AiProvider.GEMINI, onSources = onSources,
                    opts = claudeOpts(AiOptions(thinking = thinking, effort = effort), provider == AiProvider.GEMINI), limitMs = limitMs) { got = true; onText(it) }
            } catch (e: StreamUnsupported) {
                if (got) throw e
                val next = if (thinking != null && e.thinkingRefused) refusedThinking(model, thinking)
                else if (effort != null && e.effortRefused) { noEffort += model.lowercase(); null }
                else throw e
                stream(provider, apiKey, model, system, turns, image = image, search = search && provider == AiProvider.GEMINI, onSources = onSources,
                    opts = AiOptions(thinking = next), limitMs = limitMs) { got = true; onText(it) }
            }
        } catch (e: StreamUnsupported) {
            if (got) throw AiException(AiWire.redact("${provider.label} stopped in the middle of the answer.", apiKey))
            val whole = ask(provider, apiKey, model, system, turns, image, limitMs = limitMs)
            onText(whole)
            whole
        }
    }

    private fun stream(
        provider: AiProvider,
        apiKey: String,
        model: String,
        system: String,
        turns: List<AiTurn>,
        tools: Boolean = false,
        onCall: ((FnCall) -> Unit)? = null,
        image: ByteArray? = null,
        search: Boolean = false,
        onSources: ((List<String>) -> Unit)? = null,
        opts: AiOptions = AiOptions(),
        limitMs: Long = 0,
        onText: (String) -> Unit,
    ): String {
        val req = AiWire.buildStream(provider, apiKey, model, system, turns, tools, image, search, opts)
        val sites = LinkedHashSet<String>()
        var conn: HttpsURLConnection? = null
        var reusable = false
        // 4.5.0: Fine-tuning A10: nothing new (no headers, no words, no call) for [limitMs]: the connection is closed and
        // the turn says so, instead of a minute of silence on a dead mobile connection.
        val lastNews = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val stalled = java.util.concurrent.atomic.AtomicBoolean(false)
        var guard: java.util.concurrent.ScheduledFuture<*>? = null
        try {
            conn = open(req) { c ->
                if (limitMs > 0) guard = watchdogs.scheduleAtFixedRate({
                    if (!stalled.get() && System.currentTimeMillis() - lastNews.get() > limitMs) { stalled.set(true); runCatching { c.disconnect() } }
                }, 250, 250, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            val code = conn.responseCode
            lastNews.set(System.currentTimeMillis())
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                reusable = true
                if (code == 400 || code == 405 || code == 415 || code == 501) throw StreamUnsupported("HTTP $code", Thinking.refused(code, body), ClaudeEffort.refused(code, body))
                throw AiException(AiWire.errorMessage(provider, code, body, apiKey), code)
            }
            val type = conn.contentType?.lowercase() ?: ""
            if (!type.contains("event-stream")) {
                // Some proxies answer a stream request with the whole JSON: use it as is.
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                reusable = true
                val text = runCatching { AiWire.parse(provider, body) }.getOrElse { throw StreamUnsupported("not a stream") }
                onText(text)
                return text
            }
            val sse = SseParser()
            val claude = if (provider == AiProvider.CLAUDE) ClaudeStream() else null
            val sb = StringBuilder()
            var stop: String? = null
            var events = 0
            var calls = 0
            fun handle(data: String) {
                events++
                if (search) runCatching { (Json.parse(data.trim()) as? Map<*, *>)?.let { sites += WebAnswers.sources(it) } }
                for (ev in (claude?.feed(data) ?: AiWire.parseStreamData(provider, data))) when (ev) {
                    is AiWire.StreamEvent.Text -> { lastNews.set(System.currentTimeMillis()); sb.append(ev.text); onText(ev.text) }
                    is AiWire.StreamEvent.Stop -> stop = ev.reason
                    is AiWire.StreamEvent.Failed -> throw AiException(AiWire.redact(ev.message, apiKey))
                    is AiWire.StreamEvent.Call -> { lastNews.set(System.currentTimeMillis()); calls++; onCall?.invoke(ev.call) }
                }
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    sse.line(line)?.let { handle(it) }
                }
            }
            reusable = true
            Pool.used(conn.url.host)
            sse.flush()?.let { handle(it) }
            if (claude != null) lastClaudeCache = AiWire.claudeCacheNote(claude.usage)
            if (events == 0) throw StreamUnsupported("no events")
            if (sites.isNotEmpty()) onSources?.invoke(sites.toList())
            val text = sb.toString().trim()
            if (text.isEmpty() && calls == 0) throw AiException(AiWire.emptyStreamMessage(provider, stop))
            return text
        } catch (e: AiException) {
            throw e
        } catch (e: StreamUnsupported) {
            throw e
        } catch (e: IOException) {
            reusable = false
            if (stalled.get()) throw AiException("${provider.label} sent nothing for ${(limitMs + 999) / 1000} s, so the app gave up " +
                "(Fine-tuning › AI › Give up on an answer after).", GeminiStt.TIMEOUT_CODE)
            throw netError(e, provider, apiKey)
        } finally {
            guard?.cancel(false)
            done(conn, reusable && !stalled.get())
        }
    }

    private fun open(req: AiHttpRequest, timeoutMs: Long = 0, timing: Timing? = null, made: ((HttpsURLConnection) -> Unit)? = null): HttpsURLConnection {
        val conn = URL(req.url).openConnection() as HttpsURLConnection
        usePool(conn)
        made?.invoke(conn)
        conn.requestMethod = "POST"
        val cap = if (timeoutMs > 0) timeoutMs.coerceAtMost(TIMEOUT_MS.toLong()).toInt().coerceAtLeast(1) else 0
        conn.connectTimeout = if (cap > 0) minOf(cap, 5_000) else 20_000
        conn.readTimeout = if (cap > 0) cap else TIMEOUT_MS
        conn.doOutput = true
        conn.useCaches = false
        req.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val bytes = req.body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        timing?.let { it.sentAt = it.at() }
        return conn
    }

    private fun get(req: AiHttpRequest, provider: AiProvider, apiKey: String): Pair<Int, String> {
        var conn: HttpsURLConnection? = null
        var reusable = false
        try {
            conn = URL(req.url).openConnection() as HttpsURLConnection
            usePool(conn)
            conn.requestMethod = "GET"
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.useCaches = false
            req.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            reusable = true
            return code to body
        } catch (e: IOException) {
            throw netError(e, provider, apiKey)
        } finally {
            done(conn, reusable)
        }
    }

    private fun post(req: AiHttpRequest, provider: AiProvider, apiKey: String, timeoutMs: Long = 0, timing: Timing? = null,
                     onConn: ((HttpsURLConnection) -> Unit)? = null): Pair<Int, String> {
        var conn: HttpsURLConnection? = null
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        // 4.2.5: a hard limit for the whole request (the read timeout alone restarts with every byte).
        var watchdog: java.util.concurrent.ScheduledFuture<*>? = null
        var bodyRead = false
        try {
            conn = open(req, timeoutMs, timing) { c ->
                onConn?.invoke(c)
                if (timeoutMs > 0) watchdog = watchdogs.schedule({ timedOut.set(true); timing?.let { it.timedOutAt = it.at() }; runCatching { c.disconnect() } },
                    timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            val code = conn.responseCode
            timing?.let { it.headersAt = it.at() }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            timing?.let { it.bodyAt = it.at() }
            bodyRead = true
            if (timedOut.get()) throw tooSlow(provider, timeoutMs)
            Pool.used(conn.url.host)
            return code to body
        } catch (e: AiException) {
            throw e
        } catch (e: IOException) {
            if (timeoutMs > 0 && (timedOut.get() || e is SocketTimeoutException)) throw tooSlow(provider, timeoutMs)
            throw netError(e, provider, apiKey)
        } finally {
            watchdog?.cancel(false)
            done(conn, KeepAlive.reusable(bodyRead, cancelled = false, timedOut = timedOut.get(), failed = false))
        }
    }

    private fun tooSlow(provider: AiProvider, timeoutMs: Long) =
        AiException("${provider.label} didn't answer within ${(timeoutMs + 999) / 1000} s (the app's own time limit).", GeminiStt.TIMEOUT_CODE)

    /** 4.2.5: closes a request at its hard time limit. */
    private val watchdogs = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "p3-ai-watchdog").apply { isDaemon = true } }

    private fun netError(e: IOException, provider: AiProvider, apiKey: String): AiException = when (e) {
        is UnknownHostException -> AiException("No internet connection. Check Wi-Fi or mobile data and try again.")
        is SocketTimeoutException -> AiException("${provider.label} took too long to answer (over a minute). Try again.")
        is SSLException -> AiException("Couldn't make a secure connection to ${provider.label}. Check the phone's date and network.")
        else -> AiException(AiWire.redact("Couldn't reach ${provider.label}: ${e.message ?: "network error"}.", apiKey))
    }
}
