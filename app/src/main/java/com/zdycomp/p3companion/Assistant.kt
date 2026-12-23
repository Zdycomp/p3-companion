package com.zdycomp.p3companion

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The AI assistant behind the Assistant tab: voice chat, one-shot translation and questions about
 * photos. 4.3.0: Conversation translate (two-way, sessions, background service) was cut. One instance for the whole app, so a conversation survives tab changes.
 *
 * 3.1: every voice-chat sentence first goes through the offline [VoiceCommands] (handled by
 * [commands] in a few milliseconds); AI answers are streamed and spoken sentence by sentence; with
 * "Speak through: Glasses audio (fast)" the call link is only used for the mic and answers play on
 * the media stream; with "Call audio" the link stays up for the whole voice session.
 *
 * Call everything on the main thread; listeners are told about changes there too.
 */
class Assistant private constructor(context: Context, private val prefs: Prefs) {

    enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }
    enum class Mode { CHAT, TRANSLATE, READ_ALOUD }
    enum class Who { YOU, AI, NOTE, ERROR }

    data class Line(val who: Who, val text: String)

    fun interface Listener { fun onAssistantChanged() }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val listeners = mutableSetOf<Listener>()
    val speech = Speech(app, prefs)
    val route: AudioRoute = AudioRoute.get(app, prefs)
    private val glasses = XkGlasses.get(app, prefs)

    /** Runs offline voice commands; set by the activity while it's on screen. */
    var commands: CommandRunner? = null

    // Voice: chat and translation
    @Volatile var phase = Phase.IDLE; private set
    var mode = Mode.CHAT; private set
    var partial: String? = null; private set
    /** Whether the current turn's mic is the glasses'. */
    var throughGlasses = false; private set
    /** 4.4.0: the glasses' data-link mic was asked to start and hasn't sent sound yet (the screen says "starting", not "listening"). */
    var micStarting = false; private set
    val chat = mutableListOf<Line>()
    val translations = mutableListOf<Line>()
    private val history = mutableListOf<AiTurn>()
    private var turn = 0

    /** The last listening problem in full (service and error code), for the screen. */
    var lastVoiceError: String? = null; private set
    /** The last voice timing line ("heard → first audio 640 ms"), for the screen and diagnostics. */
    var lastTiming: String? = null; private set

    private class Pending(val match: Match, val expiresAt: Long)
    private var pendingConfirm: Pending? = null

    // Photo questions
    var photoUri: Uri? = null
    var photoBusy = false; private set
    var photoStatus: String? = null; private set
    var photoQuestion: String? = null; private set
    var photoAnswer: String? = null; private set
    var photoError: String? = null; private set
    private var photoTurn = 0

    init {
        // 3.5: every change of the glasses' call audio goes to the connection log.
        route.log = { glasses.addLog("Voice: $it") }
        // 4.0: which voice speaks, and Gemini's voice timings, too.
        speech.log = { glasses.addLog(it) }
        // 4.0: the newest Gemini models for this key (at most once a week; the key is never logged).
        io.execute { runCatching { AiClient.refreshGeminiModels(prefs)?.let { main.post { glasses.addLog("Gemini models: $it") } } } }
        // The speech engine and the command patterns are ready before the first question.
        speech.warmUp()
        io.execute { runCatching { VoiceCommands.match("warm up") } }
    }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it.onAssistantChanged() }

    fun hasKey(): Boolean = prefs.aiKey() != null

    // ---------------- voice turns ----------------

    /** One spoken question to the AI, answered out loud. Tap again to finish or stop. [hold]: hold to talk (ends on release). */
    fun voiceChat(hold: Boolean = false) = startTurn(Mode.CHAT, hold)

    /** 4.0: the mic's level in dBFS while listening (-120 when quiet or not listening), for the level meter. */
    var micLevelDb = -120.0; private set
    /** 4.0: told about every level change (about 15 times a second) without rebuilding the screen. */
    var levelListener: ((Double) -> Unit)? = null
    /** 4.0: this turn is hold to talk: only letting go ends it. */
    var holding = false; private set
    private var releasedEarly = false

    /** 4.0: hold to talk was let go: the recording ends and is used. */
    fun releaseHold() {
        if (!holding) return
        holding = false
        if (phase != Phase.LISTENING) return
        val end = clipEnd
        // Let go before the mic was ready: the usual end of speech (a pause) ends it instead.
        if (end != null) end() else if (listeningLive) speech.finishListening() else releasedEarly = true
    }

    private fun level(db: Double) {
        micLevelDb = db
        levelListener?.invoke(db)
    }

    /** 4.0: true while the phone's recognizer (not our own recorder) is listening. */
    private var listeningLive = false
    /** 4.0: Gemini speech-to-text failed with no connection; the recognizer listens until this time. */
    private var sttBackoffUntil = 0L

    /** 4.0: Gemini writes down what's said: a Gemini key, the setting on, online, and no recent network failure. */
    fun geminiSttWanted(): Boolean = prefs.aiKey(AiProvider.GEMINI) != null &&
        SystemClock.elapsedRealtime() >= sttBackoffUntil && Net.online(app)

    /** 4.4.0: the model that writes down speech: the newest Flash-Lite found, else the chat Flash, else the built-in one. */
    private fun sttModel(): String = SttPlan.model(Tuning.now[Knob.A4], prefs.geminiTranscribeAuto, prefs.geminiSttAuto, prefs.geminiTextAuto,
        prefs.aiModel(AiProvider.GEMINI), transcribeBroken)

    /** 4.5.0: Gemini's transcription model failed (refused or gone) in this run: Flash-Lite writes it down instead. */
    @Volatile private var transcribeBroken = false

    /** 4.4.0: who answers this turn ([AiRoute]): Claude when its key is saved, else Gemini (Settings › Advanced › Answers from). */
    fun answerProvider(): AiProvider = prefs.aiProvider

    /** 4.4.0: the Device check's assistant step: the next turn's words skip the offline commands and go to the AI. */
    @Volatile var skipOfflineOnce = false

    /** One spoken sentence, translated and spoken in the other language. */
    fun translate(hold: Boolean = false) = startTurn(Mode.TRANSLATE, hold)

    /** What a tap on the glasses or the big button does while a turn is running. */
    fun tapWhileBusy() {
        if (session != null) { sessionTap(); return }
        if (phase == Phase.LISTENING) clipEnd?.invoke() ?: speech.finishListening() else stop()
    }

    private fun log(m: Mode) = when (m) {
        Mode.TRANSLATE -> translations
        else -> chat
    }

    private fun add(list: MutableList<Line>, who: Who, text: String): Line {
        val line = Line(who, text)
        list += line
        while (list.size > 60) list.removeAt(0)
        return line
    }

    /** Adds a note line to the conversation (the full command list, a later answer…). */
    fun note(text: String) { add(chat, Who.NOTE, text); changed() }

    /** The assistant's last answer, for "say that again". */
    fun lastAiLine(): String? = chat.lastOrNull { it.who == Who.AI }?.text

    /** 4.4.0: call audio (SCO) is out of the voice path (silent on every try in the 4.3.0 log): answers play on media audio. */
    private fun throughCallNow() = false

    /** Which mic the current turn listens with, for the log and the timing line. */
    private var micNote: String? = null

    /** A short silence first when the call link was let go a moment ago, so the headset can switch. */
    private fun leadIn(): Long {
        val now = SystemClock.elapsedRealtime()
        if (!throughCallNow() && now - route.releasedAt < 1_200) return 350
        // 4.5.0 (Fine-tuning S2): a few seconds without app audio lets the Bluetooth media link sleep, and waking it can cut
        // the first word: silence first, only then.
        return SpeechPlan.leadIn(now, lastAudioAt, Tuning.ms(Knob.S2))
    }

    /** 4.5.0: when the app last played speech (start or end), for the cold-link lead-in. */
    @Volatile private var lastAudioAt = 0L

    private fun replyTag() = Languages.byName(prefs.replyLanguage).tag

    /** 3.5: the mic the current (or last) question used, in plain words for the Assistant screen. */
    var micInUse: String? = null; private set
    private var routes: List<MicRoute> = emptyList()
    private var routeNow: MicRoute? = null
    private var routeIndex = 0
    private var spp: MicStream? = null

    // ---- 4.5.0: a glasses' mic kept ready between questions (Fine-tuning V17) or started on the key press (V24) ----
    private var parked: MicStream? = null
    private var parkToken = 0

    /** Keeps [s] running for [ms] for the next question; with nobody taking it, it stops. */
    private fun park(s: MicStream, ms: Long, why: String) {
        stopParked()
        if (s.isStopped || ms <= 0) { s.stop(); return }
        parked = s
        val t = ++parkToken
        glasses.addLog("Voice: the glasses' mic stays ready for ${ms / 1000} s ($why)")
        main.postDelayed({ if (t == parkToken && parked === s) { parked = null; s.stop(); glasses.addLog("Voice: the ready glasses' mic was closed (unused)") } }, ms)
    }

    private fun takeParked(): MicStream? {
        val s = parked ?: return null
        parked = null
        parkToken++
        return s.takeIf { !it.isStopped }
    }

    /** Stops a ready mic (live view opens, the glasses drop, Stop). */
    fun stopParked() {
        val s = parked ?: return
        parked = null
        parkToken++
        s.stop()
    }

    /**
     * 4.5.0 (Fine-tuning V24): the tap's key arrived and a question will follow (unless the rear-button check cancels it):
     * the glasses' data-link mic starts now, so its 3.5-4.5 s start-up runs during that check.
     */
    fun startMicOnKey() {
        if (!Tuning.on(Knob.V24) || phase != Phase.IDLE || session != null || parked != null || spp != null) return
        if (micPlan(session = false, log = false).firstOrNull() != MicRoute.GLASSES_SPP) return
        val s = GlassesMicStream(glasses, Tuning.ms(Knob.V1))
        s.start { }
        glasses.addLog("Voice: glasses' mic started on the key press")
        park(s, Tuning.ms(Knob.V1) + 3_000L, "started on the key press")
    }

    /** 4.5.0: the mic stream for a glasses route: the opt-in call audio, or the data link. */
    private fun newStream(r: MicRoute): MicStream =
        if (r == MicRoute.GLASSES_SCO) ScoMicStream(app, route, glasses, Tuning.ms(Knob.V22), Tuning.ms(Knob.V23))
        else GlassesMicStream(glasses, Tuning.ms(Knob.V1))

    /** 4.5.0 (Fine-tuning V20): a short tone when the glasses' mic is live; the recording starts after it. */
    private fun micBeep(): Long {
        if (!Tuning.on(Knob.V20)) return 0L
        runCatching {
            val t = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 60)
            t.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120)
            main.postDelayed({ runCatching { t.release() } }, 400)
        }
        return 250L
    }

    private fun startTurn(m: Mode, hold: Boolean = false) {
        // 4.1: during hands-free voice chat the mic button (or a tap) controls the turn.
        if (session != null && m == Mode.CHAT) { sessionTap(); return }
        if (phase != Phase.IDLE) { tapWhileBusy(); return }
        holding = hold
        holdStartedAt = SystemClock.elapsedRealtime()
        holdParts.clear()
        releasedEarly = false
        listeningLive = false
        micLevelDb = -120.0
        val lines = log(m)
        if (!hasKey() && m == Mode.TRANSLATE) {
            add(lines, Who.ERROR, needKey(voice = true))
            changed(); return
        }
        if (!speech.recognitionAvailable() && !geminiSttWanted()) {
            add(lines, Who.ERROR, "This phone has no speech recognition. Install or turn on Google's speech services.")
            changed(); return
        }
        val my = ++turn
        mode = m
        phase = Phase.LISTENING
        partial = null
        lastVoiceError = null
        micNote = null
        throughGlasses = false
        startStamps()
        // 4.4.0: pooled connections open while the person talks: Gemini (it writes down the glasses' mic) and, when Claude
        // answers, Anthropic too. Connections idle over 10 s are never reused (a dropped one never answered in 4.3.0).
        val gem = prefs.aiKey(AiProvider.GEMINI) != null
        if ((gem || answerProvider() == AiProvider.CLAUDE) && Tuning.on(Knob.A8)) AiClient.warmUp(gemini = gem, claude = hasKey() && answerProvider() == AiProvider.CLAUDE)
        routes = micPlan(session = false, forced = forcedRoute)
        forcedRoute = null
        glasses.addLog("Voice: mics to try: " + routes.joinToString(" → ") { it.label } + "; " +
            AiRoute.line(prefs.answersFrom, gem, prefs.aiKey(AiProvider.CLAUDE) != null))
        changed()
        tryRoute(my, m, 0, null)
    }

    /**
     * 4.4.0: the mics for a question or voice chat ([VoicePlan.micOrder]): the glasses' data-link mic, then the phone.
     * Call audio is never used; live view stays open (the phone's mic listens then).
     */
    private fun micPlan(session: Boolean, forced: MicRoute? = null, log: Boolean = true): List<MicRoute> {
        val ready = glasses.state == XkGlasses.State.READY
        val live = glasses.preview != XkGlasses.Preview.OFF
        val gem = prefs.aiKey(AiProvider.GEMINI) != null
        val d = if (ready) routeDecision(session) else null
        val policyPhone = d?.order == listOf(MicRoute.PHONE) && !live
        if (live) stopParked()
        val order = VoicePlan.micOrder(ready, prefs.useGlassesAudio, gem, prefs.micChoice, policyPhone, forced, live, callAudio = Tuning.now[Knob.V21] == 1)
        if (log && order.first() == MicRoute.PHONE && ready) glasses.addLog("Voice mic: the phone's mic (" +
            VoicePlan.phoneWhy(ready, prefs.useGlassesAudio, gem, prefs.micChoice, live, d?.why) + ")")
        return order
    }

    // ---------------- 4.3.0: stage stamps, the Device check's route, a quiet cancel ----------------

    /** The stage stamps of the current voice turn (plan §2.8). */
    val stamps = VoiceStamps()
    private var keyMarkedAt = 0L

    /** A glasses key or the mic button started this turn: the "key" stamp. Call just before starting the turn. */
    fun markKey() { keyMarkedAt = SystemClock.elapsedRealtime() }

    private fun startStamps() {
        stamps.reset()
        val now = SystemClock.elapsedRealtime()
        stamps.keyAt = if (keyMarkedAt > 0 && now - keyMarkedAt < 2_000) keyMarkedAt else now
        keyMarkedAt = 0L
    }

    private fun stamp(st: VoiceStamps.Stage) = stamps.mark(st, SystemClock.elapsedRealtime())

    /** Logs the stage line once the first audio of a turn plays. */
    private fun stampsDone() {
        stamp(VoiceStamps.Stage.AUDIO)
        glasses.addLog(stamps.line())
    }

    /** 4.3.0: the Device check's voice step: the next turn uses only this mic (then the phone if it fails). */
    @Volatile var forcedRoute: MicRoute? = null

    /**
     * 4.3.0: the rear button's C101 came right after a tap that started a voice turn at once (the speculative tap): that
     * turn is dropped without a word, as if it never started.
     */
    fun cancelQuietly() {
        if (session != null || phase != Phase.LISTENING) return
        turn++
        stopSpp()
        speech.cancelListening()
        phase = Phase.IDLE
        partial = null
        level(-120.0)
        glasses.addLog("Voice: the tap was the rear button's; the turn it started was dropped")
        changed()
    }

    /** The mic the next question starts with. */
    fun plannedMic(): MicRoute = micPlan(session = false, log = false).first()

    /**
     * How the glasses' data-link audio becomes words here: Gemini, or not at all. 4.3.0: piping it into the phone's
     * recognizer was cut (it failed twice: the recognizer ignored the app's audio).
     */
    fun sppMode(): VoiceChoice.SppMode =
        if (prefs.aiKey(AiProvider.GEMINI) != null) VoiceChoice.SppMode.GEMINI else VoiceChoice.SppMode.NONE

    private fun sppLinked() = glasses.state == XkGlasses.State.READY && sppMode() != VoiceChoice.SppMode.NONE

    /** 3.7: a line for the Assistant screen about the glasses' data-link mic, or null when there's nothing to say. */
    fun glassesMicNote(): String? {
        if (!prefs.useGlassesAudio || (prefs.micRouteScores[MicRoute.GLASSES_SPP] ?: 0) <= 0) return null
        return when (sppMode()) {
            VoiceChoice.SppMode.GEMINI -> "The glasses' data-link mic is transcribed by Gemini."
            VoiceChoice.SppMode.NONE -> "${SPP_NEEDS_GEMINI.replaceFirstChar { it.uppercase() }}. Questions use the phone mic until a Gemini key is added in AI setup."
            VoiceChoice.SppMode.PIPE -> null
        }
    }

    private fun scoreRoute(r: MicRoute, worked: Boolean) {
        val scores = prefs.micRouteScores.toMutableMap()
        val old = scores[r] ?: 0
        val now = VoiceChoice.scoreAfter(old, worked)
        if (now != old || r !in scores) { scores[r] = now; prefs.micRouteScores = scores }
        // 4.4.1: when the data-link mic last failed, for its cool-down ([MicCooldown]); in memory only, so a restart tries it.
        if (r == MicRoute.GLASSES_SPP) sppFailedAt = if (worked) 0L else SystemClock.elapsedRealtime()
    }

    @Volatile private var sppFailedAt = 0L

    private fun sppCoolingDown(): Boolean = MicCooldown.coolingDown(prefs.micRouteScores[MicRoute.GLASSES_SPP] ?: 0, sppFailedAt,
        glasses.readySince, SystemClock.elapsedRealtime(), Tuning.ms(Knob.V14))

    private fun useMic(r: MicRoute, note: String) {
        stamp(VoiceStamps.Stage.MIC)
        micNote = note
        micInUse = r.label
        glasses.addLog("Voice mic: $note")
        // 4.2.4: without a key (offline commands) the app says which mic listens.
        if (!hasKey() && mode == Mode.CHAT && session == null) main.post { onMicChosen?.invoke(r.label) }
        changed()
    }

    /** 4.2.4: told (main thread) which mic an offline command listen uses; set by the activity while it's on screen. */
    var onMicChosen: ((String) -> Unit)? = null

    /** 4.2.4: the Quick check's voice step: what's heard goes to the offline matcher only, nothing is run. */
    private var probe: ((CommandProbe) -> Unit)? = null

    private fun probeFailed(why: String) {
        val p = probe ?: return
        probe = null
        val mic = micInUse; val glassesMic = throughGlasses
        main.post { p(CommandProbe(null, null, mic, glassesMic, why)) }
    }

    /**
     * 4.2.4: one voice command round trip for the Quick check: listens like a tap does (the same mics, the offline
     * matcher first), says what it heard and which command that is, and runs nothing. [onDone] gets the outcome.
     */
    fun checkCommand(onDone: (CommandProbe) -> Unit) {
        if (phase != Phase.IDLE || session != null) { onDone(CommandProbe(null, null, null, false, "the assistant was busy")); return }
        probe = onDone
        micInUse = null
        startTurn(Mode.CHAT)
        if (phase == Phase.IDLE) probeFailed(chat.lastOrNull { it.who == Who.ERROR }?.text ?: "couldn't start listening")
    }

    /** 4.2.4: speaks [text] as the end of this turn (no "Command:" line), then [after]. */
    private fun turnSay(my: Int, text: String, after: (() -> Unit)? = null) {
        phase = Phase.SPEAKING
        changed()
        tune()
        speech.speak(text, replyTag(), throughCall = throughCallNow(), leadInMs = leadIn()) { err ->
            if (my != turn) return@speak
            if (err != null) add(chat, Who.NOTE, err)
            endTurn()
            after?.invoke()
        }
    }

    /** 3.7: ends the Gemini route's recording now (a tap while listening). */
    private var clipEnd: (() -> Unit)? = null

    private fun stopSpp() {
        clipEnd = null
        micStarting = false
        spp?.stop()
        spp = null
    }

    /** The mic [routes] index [i] didn't work: note it, count it against that mic, and try the next one. */
    private fun routeFailed(my: Int, m: Mode, i: Int, r: MicRoute, why: String) {
        scoreRoute(r, false)
        val next = routes.getOrNull(i + 1)
        glasses.addLog("Voice mic: the ${r.label} didn't work ($why)" + (next?.let { "; trying the ${it.label}" } ?: ""))
        tryRoute(my, m, i + 1, why)
    }

    private fun tryRoute(my: Int, m: Mode, i: Int, lastWhy: String?) {
        if (my != turn) return
        val r = routes.getOrNull(i)
        if (r == null) {
            stopSpp()
            add(log(m), Who.ERROR, "No mic worked" + (lastWhy?.let { ": $it" } ?: ".") + " Run Test voice in Settings › Advanced to see which one does.")
            lastVoiceError = "no mic worked" + (lastWhy?.let { ": $it" } ?: "")
            // 4.2.4: without a key (offline commands) this is spoken too.
            if (m == Mode.CHAT && session == null && !hasKey()) turnSay(my, "No mic worked for the voice command.") else endTurn()
            return
        }
        routeNow = r
        routeIndex = i
        when (r) {
            MicRoute.PHONE -> {
                stopSpp()
                stopParked()
                throughGlasses = false
                // The phone's recognizer (partials on): it worked in every log.
                useMic(MicRoute.PHONE, "phone (the phone's speech recognizer, partial results on)")
                listenNow(my, m, null)
            }
            // 4.4.0: the data link; 4.5.0: or, opt-in (Fine-tuning), the glasses' call audio with the research's recipe.
            MicRoute.GLASSES_SPP, MicRoute.GLASSES_SCO -> {
                stopSpp()
                if (sppMode() == VoiceChoice.SppMode.NONE) { routeFailed(my, m, i, r, SPP_NEEDS_GEMINI); return }
                // 4.4.0: the stream starts at the tap; the glasses send their first sound 3.5-4.5 s later (4.3.0 log), so
                // the screen says "starting" until it arrives and only then "listening".
                val ready = if (r == MicRoute.GLASSES_SPP) takeParked() else { stopParked(); null }
                partial = if (ready?.live == true) null else "(starting the glasses' mic…)"
                micStarting = ready?.live != true
                changed()
                val s = ready ?: newStream(r)
                spp = s
                val cb: (String?) -> Unit = { err ->
                    micStarting = false
                    if (my != turn || spp !== s) { if (spp !== s) s.stop() }
                    else if (err != null) { stopSpp(); routeFailed(my, m, i, r, err) }
                    else {
                        throughGlasses = true
                        useMic(r, if (r == MicRoute.GLASSES_SCO) "glasses over call audio (experimental; Gemini writes it down as WAV)"
                            else "glasses over the data link (Opus; Gemini writes it down)" + if (ready != null) ", already open" else "")
                        val wait = micBeep()
                        if (wait > 0) main.postDelayed({ if (my == turn && spp === s) listenGemini(my, m, s, r) }, wait) else listenGemini(my, m, s, r)
                    }
                }
                if (ready != null) s.takeOver(cb) else s.start(cb)
            }
        }
    }

    /**
     * 3.7: the glasses' data-link audio without the pipe: one utterance recorded with our own
     * end-of-speech detector (800 ms of quiet, at most 15 s), sent to Gemini as a WAV, the words used
     * like a recognizer's. Nothing heard: like "no match"; Gemini failing: the next mic.
     */
    private fun listenGemini(my: Int, m: Mode, s: MicStream, r: MicRoute = MicRoute.GLASSES_SPP) {
        val key = prefs.aiKey(AiProvider.GEMINI) ?: run { stopSpp(); routeFailed(my, m, routeIndex, r, SPP_NEEDS_GEMINI); return }
        val langName = when (m) {
            Mode.CHAT -> prefs.replyLanguage
            else -> prefs.translateFrom
        }
        partial = "(listening through the glasses; Gemini writes it down when you stop)"
        changed()
        // 4.0: our own detector ends it 900 ms after the speech (at most 20 s), or only on release for hold to talk.
        // 4.1: through the voice chain (its newer detector) when that's on; the glasses' own packets are kept for Ogg.
        // 4.5.0: Fine-tuning V2 (the pause that ends it), V4 (nothing said) and V6 (longest question).
        val t = Tuning.now
        val endMs = t[Knob.V2]; val noneMs = t[Knob.V4]; val maxMs = t[Knob.V6]
        val dsp = if (prefs.voiceChain) MicDsp(VoiceChain.Params.opus(), if (holding) VadPlus.hold(maxMs) else VadPlus.gemini(endMs, noneMs, maxMs)) else null
        val vad: SpeechDetector = dsp?.detector ?: if (holding) Vad.hold(maxMs) else Vad.gemini(endMs, noneMs, maxMs)
        var lastLevel = 0L
        val meter: (ShortArray) -> Unit = { pcm ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastLevel >= 66) { lastLevel = now; val db = Level.of(pcm); main.post { if (my == turn) level(db) } }
        }
        val packets = ArrayList<ByteArray>()
        val cap = Vad.packetCap(maxMs)
        val keep: (ByteArray) -> Unit = { p -> synchronized(packets) { if (packets.size < cap) packets += p } }
        s.addListener(meter)
        s.addPacketListener(keep)
        clipEnd = s.captureClip(vad, limitMs = maxMs + 1_000L, dsp = dsp) { clip, how ->
            clipEnd = null
            s.removeListener(meter)
            s.removePacketListener(keep)
            if (my != turn || spp !== s) return@captureClip
            VoiceClips.save(app, VoiceClips.SPP, s.ring.snapshot())
            // 4.5.0: the glasses' own packets of this turn, for the Device check's Ogg Opus key test (K1).
            if (s.hasPackets) synchronized(packets) { VoiceClips.savePackets(app, packets.toList()) }
            // 4.5.0 (Fine-tuning V17): the data-link mic stays ready for the next question instead of stopping.
            val keepMs = Tuning.ms(Knob.V17)
            if (keepMs > 0 && r == MicRoute.GLASSES_SPP && !holding) { clipEnd = null; spp = null; park(s, keepMs, "kept ready between questions") } else stopSpp()
            level(-120.0)
            glasses.addLog("Voice mic: %s, %.1f s, peak %.0f dBFS, ended: %s".format(Locale.US, if (r == MicRoute.GLASSES_SCO) "glasses call audio" else "glasses data link",
                clip.size / MicCapture.RATE.toDouble(), vad.peakDb, how.name.lowercase(Locale.US)))
            if (how == Vad.State.ENDED_NO_SPEECH) { geminiHeard(my, m, r, null, null); return@captureClip }
            val pk = if (s.hasPackets) synchronized(packets) { OggOpus.trim(packets.toList(), vad.speechStartMs, vad.speechEndMs) } else null
            transcribeClip(my, m, r, Vad.trim(clip, MicCapture.RATE, vad.speechStartMs, vad.speechEndMs), langName, pk)
        }
    }


    /**
     * 4.4.0: the glasses' own Opus packets go to Gemini as Ogg Opus, as they are (no WAV re-encode), to the fastest
     * transcription model ([SttPlan.model]) with thinking off and the answer capped, within [SttPlan.BUDGET_MS] (a busy
     * answer is asked once more inside it). No words in time: the phone's recognizer listens on the phone's mic for this
     * turn ([phoneFallback]), said in the log with the reason. Every request logs its stages (upload, headers, body).
     */
    private fun transcribeClip(my: Int, m: Mode, r: MicRoute, clip: ShortArray, langName: String, packets: List<ByteArray>?) {
        stamp(VoiceStamps.Stage.END)
        val key = prefs.aiKey(AiProvider.GEMINI) ?: run { phoneFallback(my, m, "no Gemini key to write down the glasses' audio"); return }
        // 4.4.1: the decoded clip goes as WAV when Gemini refused the Ogg (now or before: Prefs.geminiOggState) or gave
        // no words for it; with no packets at all the WAV is the only try.
        // 4.5.0: Fine-tuning A3: Automatic (what Gemini did before), Ogg Opus first, or WAV first.
        val hasOgg = when (Tuning.now[Knob.A3]) {
            1 -> !packets.isNullOrEmpty()
            2 -> false
            else -> AudioUpload.useOgg(prefs.geminiOggState, !packets.isNullOrEmpty())
        }
        if (!hasOgg && clip.isEmpty()) { phoneFallback(my, m, "no audio from the glasses to send"); return }
        partial = "(Gemini is writing down what you said…)"
        changed()
        val lang = Languages.byName(langName).name
        val ogg = if (!packets.isNullOrEmpty()) OggOpus.build(packets) else ByteArray(0)
        val audioMs = if (!packets.isNullOrEmpty()) packets.size * 20L else clip.size * 1000L / MicCapture.RATE
        val t0 = SystemClock.elapsedRealtime()
        sttIo.execute {
            var model = sttModel()
            val wav by lazy { Wav.pcm16(clip, MicCapture.RATE) }
            val stages = java.util.Collections.synchronizedList(ArrayList<String>())
            fun send(f: GeminiStt.Format, timeoutMs: Long): Result<String?> {
                val t = SystemClock.elapsedRealtime()
                val (bytes, mime) = if (f == GeminiStt.Format.OGG) ogg to OggOpus.MIME else wav to "audio/wav"
                var res = runCatching { AiClient.transcribe(key, bytes, lang, model, mime, timeoutMs, audioMs) { stages += it } }
                res.exceptionOrNull()?.let { e ->
                    val left = timeoutMs - (SystemClock.elapsedRealtime() - t)
                    val code = (e as? AiException)?.httpCode ?: 0
                    // 4.5.0: Gemini's transcription model refused or gone: the next model (4.7.0: a current Flash-Lite or hydrogen) for the rest of the run.
                    val brokeNow = SttPlan.isTranscribeModel(model) && SttPlan.transcribeFailed(code)
                    if (brokeNow) { transcribeBroken = true; stages += "$model refused (HTTP $code): ${sttModel()} writes it down from now on" }
                    if (left >= GeminiStt.minTry(Tuning.ms(Knob.A1)) && (brokeNow || AiClient.modelGone(e, prefs))) {
                        model = sttModel()
                        res = runCatching { AiClient.transcribe(key, bytes, lang, model, mime, left, audioMs) { stages += it } }
                    }
                }
                return res
            }
            val budget = Tuning.ms(Knob.A1)
            val run = GeminiStt.run(hasOgg, { SystemClock.elapsedRealtime() }, { Thread.sleep(it) }, totalMs = budget, allowWav = false,
                retryDelayMs = Tuning.ms(Knob.A2), minTryMs = GeminiStt.minTry(budget)) { f, ms -> send(f, ms) }
            val ms = SystemClock.elapsedRealtime() - t0
            main.post {
                // What Gemini did with the Ogg is remembered either way (a refusal sends WAV first from now on).
                if (hasOgg) prefs.geminiOggState = AudioUpload.after(prefs.geminiOggState, run.had(GeminiStt.Format.OGG, GeminiStt.Outcome.WORDS),
                    run.had(GeminiStt.Format.OGG, GeminiStt.Outcome.REFUSED))
                if (my != turn) return@post
                glasses.addLog("Voice: Gemini wrote down %.1f s of the glasses' audio (%s; Ogg %d KB, WAV %d KB) in %d ms: %s".format(
                    Locale.US, audioMs / 1000.0, if (hasOgg) "Ogg Opus first" else "WAV: " + AudioUpload.label(prefs.geminiOggState),
                    (ogg.size + 1023) / 1024, (clip.size * 2 + 1023) / 1024, ms, run.log) + stages.joinToString("") { "; stages: $it" })
                val err = run.error
                if (run.text == null && err is AiException && err.message?.startsWith("No internet") == true) sttBackoffUntil = SystemClock.elapsedRealtime() + 60_000
                when (SttPlan.after(run.text)) {
                    SttPlan.Next.USE_WORDS -> { stamp(VoiceStamps.Stage.TRANSCRIPT); stamps.path = "Gemini transcript (${run.format?.label ?: "audio"})"; geminiHeard(my, m, r, run.text, null) }
                    SttPlan.Next.PHONE_RECOGNIZER -> phoneFallback(my, m, SttPlan.why(run, budget))
                }
            }
        }
    }

    /** 4.4.0: Gemini gave no words (or none in time): the phone's recognizer listens on the phone's mic for this turn. */
    private fun phoneFallback(my: Int, m: Mode, why: String) {
        if (my != turn) return
        stopSpp()
        throughGlasses = false
        routeNow = MicRoute.PHONE
        glasses.addLog("Voice: $why; the phone's speech recognizer listens on the phone's mic for this turn")
        useMic(MicRoute.PHONE, "phone (fallback this turn: $why)")
        phase = Phase.LISTENING
        partial = "(didn't get that from the glasses; say it again to the phone)"
        changed()
        listenNow(my, m, null)
    }

    private fun geminiHeard(my: Int, m: Mode, r: MicRoute, text: String?, error: String?) {
        if (my != turn) return
        partial = null
        speech.markResult()
        if (text != null) {
            glasses.addLog((if (session != null) "Voice chat" else "Voice") + ": Gemini heard \"$text\" from the ${r.label}")
            scoreRoute(r, true)
            heard(my, m, text)
            return
        }
        if (error != null) { phoneFallback(my, m, error); return }
        // Our own detector heard no speech: voice chat listens again; a single question says so.
        if (session != null && m == Mode.CHAT) { endTurn(); return }
        add(log(m), Who.ERROR, Speech.errorText(SpeechRecognizer.ERROR_NO_MATCH) + "\n[no speech heard on the ${r.label}]")
        endTurn()
    }

    /** 4.3.0: a partial that matched an offline command; the listen ends once it stays the same for [PhoneFirst.STABLE_MS]. */
    private var partialMatch: Runnable? = null

    /** 4.4.1: hold to talk on the phone's recognizer: the words of each listen so far, and when the hold started. */
    private val holdParts = ArrayList<String>()
    private var holdStartedAt = 0L

    /** Hold to talk still held after the recognizer ended at a pause: listen again (true), keeping what was heard. */
    private fun holdGoesOn(my: Int, m: Mode, feed: (() -> AudioFeed?)?, text: String?): Boolean {
        if (!holding || my != turn || SystemClock.elapsedRealtime() - holdStartedAt >= HoldText.MAX_MS) return false
        text?.trim()?.takeIf { it.isNotEmpty() }?.let { holdParts += it }
        partial = HoldText.join(holdParts, null).ifEmpty { null }
        changed()
        main.postDelayed({
            if (my != turn || phase != Phase.LISTENING) return@postDelayed
            if (holding) listenNow(my, m, feed) else holdReleased(my, m)
        }, 120)
        return true
    }

    /** Let go between two listens: what was heard while holding is the question. */
    private fun holdReleased(my: Int, m: Mode) {
        val all = HoldText.join(holdParts, null)
        val parts = holdParts.size
        holdParts.clear()
        listeningLive = false
        if (all.isEmpty()) { add(log(m), Who.ERROR, Speech.errorText(SpeechRecognizer.ERROR_NO_MATCH)); endTurn(); return }
        stamp(VoiceStamps.Stage.END); stamp(VoiceStamps.Stage.TRANSCRIPT)
        stamps.path = "phone recognizer (hold to talk)"
        glasses.addLog("Voice: hold to talk: $parts part(s) joined across pauses")
        heard(my, m, all)
    }

    private fun listenNow(my: Int, m: Mode, feed: (() -> AudioFeed?)?) {
        val lines = log(m)
        val tag = Languages.byName(when (m) {
            Mode.CHAT -> prefs.replyLanguage
            else -> prefs.translateFrom
        }).tag
        speech.dialogAllowed = true
        listeningLive = true
        speech.listen(
            tag,
            onPartial = { text ->
                if (my != turn) return@listen
                stamp(VoiceStamps.Stage.SPEECH)
                if (prefs.voiceCommands && VoiceCommands.isEarlyStop(text)) { stop(); return@listen }
                partial = if (holdParts.isEmpty()) text else HoldText.join(holdParts, text); changed()
                // 4.3.0: a partial that is a whole offline command ends the listen once it stays put (no 700 ms wait).
                partialMatch?.let { main.removeCallbacks(it) }
                partialMatch = null
                val runner = commands
                if (m == Mode.CHAT && !holding && runner != null && pendingConfirm == null && NoKey.commandsOn(prefs.voiceCommands, hasKey()) &&
                    PhoneFirst.partialCommand(runCatching { VoiceCommands.match(text, runner.state()) }.getOrNull())) {
                    val check = Runnable { if (my == turn && phase == Phase.LISTENING && partial == text) { stamp(VoiceStamps.Stage.END); speech.finishListening() } }
                    partialMatch = check
                    // 4.5.0: Fine-tuning V10; 0 waits for the end of speech.
                    if (Tuning.now[Knob.V10] > 0) main.postDelayed(check, Tuning.ms(Knob.V10)) else partialMatch = null
                }
            },
            onResult = { text ->
                if (my != turn) return@listen
                partialMatch?.let { main.removeCallbacks(it) }; partialMatch = null
                // 4.4.1: hold to talk ends only when let go; a pause just ends this listen (4.4.0 ended the question).
                if (holdGoesOn(my, m, feed, text)) return@listen
                listeningLive = false
                val words = HoldText.join(holdParts, text).ifEmpty { text }
                if (prefs.holdToTalk) glasses.addLog("Voice: hold to talk: ${holdParts.size + if (text.isNotBlank()) 1 else 0} part(s) joined across pauses")
                holdParts.clear()
                stamp(VoiceStamps.Stage.END); stamp(VoiceStamps.Stage.TRANSCRIPT)
                stamps.path = "phone recognizer"
                session?.misses = 0
                stopSpp()
                routeNow?.let { scoreRoute(it, true) }
                heard(my, m, words)
            },
            onError = { msg, code ->
                if (my != turn) return@listen
                partialMatch?.let { main.removeCallbacks(it) }; partialMatch = null
                listeningLive = false
                if ((code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && holdGoesOn(my, m, feed, null)) return@listen
                if (holdParts.isNotEmpty()) { holdReleased(my, m); return@listen }
                stopSpp()
                lastVoiceError = speech.lastErrorDetail?.let { "$msg ($it)" } ?: msg
                micNote?.let { glasses.addLog("Voice: that try used the $it mic") }
                speech.lastErrorDetail?.let { glasses.addLog("Voice: $it") }
                // 4.4.0: voice chat on the phone's recognizer listens again; three misses in a row end it.
                val ss = session
                if (ss != null && m == Mode.CHAT && pendingConfirm == null) {
                    ss.misses++
                    if (ss.misses >= Tuning.now[Knob.V12]) { endVoiceChat("nothing heard ${ss.misses} times in a row"); return@listen }
                    endTurn(); return@listen
                }
                if (pendingConfirm != null) {
                    pendingConfirm = null
                    add(lines, Who.NOTE, "Cancelled.")
                } else add(lines, Who.ERROR, msg + (speech.lastErrorDetail?.let { "\n[$it]" } ?: ""))
                // 4.2.4: without a key (offline commands) the miss is spoken too, with the mic that listened.
                if (m == Mode.CHAT && session == null && (!hasKey() || probe != null)) turnSay(my, NoKey.missLine(null, routeNow?.label))
                else endTurn()
            },
            audio = feed,
            networkFirst = false,
        )
    }

    private fun heard(my: Int, m: Mode, text: String) {
        val lines = log(m)
        partial = null
        add(lines, Who.YOU, text)
        // 4.4.1: every route counts what was heard (4.4.0 stamped it only on the glasses' route, so voice chat on the
        // phone's mic ended itself a minute after it started).
        session?.let { it.misses = 0; it.lastHeardAt = SystemClock.elapsedRealtime() }
        if (m == Mode.TRANSLATE) {
            if (prefs.voiceCommands && VoiceCommands.isStop(text)) { stop(); return }
            askAi(my, m, text)
            return
        }
        // 4.2.4: the Quick check: matched, said, never run.
        probe?.let { p ->
            probe = null
            pendingConfirm = null
            val match = runCatching { commands?.let { VoiceCommands.match(text, it.state()) } ?: VoiceCommands.match(text) }.getOrNull()
            val label = match?.let { VoiceCommands.rule(it.id)?.helpLabel ?: it.id }
            val mic = micInUse; val glassesMic = throughGlasses
            turnSay(my, if (label != null) "I heard: $text. That's the command $label. The check doesn't run it." else NoKey.missLine(text, mic)) {
                p(CommandProbe(text, match?.id, mic, glassesMic, null))
            }
            return
        }
        val pend = pendingConfirm?.takeIf { SystemClock.elapsedRealtime() < it.expiresAt }
        pendingConfirm = null
        val runner = commands
        // 4.4.0: the Device check's assistant step sends the words to the AI (with its functions), not the offline matcher.
        val skipOffline = skipOfflineOnce && hasKey()
        skipOfflineOnce = false
        // 4.2.4: without a key the offline commands are always on (nothing else can use what was said).
        if (runner != null && VoicePlan.offlineFirst(NoKey.commandsOn(prefs.voiceCommands, hasKey()), skipOffline)) {
            val match = runCatching { VoiceCommands.match(text, runner.state().copy(pendingConfirm = pend?.match?.id)) }.getOrNull()
            if (pend != null) {
                if (match?.id == "sys.yes") runCommand(my, pend.match, confirmed = true)
                else commandSay(my, "sys.no", "Cancelled.")
                return
            }
            if (match != null) { runCommand(my, match, confirmed = false); return }
        } else if (pend != null) {
            commandSay(my, "sys.no", "Cancelled.")
            return
        }
        if (!hasKey()) {
            add(lines, Who.ERROR, needKey(voice = true) + " Voice commands like \"take a picture\" work without it.")
            // 4.2.4: spoken too, with the mic that listened.
            turnSay(my, NoKey.missLine(text, micInUse)); return
        }
        askAi(my, m, text)
    }

    // ---------------- 4.1: hands-free voice chat through the glasses ----------------

    /**
     * One hands-free voice chat (docs/HARDWARE-MAP.md §5): the mic stays open across turns. On the
     * glasses' data-link mic the Opus stream is started once (about 4 s) and kept warm for the whole
     * chat, so replies stay on media audio with no call mode; every 20 ms goes through the voice chain
     * ([MicDsp]); each turn is sent as Ogg Opus (WAV if Gemini won't take it); while the reply plays the
     * echo gate keeps it out of the next question, and speaking clearly louder (or a tap) interrupts it.
     */
    private inner class ChatSession(val route: MicRoute, val why: String) {
        var stream: MicStream? = null
        val dsp = MicDsp(VoiceChain.Params.opus(), chatVad())
        val gate = EchoGate(prefs.echoDelayMs, Tuning.ms(Knob.V19))
        @Volatile var barge = BargeIn.tuned(Tuning.now[Knob.V18], Tuning.ms(Knob.V19))
        val lock = Object()
        var capturing = false
        var capTurn = 0
        var pcm = ShortArray(MicCapture.RATE * 4)
        var pcmN = 0
        val packets = ArrayList<ByteArray>()
        val preRoll = ClipRing(MicCapture.RATE * 3 / 10)
        val prePackets = ArrayDeque<ByteArray>()
        var preMs = 0.0
        @Volatile var wasSpeaking = false
        @Volatile var bargePosted = false
        var turnsDone = 0
        /** 4.4.0: turns in a row on the phone's recognizer with nothing heard. */
        var misses = 0
        var lastHeardAt = SystemClock.elapsedRealtime()
        var lastLevelAt = 0L
        var noiseDb: Double? = null
        val mode: VoicePlan.ChatMode get() = VoicePlan.chatMode(route)
    }

    private var session: ChatSession? = null
    private val sessionNext = Runnable { sessionListen() }

    /** 4.1: true while hands-free voice chat is on. */
    val voiceChatOn: Boolean get() = session != null

    /** 4.1: the active voice-chat route in plain words, for the Assistant screen. */
    val voiceChatStatus: String? get() = session?.let { ss ->
        "Voice chat on · " + when (ss.mode) {
            VoicePlan.ChatMode.GLASSES_STREAM -> "glasses mic stream (Opus, kept warm; Gemini writes it down as Ogg Opus)"
            VoicePlan.ChatMode.PHONE_RECOGNIZER -> "phone mic (the phone's speech recognizer)"
        } + " · " + ss.why + " · answers: " + answerProvider().label
    }

    /** 4.1: told when voice chat starts or ends (media keys, the screen). */
    var onVoiceChatChanged: ((Boolean) -> Unit)? = null

    /** 4.2.1: a Gemini feature was used with no key; true when it came by voice (MainActivity shows AI setup and speaks once). */
    var onNeedKey: ((Boolean) -> Unit)? = null

    /** The no-key line for the screen, after telling MainActivity (which speaks it once). */
    private fun needKey(voice: Boolean): String { main.post { onNeedKey?.invoke(voice) }; return KeyNudge.MESSAGE }

    /** The last turn's noise floor, for the route policy and the reply volume. */
    private var lastNoiseDb: Double? = null

    /** The dynamic route policy's view of the link, the camera, the battery and the noise right now. */
    fun routeDecision(session: Boolean, warm: Boolean = false): RoutePolicy.Decision = RoutePolicy.decide(RoutePolicy.Inputs(
        linked = glasses.state == XkGlasses.State.READY,
        useGlasses = prefs.useGlassesAudio,
        linkAgeMs = SystemClock.elapsedRealtime() - glasses.readySince,
        liveViewOn = glasses.preview != XkGlasses.Preview.OFF,
        photoTransfer = glasses.photoBusy,
        battery = glasses.battery,
        charging = glasses.charging == true,
        noiseDb = lastNoiseDb,
        scores = prefs.micRouteScores,
        sppUsable = sppMode() != VoiceChoice.SppMode.NONE,
        session = session,
        streamWarm = warm,
        pauseLiveViewToListen = false,
        sppCoolingDown = sppCoolingDown(),
        settleMs = Tuning.ms(Knob.B6),
        lowBatteryAt = Tuning.now[Knob.V15],
    ))

    /** Starts or ends hands-free voice chat. */
    fun toggleVoiceChat() { if (session != null) endVoiceChat("you ended it") else startVoiceChat() }

    /**
     * 4.1: starts hands-free voice chat on the mic the route policy picks (glasses data-link stream →
     * call audio → phone).
     */
    fun startVoiceChat(forced: MicRoute? = null) {
        if (session != null) return
        if (phase != Phase.IDLE) stop()
        if (!speech.recognitionAvailable() && prefs.aiKey(AiProvider.GEMINI) == null) {
            add(chat, Who.ERROR, "This phone has no speech recognition and no Gemini key is saved, so voice chat can't hear you.")
            changed(); return
        }
        // 4.4.0: the same mics as a single question (the glasses' data-link mic as Ogg Opus, then the phone); 4.3.0
        // had its own order that put the silent call audio first and sent WAV.
        val gem = prefs.aiKey(AiProvider.GEMINI) != null
        if (Tuning.on(Knob.A8)) AiClient.warmUp(gemini = gem, claude = hasKey() && answerProvider() == AiProvider.CLAUDE)
        val order = micPlan(session = true, forced = forced)
        glasses.addLog("Voice chat: mics in order: " + order.joinToString(" → ") { it.label } + "; " +
            AiRoute.line(prefs.answersFrom, gem, prefs.aiKey(AiProvider.CLAUDE) != null))
        tryStartSession(order, 0, if (VoicePlan.streamed(order.first())) "the glasses' mic" else "the phone's mic")
    }

    private fun tryStartSession(order: List<MicRoute>, i: Int, why: String) {
        val r = order.getOrNull(i) ?: run {
            add(chat, Who.ERROR, "No mic worked for voice chat.")
            changed(); return
        }
        val next = { reason: String ->
            glasses.addLog("Voice chat: the ${r.label} didn't start ($reason)")
            scoreRoute(r, false)
            session = null
            partial = null
            tryStartSession(order, i + 1, (if (VoicePlan.streamed(order.getOrNull(i + 1))) "the glasses' data-link mic" else "the phone's mic") +
                " (the ${r.label} didn't start: $reason)")
        }
        when (r) {
            MicRoute.GLASSES_SPP, MicRoute.GLASSES_SCO -> {
                val ss = ChatSession(r, why)
                session = ss
                // 4.5.0: a mic kept ready (or started on the key) is the chat's stream; call audio holds its route all chat.
                val ready = if (r == MicRoute.GLASSES_SPP) takeParked() else { stopParked(); null }
                val s = ready ?: newStream(r)
                ss.stream = s
                s.addListener { pcm -> sessionPcm(ss, pcm) }
                s.addPacketListener { p -> sessionPacket(ss, p) }
                partial = "(starting the glasses' mic stream…)"
                micStarting = true
                changed()
                val cb: (String?) -> Unit = { err ->
                    micStarting = false
                    if (session !== ss) s.stop()
                    else if (err != null) { s.stop(); next(err) }
                    else { val w = micBeep(); if (w > 0) main.postDelayed({ sessionReady(ss) }, w) else sessionReady(ss) }
                }
                if (ready != null) { s.takeOver(cb); s.addListener { pcm -> sessionPcm(ss, pcm) }; s.addPacketListener { p -> sessionPacket(ss, p) } } else s.start(cb)
            }
            else -> sessionReady(ChatSession(MicRoute.PHONE, why).also { session = it })
        }
    }

    private fun sessionReady(ss: ChatSession) {
        if (session !== ss) return
        scoreRoute(ss.route, true)
        ss.dsp.onFrame = { o -> sessionFrame(ss, o) }
        throughGlasses = ss.route != MicRoute.PHONE
        micInUse = ss.route.label
        micNote = "voice chat: ${ss.route.label}"
        add(chat, Who.NOTE, "Voice chat on (${ss.route.label}). Just talk; tap the glasses to send, interrupt or cancel. Say \"stop voice chat\" to end it.")
        glasses.addLog("Voice chat on: ${voiceChatStatus}")
        onVoiceChatChanged?.invoke(true)
        changed()
        sessionListen()
    }

    /** Ends hands-free voice chat (no-op when it's off). */
    fun endVoiceChat(why: String) {
        val ss = session ?: return
        session = null
        micStarting = false
        // A turn still on its way (heard, written down, thought about or spoken) is cancelled with the chat. 4.4.1: the
        // phone's recognizer too (4.4.0's cancel sat behind a check that could never be true, so the mic stayed open).
        if (phase != Phase.IDLE) { turn++; speech.cancelListening(); speech.stopSpeaking(); phase = Phase.IDLE; partial = null }
        main.removeCallbacks(sessionNext)
        synchronized(ss.lock) { ss.capturing = false }
        ss.stream?.stop()
        level(-120.0)
        glasses.addLog("Voice chat ended ($why) after ${ss.turnsDone} turn(s)")
        add(chat, Who.NOTE, "Voice chat ended ($why).")
        onVoiceChatChanged?.invoke(false)
        changed()
    }

    /** The next turn: listen on the session's mic (the warm stream, or a new recording on call audio or the phone). */
    private fun sessionListen(barge: Boolean = false) {
        val ss = session ?: return
        if (phase != Phase.IDLE) return
        val now = SystemClock.elapsedRealtime()
        val idle = Tuning.ms(Knob.V11)
        if (now - ss.lastHeardAt > idle) { endVoiceChat("${Knob.V11.format(idle.toInt())} without a question"); return }
        if (ss.stream?.isStopped == true) { endVoiceChat("the glasses' mic stream stopped"); return }
        // The policy again: live view opened or the battery ran low mid-chat moves it off the glasses' mic.
        if (ss.route != MicRoute.PHONE) {
            val d = routeDecision(session = true, warm = true)
            val live = glasses.preview != XkGlasses.Preview.OFF
            if (d.order == listOf(MicRoute.PHONE) || live) {
                val why = if (live) "live view opened" else d.why
                glasses.addLog("Voice chat: moving to the phone's mic ($why)")
                endVoiceChatQuietly()
                sessionReady(ChatSession(MicRoute.PHONE, why).also { session = it })
                return
            }
        }
        val my = ++turn
        mode = Mode.CHAT
        phase = Phase.LISTENING
        partial = if (barge) "(go ahead…)" else "(voice chat: listening…)"
        // 4.4.1: a tap sends the glasses' turn (4.4.0 kept this set from an earlier phone listen, so taps did nothing).
        listeningLive = false
        changed()
        when (ss.route) {
            MicRoute.GLASSES_SPP, MicRoute.GLASSES_SCO -> synchronized(ss.lock) {
                ss.dsp.newTurn(chatVad(startInSpeech = barge))
                val pre = ss.preRoll.snapshot()
                if (ss.pcm.size < pre.size) ss.pcm = ShortArray(MicCapture.RATE * 4)
                System.arraycopy(pre, 0, ss.pcm, 0, pre.size)
                ss.pcmN = pre.size
                ss.preMs = pre.size * 1000.0 / MicCapture.RATE
                ss.packets.clear()
                ss.packets.addAll(ss.prePackets)
                ss.capTurn = my
                ss.capturing = true
                ss.bargePosted = false
            }.also { watchStall(ss, my) }
            MicRoute.PHONE -> {
                // 4.4.0: voice chat on the phone: its recognizer, turn after turn (no recording sent as WAV).
                routeNow = MicRoute.PHONE
                micInUse = MicRoute.PHONE.label
                listenNow(my, Mode.CHAT, null)
            }
        }
    }

    /**
     * 4.4.1: while a glasses turn listens, a stream that sends no sound for [ChatStall.MS] (a dropped link, a stalled
     * stream) moves voice chat to the phone's mic, or ends it (4.4.0 stayed on "listening…" for good).
     */
    private fun watchStall(ss: ChatSession, my: Int) {
        val since = SystemClock.elapsedRealtime()
        val watch = object : Runnable {
            override fun run() {
                if (session !== ss || my != turn || phase != Phase.LISTENING) return
                val s = ss.stream
                val linked = glasses.state == XkGlasses.State.READY || glasses.state == XkGlasses.State.BUSY
                if (!ChatStall.stalled(s == null || s.isStopped, linked, s?.lastPcmAt ?: 0L, since, SystemClock.elapsedRealtime(), Tuning.ms(Knob.V13))) {
                    main.postDelayed(this, 1_000); return
                }
                val why = if (!linked) "the glasses' link dropped" else "the glasses' mic stream went silent"
                turn++
                synchronized(ss.lock) { ss.capturing = false }
                phase = Phase.IDLE
                partial = null
                level(-120.0)
                if (!speech.recognitionAvailable()) { endVoiceChat(why); return }
                glasses.addLog("Voice chat: moving to the phone's mic ($why)")
                endVoiceChatQuietly()
                sessionReady(ChatSession(MicRoute.PHONE, why).also { session = it })
            }
        }
        main.postDelayed(watch, 1_000)
    }

    /** Leaves the current session without the "ended" note (moving to another mic). */
    private fun endVoiceChatQuietly() {
        val ss = session ?: return
        session = null
        synchronized(ss.lock) { ss.capturing = false }
        ss.stream?.stop()
    }

    /** The warm stream's packets (reader thread): the last 300 ms always, and the turn's while it records. */
    private fun sessionPacket(ss: ChatSession, p: ByteArray) {
        synchronized(ss.lock) {
            ss.prePackets.addLast(p)
            while (ss.prePackets.size > 15) ss.prePackets.removeFirst()
            if (ss.capturing && ss.gate.isOpen(SystemClock.elapsedRealtime()) && ss.packets.size < Vad.packetCap(Tuning.now[Knob.V6])) ss.packets += p
        }
    }

    /** The warm stream's decoded 16 kHz audio (decoder thread). */
    private fun sessionPcm(ss: ChatSession, raw: ShortArray) {
        if (session !== ss) return
        val now = SystemClock.elapsedRealtime()
        val speaking = phase == Phase.SPEAKING
        if (speaking != ss.wasSpeaking) {
            ss.wasSpeaking = speaking
            if (speaking) { ss.gate.playbackStarted(now); ss.barge = BargeIn.tuned(Tuning.now[Knob.V18], Tuning.ms(Knob.V19)) }
            else ss.gate.playbackEnded(now)
        }
        val open = ss.gate.isOpen(now)
        ss.dsp.frozen = !open
        val out = ss.dsp.process(raw)
        ss.preRoll.add(out)
        var done: (() -> Unit)? = null
        synchronized(ss.lock) {
            if (ss.capturing && open && out.isNotEmpty()) {
                if (ss.pcmN + out.size > ss.pcm.size) ss.pcm = ss.pcm.copyOf(maxOf(ss.pcm.size * 2, ss.pcmN + out.size))
                System.arraycopy(out, 0, ss.pcm, ss.pcmN, out.size)
                ss.pcmN += out.size
                val det = ss.dsp.detector
                if (det.ended) {
                    ss.capturing = false
                    val clip = ss.pcm.copyOf(ss.pcmN); val pk = ss.packets.toList(); val my = ss.capTurn
                    val st = det.state; val a = det.speechStartMs; val b = det.speechEndMs; val pre = ss.preMs; val floor = det.floorDb
                    done = { sessionCaptured(ss, my, st, clip, pk, a, b, pre, floor) }
                }
            }
        }
        done?.let { main.post(it) }
    }

    /** Each analysed 20 ms (decoder thread): the level meter while listening, barge-in while the reply plays. */
    private fun sessionFrame(ss: ChatSession, o: VoiceChain.Out) {
        val now = SystemClock.elapsedRealtime()
        if (phase == Phase.LISTENING && now - ss.lastLevelAt >= 66) {
            ss.lastLevelAt = now
            val db = o.features.eAbs; val my = turn
            main.post { if (my == turn && phase == Phase.LISTENING) level(db) }
        }
        if (phase == Phase.SPEAKING && prefs.voiceBargeIn && !ss.bargePosted &&
            ss.barge.feed(o.features.eAbs, null, o.features.zcr, o.features.deltaE)) {
            ss.bargePosted = true
            main.post { if (session === ss && phase == Phase.SPEAKING) sessionBargeIn(ss, byVoice = true) }
        }
    }

    /** A turn's audio is in: nothing said listens again; otherwise Gemini writes it down and the chat goes on. */
    private fun sessionCaptured(ss: ChatSession, my: Int, state: Vad.State, pcm: ShortArray, packets: List<ByteArray>,
                                startMs: Double, endMs: Double, preMs: Double, floorDb: Double) {
        if (my != turn || session !== ss) return
        level(-120.0)
        if (floorDb > -119) { ss.noiseDb = floorDb; lastNoiseDb = floorDb }
        glasses.addLog("Voice chat: turn %d, %.1f s on the %s, floor %.0f dBFS, ended: %s".format(Locale.US, ss.turnsDone + 1,
            pcm.size / MicCapture.RATE.toDouble(), ss.route.label, floorDb, state.name.lowercase(Locale.US)))
        if (VoicePlan.streamed(ss.route)) VoiceClips.save(app, VoiceClips.SPP, ss.stream?.ring?.snapshot() ?: pcm)
        if (state == Vad.State.ENDED_NO_SPEECH) {
            phase = Phase.IDLE; partial = null; changed()
            main.removeCallbacks(sessionNext); main.postDelayed(sessionNext, SESSION_GAP_MS)
            return
        }
        ss.turnsDone++
        ss.lastHeardAt = SystemClock.elapsedRealtime()
        phase = Phase.THINKING
        changed()
        val a = if (startMs < 0) -1.0 else startMs + preMs; val b = if (endMs < 0 || a < 0) -1.0 else endMs + preMs
        transcribeClip(my, Mode.CHAT, ss.route, Vad.trim(pcm, MicCapture.RATE, a, b), prefs.replyLanguage,
            if (ss.route == MicRoute.GLASSES_SPP) OggOpus.trim(packets, a, b) else null)
    }

    /** What a tap (or the mic button, or a mapped key) does during voice chat. */
    fun sessionTap() {
        val ss = session ?: return
        when (phase) {
            Phase.LISTENING -> {
                // Send now: what was heard so far is the turn (the phone's recognizer: end the listen now).
                if (!VoicePlan.streamed(ss.route) || listeningLive) { speech.finishListening(); return }
                var done: (() -> Unit)? = null
                synchronized(ss.lock) {
                    if (ss.capturing) {
                        ss.capturing = false
                        val det = ss.dsp.detector
                        val clip = ss.pcm.copyOf(ss.pcmN); val pk = ss.packets.toList(); val my = ss.capTurn
                        val st = if (det.heardSpeech) Vad.State.ENDED_AFTER_SPEECH else Vad.State.ENDED_NO_SPEECH
                        val a = det.speechStartMs; val pre = ss.preMs; val floor = det.floorDb
                        done = { sessionCaptured(ss, my, st, clip, pk, a, -1.0, pre, floor) }
                    }
                }
                done?.invoke()
            }
            Phase.THINKING -> {
                turn++
                speech.stopSpeaking()
                phase = Phase.IDLE
                partial = null
                add(chat, Who.NOTE, "Cancelled.")
                changed()
                sessionListen()
            }
            Phase.SPEAKING -> sessionBargeIn(ss, byVoice = false)
            Phase.IDLE -> { main.removeCallbacks(sessionNext); sessionListen() }
        }
    }

    /** Interrupts the reply: it stops at once and the next turn starts (by voice: already in speech, with the onset kept). */
    private fun sessionBargeIn(ss: ChatSession, byVoice: Boolean) {
        if (session !== ss) return
        glasses.addLog("Voice chat: reply interrupted " + if (byVoice) "by your voice (barge-in)" else "by a tap")
        turn++
        speech.stopSpeaking()
        ss.gate.openNow(SystemClock.elapsedRealtime())
        ss.wasSpeaking = false
        phase = Phase.IDLE
        partial = null
        main.removeCallbacks(sessionNext)
        sessionListen(barge = byVoice && VoicePlan.streamed(ss.route))
    }

    // ---------------- voice commands ----------------

    private fun runCommand(my: Int, match: Match, confirmed: Boolean, next: (() -> Unit)? = null) {
        val runner = commands ?: run { endTurn(); return }
        val rule = VoiceCommands.rule(match.id)
        if (match.id == "ai.stop") {
            add(chat, Who.NOTE, "Command: stop")
            stop()
            return
        }
        if (rule?.needsConfirm == true && !confirmed) {
            pendingConfirm = Pending(match, SystemClock.elapsedRealtime() + 10_000)
            commandSay(my, match.id, runner.question(match)) {
                // Listen once more for the yes, without a tap.
                main.post { if (pendingConfirm != null && phase == Phase.IDLE) startTurn(Mode.CHAT) }
            }
            return
        }
        val reply = try {
            runner.run(match)
        } catch (e: Exception) {
            CommandRunner.Reply("That didn't work: ${e.message ?: e.javaClass.simpleName}.")
        }
        if (my != turn) return
        // 3.3: a command that keeps the Bluetooth link busy (a photo coming over) gets the call link let go first.
        val after = reply.after
        commandSay(my, match.id, reply.say, reply.languageTag, if (next == null) after else ({ after?.invoke(); next() }))
    }

    /** Speaks a command's reply right away (the call link it already has, or media audio). */
    private fun commandSay(my: Int, id: String, text: String?, languageTag: String? = null, after: (() -> Unit)? = null) {
        val label = VoiceCommands.rule(id)?.helpLabel ?: id
        add(chat, Who.NOTE, "Command: $label" + (text?.let { " → $it" } ?: ""))
        // 4.5.0: what the command said (the Device check's P12-P14 read it: "412", a distance, a timer).
        glasses.addLog("Voice: command $id said: " + (text?.let { "\"${it.take(120)}\"" } ?: "nothing"))
        val t0 = speech.resultAt
        if (text == null) {
            logTiming("command $id handled in ${SystemClock.elapsedRealtime() - t0} ms (nothing to say)")
            endTurn(); after?.invoke(); return
        }
        phase = Phase.SPEAKING
        changed()
        tune()
        speech.speak(text, languageTag ?: replyTag(), throughCall = throughCallNow(), leadInMs = leadIn(),
            onFirstAudio = { stampsDone(); logTiming("command $id: first audio ${SystemClock.elapsedRealtime() - t0} ms after the words were recognised" + audioPath()) },
        ) { err ->
            if (my != turn) return@speak
            if (err != null) add(chat, Who.NOTE, err)
            endTurn()
            after?.invoke()
        }
    }

    /**
     * 4.5.0: the Device check's P4 and P5: speaks [text] as an answer (it's what "repeat" says again). During voice chat
     * the listening turn is dropped and the chat listens again afterwards, so talking over it is a real barge-in.
     */
    fun sayAsAnswer(text: String) {
        if (phase != Phase.IDLE) { if (session != null) dropChatTurn() else stop() }
        val my = ++turn
        mode = Mode.CHAT
        phase = Phase.SPEAKING
        add(chat, Who.AI, text)
        changed()
        tune()
        speech.speak(text, replyTag(), throughCall = false, leadInMs = leadIn()) { if (my == turn) endTurn() }
    }

    /** 4.5.0: the voice chat's mic, in plain words, or null when voice chat is off. */
    val voiceChatRoute: MicRoute? get() = session?.route

    /** Says something outside a voice turn (a battery level that arrived a moment later). */
    fun say(text: String) {
        if (phase != Phase.IDLE) { note(text); return }
        val my = ++turn
        mode = Mode.CHAT
        phase = Phase.SPEAKING
        add(chat, Who.NOTE, text)
        changed()
        tune()
        speech.speak(text, replyTag(), throughCall = false, leadInMs = leadIn()) { if (my == turn) endTurn() }
    }

    fun clearPendingConfirm() { pendingConfirm = null }

    private fun audioPath(): String = when {
        throughCallNow() -> ", through the glasses' call audio"
        route.headsetConnected() -> ", through media audio (the glasses when they're the phone's audio device)"
        else -> ", through the phone"
    }

    private fun logTiming(raw: String) {
        val line = raw + (micNote?.let { "; mic: $it" } ?: "")
        lastTiming = line
        glasses.addLog("Voice timing: $line")
        changed()
    }

    // ---------------- AI answers, streamed ----------------

    // ---------------- 4.2 hooks (FeatureRunner) ----------------

    /** Look with me: the newest live picture (JPEG) for each chat question, or null. Main thread. */
    @Volatile var frameSource: (() -> ByteArray?)? = null
    /** When the last chat question was asked (look with me ends after 2 idle minutes). */
    @Volatile var lastAskAt = 0L; private set
    /** Bystander privacy: turns a photo's JPEG into the one sent to the AI (faces blurred), given the question. */
    @Volatile var photoFilter: ((ByteArray, String) -> ByteArray)? = null

    private fun askAi(my: Int, m: Mode, text: String, onHistory: ((AiTurn) -> Unit)? = null) {
        val lines = log(m)
        phase = Phase.THINKING
        changed()
        val system: String
        val turns: List<AiTurn>
        val speakTag: String
        if (m == Mode.CHAT) lastAskAt = SystemClock.elapsedRealtime()
        // 4.2 look with me: the newest live picture rides on the question.
        val frame = if (m == Mode.CHAT) runCatching { frameSource?.invoke() }.getOrNull()?.let { j -> photoFilter?.let { f -> runCatching { f(j, text) }.getOrDefault(j) } ?: j } else null
        // 4.2 live web answers: a question about current facts gets Google Search instead of the app's functions.
        // 4.4.0: that goes to Gemini whenever its key is saved, even when Claude answers everything else.
        val gemKey = prefs.aiKey(AiProvider.GEMINI) != null
        // 4.4.1: not when the words name something the app does ("set a timer right now"): that needs the functions.
        val search = m == Mode.CHAT && WebSearchGate.wanted(gemKey, prefs.webAnswers, text, frame != null)
        // 4.4.0: who answers ([AiRoute]): Claude when its key is saved (Settings › Advanced › Answers from), else Gemini.
        val provider = if (search) AiProvider.GEMINI else answerProvider()
        val key = prefs.aiKey(provider) ?: ""
        val model = prefs.aiModel(provider)
        // 4.0 simple commands: a voice-chat turn carries the app's functions, so free speech can work the app.
        // 4.4.0: Claude gets the same 12 functions as tools (Messages API tool use), run by the same command runner.
        val tools = m == Mode.CHAT && commands != null && !search
        // 4.3.0: 12 core functions, plus each Advanced › Experiments one only while it's on (33 before).
        val on = Experiment.values().filter { prefs.experiment(it) }.toSet()
        val functions = FnCalls.declarations(on)
        if (m == Mode.CHAT) {
            system = (if (tools) FnCalls.toolsPrompt(prefs.replyLanguage, on) else AiWire.systemPrompt(prefs.replyLanguage, spoken = true)) +
                (if (frame != null) "\n" + FeatureWire.LOOK_RULE else "")
            turns = history.takeLast(prefs.historyLimit) + AiTurn(true, text)
            speakTag = replyTag()
        } else {
            system = AiWire.translationPrompt(prefs.translateFrom, prefs.translateTo)
            turns = listOf(AiTurn(true, text))
            speakTag = Languages.byName(prefs.translateTo).tag
        }
        val speakIt = m != Mode.CHAT || prefs.speakChatAnswers
        val t0 = speech.resultAt.takeIf { it > 0 && SystemClock.elapsedRealtime() - it < 5_000 } ?: SystemClock.elapsedRealtime()
        val buf = StringBuilder()
        val splitter = SentenceSplitter(Tuning.now[Knob.S3])
        var shown: Line? = null
        var firstTextAt = 0L
        var speaking = false
        var lastPaint = 0L

        fun finishAfterSpeech(err: String?) {
            if (my != turn) return
            if (err != null) add(lines, Who.NOTE, err)
            endTurn()
        }
        fun startSpeech() {
            if (speaking) return
            speaking = true
            phase = Phase.SPEAKING
            tune()
            speech.beginStream(speakTag, throughCall = throughCallNow(), leadInMs = leadIn(), onFirstAudio = {
                stampsDone()
                val now = SystemClock.elapsedRealtime()
                logTiming("heard → first text ${firstTextAt - t0} ms → first audio ${now - t0} ms (${provider.label}, streamed${audioPath()})")
            }) { err -> finishAfterSpeech(err) }
        }
        fun show(textNow: String) {
            val i = shown?.let { s -> lines.indexOfLast { it === s } } ?: -1
            val line = Line(Who.AI, textNow)
            if (i >= 0) lines[i] = line else { lines += line; while (lines.size > 60) lines.removeAt(0) }
            shown = line
        }
        var callSeen = false
        fun onCall() {
            if (my != turn || callSeen) return
            // The model chose a function: whatever it started saying is dropped; the phone speaks the result.
            callSeen = true
            if (speaking) { speech.stopSpeaking(); speaking = false }
        }
        fun onPiece(piece: String) {
            if (my != turn || callSeen) return
            if (firstTextAt == 0L) { firstTextAt = SystemClock.elapsedRealtime(); stamp(VoiceStamps.Stage.TOKEN) }
            buf.append(piece)
            show(buf.toString().trim())
            if (speakIt) splitter.feed(piece).forEach { sentence -> startSpeech(); speech.streamSentence(sentence) }
            val now = SystemClock.elapsedRealtime()
            if (now - lastPaint > 150) { lastPaint = now; changed() }
        }

        stamp(VoiceStamps.Stage.REQUEST)
        io.execute {
            // 4.3.0: voice turns ask for no thinking ([Thinking]): 0.5-2 s sooner to the first word.
            fun once(useModel: String): AiClient.Answer =
                if (tools) AiClient.askWithTools(key, useModel, system, turns, onCall = { main.post { onCall() } }, image = frame,
                    functions = functions, fast = true, provider = provider, limitMs = Tuning.ms(Knob.A10)) { piece -> main.post { onPiece(piece) } }
                else AiClient.Answer(AiClient.askStreaming(provider, key, useModel, system, turns, image = frame, search = search,
                    onSources = { sites -> main.post { WebAnswers.sourcesLine(sites)?.let { if (my == turn) add(lines, Who.NOTE, it) } } },
                    fast = true, limitMs = Tuning.ms(Knob.A10),
                ) { piece -> main.post { onPiece(piece) } }, emptyList())
            if (provider == AiProvider.GEMINI) runCatching { AiClient.refreshGeminiModels(prefs) }
            var result = runCatching { once(if (provider == AiProvider.GEMINI) prefs.aiModel(provider) else model) }
            // 4.0: a model the app picked that Google has since retired (404): read the list again and ask once more.
            result.exceptionOrNull()?.let { e ->
                if (provider == AiProvider.GEMINI && buf.isEmpty() && AiClient.modelGone(e, prefs)) {
                    main.post { glasses.addLog("Gemini: ${model} is gone; now using ${prefs.aiModel(provider)}") }
                    result = runCatching { once(prefs.aiModel(provider)) }
                }
            }
            val askMs = SystemClock.elapsedRealtime() - t0
            main.post {
                if (my != turn) return@post
                val calls = result.getOrNull()?.calls.orEmpty()
                // 4.4.0: one line per answer saying who answered and how (the Device check reads it).
                glasses.addLog("AI: ${provider.label} ($model) " + when {
                    result.isFailure -> "failed: ${result.exceptionOrNull()?.message}"
                    calls.isNotEmpty() -> "chose ${calls.joinToString { it.name }}"
                    else -> "answered"
                } + " in $askMs ms" + (if (tools) ", with the app's ${functions.size} functions" else if (search) ", with Google Search" else "") +
                    (if (provider == AiProvider.CLAUDE) AiClient.lastClaudeCache?.let { "; $it" } ?: "" else ""))
                if (calls.isNotEmpty()) { onCall(); handleCalls(my, text, calls, shown, onHistory, provider); return@post }
                result.map { it.text }.onSuccess { reply ->
                    show(reply)
                    if (m == Mode.CHAT) {
                        val you = AiTurn(true, text)
                        history += you
                        onHistory?.invoke(you)
                        history += AiTurn(false, HistoryCap.answer(reply))
                        while (history.size > maxOf(prefs.historyLimit, 1) * 2) history.removeAt(0)
                    }
                    if (speakIt) {
                        splitter.flush()?.let { startSpeech(); speech.streamSentence(it) }
                        if (speaking) { speech.endStream(); changed() } else endTurn()
                    } else {
                        logTiming("heard → answer shown ${SystemClock.elapsedRealtime() - t0} ms (${provider.label}, not spoken)")
                        endTurn()
                    }
                }.onFailure { e ->
                    val msg = e.message ?: "Something went wrong. Try again."
                    if (buf.isEmpty()) {
                        add(lines, Who.ERROR, msg)
                        if (speaking) speech.stopSpeaking()
                        endTurn()
                    } else {
                        add(lines, Who.NOTE, "The answer was cut off: $msg")
                        if (speaking) { splitter.flush()?.let { speech.streamSentence(it) }; speech.endStream(); changed() } else endTurn()
                    }
                }
            }
        }
    }

    /** 4.3.0: a second executor (4.4.0: the transcription's), so it never waits behind a chat request. */
    private val sttIo = Executors.newSingleThreadExecutor()

    /**
     * 4.0: the model chose app functions (docs/SIMPLE-COMMANDS.md §2.4): each becomes the same command the
     * offline matcher makes and runs through [runCommand] (so deleting or clearing still asks for a spoken
     * yes), at most three, in order. A call that can't be done as asked gets one short question back.
     */
    private fun handleCalls(my: Int, text: String, calls: List<FnCall>, shownLine: Line?, onHistory: ((AiTurn) -> Unit)? = null,
                            provider: AiProvider = answerProvider()) {
        shownLine?.let { s -> chat.removeAll { it === s } }
        calls.take(FnCalls.MAX_CALLS).forEach { add(chat, Who.NOTE, FnCalls.describe(it)) }
        glasses.addLog("Voice: ${provider.label} " + calls.joinToString("; ") { FnCalls.describe(it) })
        val plan = FnCalls.plan(calls)
        AiTurn(true, text).let { you -> history += you; onHistory?.invoke(you) }
        history += AiTurn(false, if (plan.askBack != null && plan.matches.isEmpty()) plan.askBack else "(done: " + calls.joinToString(", ") { it.name } + ")")
        while (history.size > maxOf(prefs.historyLimit, 1) * 2) history.removeAt(0)
        if (plan.matches.isEmpty()) {
            val q = plan.askBack ?: "Sorry, I couldn't do that. Try saying it another way."
            add(chat, Who.AI, q)
            phase = Phase.SPEAKING
            changed()
            tune()
            speech.speak(q, replyTag(), throughCall = throughCallNow(), leadInMs = leadIn()) { err ->
                if (my != turn) return@speak
                if (err != null) add(chat, Who.NOTE, err)
                endTurn()
                // Listen once more for the missing piece; the answer goes back to Gemini with the history.
                if (plan.askBack != null) main.post { if (phase == Phase.IDLE && my == turn) startTurn(Mode.CHAT) }
            }
            return
        }
        runMatches(my, plan.matches)
    }

    /** Runs commands one after another, each spoken before the next starts. */
    private fun runMatches(my: Int, list: List<Match>) {
        if (my != turn) return
        val first = list.firstOrNull() ?: run { endTurn(); return }
        val rest = list.drop(1)
        runCommand(my, first, confirmed = false, next = if (rest.isEmpty()) null else ({ runMatches(my, rest) }))
    }

    /** "How do you say … in …": one translation, spoken in that language's voice, not kept in the history. */
    fun sayIn(phrase: String, language: String) {
        if (phase != Phase.IDLE) { if (session != null) dropChatTurn() else stop() }
        if (!hasKey()) { note(needKey(voice = true)); return }
        val my = ++turn
        mode = Mode.CHAT
        phase = Phase.THINKING
        changed()
        val provider = prefs.aiProvider
        val key = prefs.aiKey(provider) ?: ""
        val model = prefs.aiModel(provider)
        val system = AiWire.translationPrompt(prefs.replyLanguage, language)
        val t0 = SystemClock.elapsedRealtime()
        io.execute {
            val result = runCatching { AiClient.ask(provider, key, model, system, listOf(AiTurn(true, phrase)), limitMs = Tuning.ms(Knob.A10)) }
            main.post {
                // 4.5.0: one AI line for a translation too (the Device check's P7 reads it).
                glasses.addLog("AI: ${provider.label} ($model) " + (result.exceptionOrNull()?.let { "failed: ${it.message}" } ?: "answered") +
                    " in ${SystemClock.elapsedRealtime() - t0} ms (a translation into $language)")
                if (my != turn) return@post
                result.onSuccess { reply ->
                    add(chat, Who.AI, reply)
                    phase = Phase.SPEAKING
                    changed()
                    tune()
                    speech.speak(reply, Languages.byName(language).tag, throughCall = false, leadInMs = leadIn()) { err ->
                        if (my != turn) return@speak
                        if (err != null) add(chat, Who.NOTE, err)
                        endTurn()
                    }
                }.onFailure { e ->
                    add(chat, Who.ERROR, e.message ?: "Something went wrong. Try again.")
                    endTurn()
                }
            }
        }
    }

    /** Reads any text aloud in the reply language, through the glasses when they're the headset. */
    fun readAloud(text: String) {
        // 4.4.1: during voice chat only the turn that listens is dropped; the chat goes on after the answer (4.4.0's
        // stop() ended voice chat whenever a photo answer came in).
        if (phase != Phase.IDLE) { if (session != null) dropChatTurn() else stop() }
        val my = ++turn
        mode = Mode.READ_ALOUD
        phase = Phase.SPEAKING
        changed()
        val go: (Boolean) -> Unit = { via ->
            if (my == turn) {
                throughGlasses = via
                tune()
                speech.speak(text, replyTag(), throughCall = throughCallNow(), leadInMs = leadIn()) { err ->
                    if (my == turn) {
                        if (err != null) { photoError = err }
                        endTurn()
                    }
                }
            }
        }
        // 4.4.0: always media audio (call audio was cut from the voice path).
        main.post { go(false) }
    }

    /**
     * 4.4.1: drops the voice-chat turn that's listening (or speaking) without ending the chat; the next [endTurn] (after
     * whatever is said now) listens again.
     */
    private fun dropChatTurn() {
        val ss = session ?: return
        turn++
        synchronized(ss.lock) { ss.capturing = false }
        main.removeCallbacks(sessionNext)
        partialMatch?.let { main.removeCallbacks(it) }; partialMatch = null
        holdParts.clear()
        speech.cancelListening()
        speech.stopSpeaking()
        phase = Phase.IDLE
        partial = null
        level(-120.0)
    }

    private fun tune() {
        speech.rate = prefs.ttsRate
        speech.pitch = prefs.ttsPitch
        lastAudioAt = SystemClock.elapsedRealtime()
    }

    /**
     * Stops listening, thinking or talking right away. [cancelFeatures]: "stop" also cancels an SOS countdown, the
     * find tone and a photo timer; 4.2.2: leaving the app doesn't (false).
     */
    fun stop(cancelFeatures: Boolean = true) {
        turn++
        probeFailed("stopped")
        endVoiceChat("stopped")
        stopSpp()
        stopParked()
        pendingConfirm = null
        if (cancelFeatures) commands?.cancelPending()
        speech.cancelListening()
        speech.stopSpeaking()
        phase = Phase.IDLE
        partial = null
        changed()
    }

    private fun endTurn() {
        if (phase == Phase.SPEAKING) lastAudioAt = SystemClock.elapsedRealtime()
        stopSpp()
        probeFailed(lastVoiceError ?: "nothing was heard")
        phase = Phase.IDLE
        partial = null
        // 4.1: hands-free voice chat listens again by itself.
        session?.let { ss ->
            main.removeCallbacks(sessionNext)
            main.postDelayed(sessionNext, if (VoicePlan.streamed(ss.route)) SESSION_GAP_MS else ss.gate.tailMs)
        }
        changed()
    }


    /** Lets go of the glasses' call link at once (Live view needs it free). 4.4.0: the voice path holds none. */
    fun releaseAudio() {}

    /** 4.4.1: "clear the chat" by voice: the conversation goes, the turn (and voice chat) goes on to say "Cleared." */
    fun clearHistory() {
        chat.clear()
        history.clear()
        changed()
    }

    fun clearChat() {
        if (mode == Mode.CHAT && phase != Phase.IDLE) stop()
        chat.clear()
        history.clear()
        changed()
    }

    fun clearTranslations() {
        if (mode == Mode.TRANSLATE && phase != Phase.IDLE) stop()
        translations.clear()
        changed()
    }

    // ---------------- photos ----------------

    /** 4.5.0: the live picture (JPEG) while live view is on screen, or null; set by the activity. */
    @Volatile var liveFrameSource: (() -> ByteArray?)? = null

    /** [voice]: asked by a voice command, so the answer is read aloud and kept in the chat. */
    fun askPhoto(uri: Uri, question: String, voice: Boolean = false, source: String = "gallery") =
        askPhotoWith(uri, null, question, voice, source)

    /**
     * 4.5.0: a question about [uri] or about [jpeg] (the live picture). One "AI: … answered in N ms (a photo question;
     * photo: glasses / live frame / gallery; faces blurred: n)" line per answer, so the Device check can measure it.
     */
    private fun askPhotoWith(uri: Uri?, jpegIn: ByteArray?, question: String, voice: Boolean, source: String) {
        if (photoBusy) return
        val q = question.trim()
        if (q.isEmpty()) { photoError = "Type a question or pick one of the buttons."; changed(); return }
        if (!hasKey()) { photoError = needKey(voice); changed(); return }
        val my = ++photoTurn
        val provider = prefs.aiProvider
        val key = prefs.aiKey(provider) ?: ""
        val model = prefs.aiModel(provider)
        val system = AiWire.systemPrompt(prefs.replyLanguage, spoken = false)
        if (uri != null) photoUri = uri
        photoQuestion = q
        photoAnswer = null
        photoError = null
        photoBusy = true
        photoStatus = "Preparing the photo…"
        changed()
        val t0 = SystemClock.elapsedRealtime()
        io.execute {
            var blurred = 0
            val result = runCatching {
                val raw = jpegIn ?: ImagePrep.jpegForAi(app.contentResolver, uri!!, 1280)
                // 4.2: faces blurred before sending, when that setting is on and the question isn't about a person.
                FaceTools.lastBlurred = 0
                val jpeg = photoFilter?.let { f -> runCatching { f(raw, q) }.getOrDefault(raw) } ?: raw
                blurred = FaceTools.lastBlurred
                main.post { if (my == photoTurn) { photoStatus = "Asking ${provider.label}…"; changed() } }
                AiClient.ask(provider, key, model, system, listOf(AiTurn(true, q)), jpeg, limitMs = Tuning.ms(Knob.A11))
            }
            main.post {
                glasses.addLog("AI: ${provider.label} ($model) " + (result.exceptionOrNull()?.let { "failed: ${it.message}" } ?: "answered") +
                    " in ${SystemClock.elapsedRealtime() - t0} ms (a photo question; photo: $source; faces blurred: $blurred)")
                if (my != photoTurn) return@post
                photoBusy = false
                photoStatus = null
                result.onSuccess { answer ->
                    photoAnswer = answer
                    changed()
                    if (voice) { add(chat, Who.AI, answer); changed() }
                    if (voice || prefs.speakPhotoAnswers) readAloud(answer)
                }.onFailure { e ->
                    photoError = when (e) {
                        is AiException -> e.message
                        is SecurityException -> "The app lost permission to read that photo. Pick it again."
                        else -> "Couldn't use that photo: ${e.message ?: "unknown problem"}."
                    }
                    changed()
                    if (voice) photoError?.let { say(it) }
                }
            }
        }
    }

    /** Fires the glasses' camera, waits for the picture to arrive over Bluetooth, then asks about it. */
    fun captureAndAsk(question: String, voice: Boolean = false) {
        if (photoBusy) { if (voice) say("I'm still working on the last photo."); return }
        if (!hasKey()) { photoError = needKey(voice); changed(); return }
        if (glasses.state != XkGlasses.State.READY) {
            // 4.6.0: no photo can be taken just now, but live view is open: its cleaned picture answers instead.
            if (glasses.state == XkGlasses.State.BUSY) runCatching { liveFrameSource?.invoke() }.getOrNull()?.let { jpeg ->
                glasses.addLog("Voice: the glasses are busy, so the live picture (cleaned, 640×480) is used for \"${question.take(40)}\"")
                askPhotoWith(null, jpeg, question, voice, "live frame")
                return
            }
            photoError = if (glasses.state == XkGlasses.State.BUSY) "The glasses are busy. Try again in a moment."
            else "Connect the glasses on the Glasses tab first."
            changed(); if (voice) say(photoError!!); return
        }
        // 4.5.0 (Fine-tuning L12): with live view open, the live picture can answer at once (no 6 s photo). 4.6.0: a new
        // photo is the default (640×480 reads small text far better); the live picture goes cleaned, not sharpened.
        if (Tuning.now[Knob.L12] == 0) runCatching { liveFrameSource?.invoke() }.getOrNull()?.let { jpeg ->
            glasses.addLog("Voice: the live picture is used for \"${question.take(40)}\" (live view is open)")
            askPhotoWith(null, jpeg, question, voice, "live frame")
            return
        }
        val my = ++photoTurn
        val before = glasses.lastPhoto
        var sawBusy = false
        photoBusy = true
        photoAnswer = null
        photoError = null
        photoQuestion = question.trim()
        photoStatus = "Taking a photo with the glasses…"
        changed()

        lateinit var watcher: XkGlasses.Listener
        val timeout = Runnable {
            glasses.removeListener(watcher)
            if (my == photoTurn && photoBusy) {
                photoBusy = false
                photoStatus = null
                photoError = "The glasses didn't send a photo in time. Try again."
                changed()
                if (voice) say(photoError!!)
            }
        }
        watcher = XkGlasses.Listener {
            if (my != photoTurn) { glasses.removeListener(watcher); main.removeCallbacks(timeout); return@Listener }
            val now = glasses.lastPhoto
            if (now != null && now != before) {
                glasses.removeListener(watcher)
                main.removeCallbacks(timeout)
                photoBusy = false
                askPhoto(now, question, voice, source = "glasses")
                return@Listener
            }
            when (glasses.state) {
                XkGlasses.State.BUSY -> {
                    sawBusy = true
                    glasses.busyText?.let { photoStatus = it; changed() }
                }
                XkGlasses.State.READY, XkGlasses.State.IDLE -> if (sawBusy || glasses.state == XkGlasses.State.IDLE) {
                    glasses.removeListener(watcher)
                    main.removeCallbacks(timeout)
                    photoBusy = false
                    photoStatus = null
                    photoError = glasses.lastError ?: "The glasses didn't send a photo. Try again."
                    changed()
                    if (voice) say(photoError!!)
                }
                XkGlasses.State.CONNECTING -> {}
            }
        }
        glasses.addListener(watcher)
        main.postDelayed(timeout, Tuning.ms(Knob.A11))
        glasses.takePhoto()
    }

    fun cancelPhoto() {
        photoTurn++
        photoBusy = false
        photoStatus = null
        changed()
    }

    companion object {
        /**
         * 3.3: listen once more with the phone's mic after "didn't catch that" (no match, timeout) or an
         * audio error, when the first try used the glasses' mic or the app's own recording. Only once.
         */
        fun shouldRetryWithPhone(code: Int, glassesOrFed: Boolean, alreadyRetried: Boolean): Boolean =
            !alreadyRetried && glassesOrFed && code in setOf(
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_AUDIO,
            )

        /** 3.7: why the glasses' data-link mic can't be used with only a Claude key. */
        const val SPP_NEEDS_GEMINI = "the glasses' data-link mic needs a Gemini key (Claude doesn't take audio)"


        /** 4.5.0: a voice-chat turn's end-of-speech detector from Fine-tuning (V3 pause, V5 nothing said, V6 longest). */
        fun chatVad(startInSpeech: Boolean = false): VadPlus =
            VadPlus.chat(Tuning.now[Knob.V3], Tuning.now[Knob.V5], Tuning.now[Knob.V6], startInSpeech)

        /** 4.1: voice chat ends after this long with no question (4.5.0: Fine-tuning V11). */
        const val SESSION_IDLE_MS = 60_000L
        /** 4.1: the pause before voice chat listens again (the echo gate covers the reply's tail itself). */
        const val SESSION_GAP_MS = 150L


        @Volatile private var instance: Assistant? = null

        fun get(context: Context, prefs: Prefs): Assistant =
            instance ?: synchronized(this) { instance ?: Assistant(context, prefs).also { instance = it } }
    }
}
