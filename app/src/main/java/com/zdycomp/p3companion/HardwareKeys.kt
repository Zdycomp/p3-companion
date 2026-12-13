package com.zdycomp.p3companion

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent

/**
 * 4.1: the glasses' Bluetooth headset keys and volume, the Android side of [Gesture] / [VolumePolicy].
 *
 * - Media keys (AVRCP play/pause, next, previous, and the headset hook) reach a [MediaSession] that is
 *   active only during voice chat, or always when Settings asks for it, so music apps keep their keys
 *   otherwise. Each key press is logged with its key code (hardware test T1) and handed to [onGesture].
 * - 4.2.4: the app claims the keys with one short silent clip (Android routes them to the app that played last) and
 *   keeps "playing" in its session's state; it loops no audio (4.5.0 cut the "Keep audio link open for taps" setting),
 *   and plays nothing while voice, call audio, the glasses' mic, speech, a photo or live view uses the Bluetooth link
 *   (in live view one clip only after another app's music took the keys; [MediaKeys.audioPlan]).
 * - The phone's media and call volume are watched; each change is logged with the glasses' name
 *   (hardware test T8: whether the glasses follow it as absolute volume); during voice chat on call
 *   audio the call stream is kept at the same loudness as media, so the reply sounds the same.
 */
object HardwareKeys {
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var observer: ContentObserver? = null
    private var lastMusic = -1
    private var lastCall = -1

    /** Main thread: a key from the glasses (or any headset) turned into a gesture. */
    @Volatile var onGesture: ((Gesture) -> Unit)? = null
    /** Where the lines go (the connection log). */
    @Volatile var log: ((String) -> Unit)? = null
    /** While true (voice chat on call audio), call volume follows media volume; the user's call volume is left alone otherwise. */
    @Volatile var syncCallVolume = false

    /** Sets call volume to media's loudness now. */
    fun syncNow(context: Context) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val want = VolumePolicy.mapStep(am.getStreamVolume(AudioManager.STREAM_MUSIC), am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, want, 0)
        }
    }

    /** The phone's media volume as "9 of 15", for the Hardware tests screen. */
    @Volatile var volumeText: String = "?"; private set

    fun gestureFor(keyCode: Int): Gesture? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> Gesture.MEDIA_PLAY_PAUSE
        KeyEvent.KEYCODE_MEDIA_NEXT -> Gesture.MEDIA_NEXT
        // 4.2.3: previous is the glasses' double tap too (they send next or previous by the reported state).
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Gesture.MEDIA_NEXT
        KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> Gesture.VOICE_KEY
        else -> null
    }

    // ---------------- 4.2: taps as media keys (docs/PROTOCOL-RESEARCH.md §5) ----------------

    /** Who the taps go to (Settings › Glasses buttons). */
    @Volatile var control: () -> TapsControl = { TapsControl.APP }
    /** Whether the glasses are connected now. */
    @Volatile var glassesConnected: () -> Boolean = { false }
    /** 4.2.2: whether the tap's action works with the app off screen (then the keys may stay with the app there). */
    @Volatile var worksInBackground: () -> Boolean = { false }
    /** 4.2.2: true while the app is on screen (onStart to onStop). */
    @Volatile var foreground = false

    /**
     * 4.2.2: sets [control], [glassesConnected] and [worksInBackground] from the application context, so nothing here
     * holds on to an activity.
     */
    fun install(context: Context) {
        val app = context.applicationContext
        control = { Prefs(app).tapsControl }
        glassesConnected = { XkGlasses.get(app, Prefs(app)).state.let { it == XkGlasses.State.READY || it == XkGlasses.State.BUSY } }
        worksInBackground = {
            val p = Prefs(app)
            p.tapsControl == TapsControl.APP && p.keepConnectedInBackground && KeyOwnership.tapWorksInBackground(p.gestureMap, p.aiKey() != null)
        }
    }
    /** Double press of play/pause has an action (otherwise a press fires at once). */
    @Volatile var waitForDouble = true
    /** Full glasses test: every key down and up, raw (name, code, down, ms since boot). */
    @Volatile var keyTap: ((String, Int, Boolean, Long) -> Unit)? = null
    /**
     * 4.2.1: while true (the Full glasses test or a hardware test is capturing keys), the session is held and kept
     * whatever the connection, voice chat or other apps' audio do. 4.2.0's media-key step lost the keys this way.
     */
    @Volatile var pinned = false
    /** True while the app's media session holds the keys. */
    val holding: Boolean get() = session != null
    /** Another app is playing music now (then the keys stay with it). */
    @Volatile var otherMusicPlaying = false; private set
    private var mapper: MediaKeyMapper? = null
    private var mapperWaits = true
    /**
     * 4.2.2: the keys went to another app's music. They stay there after its music stops (so the glasses' tap can
     * resume it) until the app comes on screen again or the glasses connect anew ([reclaim]).
     */
    @Volatile private var yieldedToMusic = false
    private var wasConnected = false
    private var playbackWatch: AudioManager.AudioPlaybackCallback? = null
    private var lastVoiceChat = false
    private var lastAlways = false
    private val pollKeys = Runnable { mapper?.poll(SystemClock.elapsedRealtime())?.forEach { onGesture?.invoke(it) } }

    private fun mapperNow(): MediaKeyMapper {
        val w = waitForDouble
        return mapper?.takeIf { mapperWaits == w } ?: MediaKeyMapper(waitForDouble = w).also { mapper = it; mapperWaits = w }
    }

    /** 4.2.3: true while a glasses feature runs (voice chat, a guide, a page scan, a meeting, look with me). */
    @Volatile var featureActive: () -> Boolean = { false }
    /** 4.2.3: how the keys are held now ([MediaKeys.KeyMode]). */
    @Volatile var mode = MediaKeys.KeyMode.RELEASE; private set
    /**
     * 4.2.4: why the app's own audio must stay off the Bluetooth link now ([MediaKeys.audioBusy]: live view, a photo,
     * call audio, the glasses' mic, voice, speech, a recording), or null. Set by the activity.
     */
    @Volatile var audioBusy: () -> MediaKeys.Busy? = { null }
    /** 4.2.4: the 4.2.3 silent loop while the app owns the keys; 4.5.0 (F49) cut its setting, so it stays off. */
    @Volatile var keepAudioLink: () -> Boolean = { false }
    /** 4.2.4: the Quick check's "audio link open" phase: the silent loop plays whatever else runs. */
    @Volatile private var testLink = false
    /**
     * 4.2.4: a claim clip is due: the app just took the keys, came on screen, or another app played music since. It
     * plays as soon as nothing is [audioBusy].
     */
    @Volatile private var claimNeeded = false
    /** 4.2.4: another app's music played since the app last claimed the keys, so they may be that app's now. */
    @Volatile private var keysLost = false
    /** The looping silent clip (the setting, or the Quick check). */
    private var loop: AudioTrack? = null
    @Volatile private var loopOn = false
    /** 4.2.4: the short claim clip is playing. */
    @Volatile private var clipOn = false
    /** When the app's own audio last stopped: a moment after, a change report may still list it. */
    @Volatile private var ownStoppedAt = -LOOP_GRACE_MS
    private var lastBusy: MediaKeys.Busy? = null
    private var appContext: Context? = null
    private val tick = Runnable { appContext?.let { refresh(it, lastVoiceChat, lastAlways) } }

    /** 4.2.3: every raw key and session call the app got, with its time (ms since boot), for the Full glasses test. */
    data class RawKey(val name: String, val code: Int, val down: Boolean, val atMs: Long)
    private val raw = ArrayDeque<RawKey>()

    /** The raw keys and calls since [sinceMs] (ms since boot). */
    fun rawSince(sinceMs: Long): List<RawKey> = synchronized(raw) { raw.filter { it.atMs >= sinceMs } }

    private fun record(k: RawKey) = synchronized(raw) { raw.addLast(k); while (raw.size > 300) raw.removeFirst() }

    /** 4.2.3: what holds the keys now, in words, for the log and the Full glasses test. */
    fun describe(): String = when (mode) {
        MediaKeys.KeyMode.OWN -> "owned: session ${if (session?.isActive == true) "active" else "not active"}, state playing, " + audioWords()
        MediaKeys.KeyMode.HOLD -> "held (background hand-off): session ${if (session?.isActive == true) "active" else "not active"}"
        MediaKeys.KeyMode.RELEASE -> "handed back to other apps"
    }

    private fun audioWords(): String = when {
        loopPlaying() -> "silent loop playing (audio link kept open)"
        clipOn -> "claim clip playing"
        claimNeeded -> "claim clip waiting" + (lastBusy?.let { " (${it.label})" } ?: "")
        else -> "no app audio (claimed with a short clip)"
    }

    /** 4.2.4: true while the app's silent loop plays (the setting or the Quick check), for the Quick check's log. */
    fun loopPlaying(): Boolean = runCatching { loop?.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)

    /** Holds or hands back the media keys for the current state (screen, features, connection, music, the setting). */
    fun refresh(context: Context, voiceChat: Boolean, always: Boolean) {
        lastVoiceChat = voiceChat; lastAlways = always
        appContext = context.applicationContext
        watchPlayback(context)
        val connected = glassesConnected()
        if (connected && !wasConnected) yieldedToMusic = false // a new connection: the app may take the keys again
        wasConnected = connected
        val feature = runCatching { featureActive() }.getOrDefault(false)
        apply(context, MediaKeys.keyMode(control(), pinned, foreground, feature || voiceChat, connected, voiceChat,
            otherMusicPlaying || yieldedToMusic, always, worksInBackground()))
    }

    /**
     * 4.2.2: the app came on screen: keys given to another app's music (now stopped) may come back. 4.2.4: and a claim
     * clip is due (another app, a podcast or a video, may have played since without counting as music).
     */
    fun reclaim(context: Context, voiceChat: Boolean, always: Boolean) {
        yieldedToMusic = false
        claimNeeded = true
        refresh(context, voiceChat, always)
    }

    /**
     * 4.2.4: something that may use the Bluetooth link started or stopped (live view, voice, a photo): the app's own
     * audio follows at once (the loop stops, or a waiting claim clip plays). Any thread.
     */
    fun audioCheck() { main.post { if (mode != MediaKeys.KeyMode.RELEASE || loop != null) applyAudio(allowClip = true) } }

    /** 4.2.4: the glasses' and the assistant's changes, for [audioCheck] (static, so no screen is kept). */
    val glassesWatch = XkGlasses.Listener { audioCheck() }
    val assistantWatch = Assistant.Listener { audioCheck() }

    /** Music streams in [AudioManager.getActivePlaybackConfigurations], the app's own audio taken out: another app's music. */
    private fun musicIn(configs: List<AudioPlaybackConfiguration>): Boolean =
        !FindTone.playing && MediaKeys.otherMusic(configs.count { MediaKeys.isMusic(it.audioAttributes.usage, it.audioAttributes.contentType) },
            loopOn || clipOn || SystemClock.elapsedRealtime() - ownStoppedAt < LOOP_GRACE_MS)

    private fun watchPlayback(context: Context) {
        if (playbackWatch != null) return
        val app = context.applicationContext
        val am = app.getSystemService(AudioManager::class.java) ?: return
        val cb = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) = musicChanged(app, musicIn(configs))
        }
        // 4.2.2: music already playing when the app starts counts too (the callback only tells of changes).
        otherMusicPlaying = runCatching { musicIn(am.activePlaybackConfigurations) }.getOrDefault(false)
        if (otherMusicPlaying) yieldedToMusic = true
        runCatching { am.registerAudioPlaybackCallback(cb, main); playbackWatch = cb }
    }

    private fun musicChanged(app: Context, music: Boolean) {
        // 4.2.1: beeps and tones (the shutter, the app's own find tone) aren't another app's music.
        if (music == otherMusicPlaying) return
        otherMusicPlaying = music
        if (music) {
            yieldedToMusic = true
            // 4.2.4: the other app is now the latest player; a claim clip makes the app the latest again when it may.
            claimNeeded = true
            keysLost = true
            if (mode == MediaKeys.KeyMode.OWN) {
                // 4.2.3: on screen (or a feature running) the keys stay with the app.
                log?.invoke("Headset keys: music is playing in another app; the app keeps the keys while it's on screen or a feature runs")
                if (loopOn) kickLoop() else applyAudio(allowClip = true)
            } else {
                log?.invoke("Headset keys: music is playing in another app, so its play/pause keys stay with it")
                refresh(app, lastVoiceChat, lastAlways)
            }
        } else {
            // 4.2.2: the keys are never taken back here, so the glasses' tap can resume the music.
            log?.invoke("Headset keys: the other app's music stopped; its keys stay with it until the app is opened or the glasses connect again")
        }
    }

    /** 4.2.3: after the app's own audio stops, whether other music plays is read again (it no longer counts). */
    private fun recheckMusic(app: Context) {
        val am = app.getSystemService(AudioManager::class.java) ?: return
        runCatching { musicIn(am.activePlaybackConfigurations) }.getOrNull()?.let { musicChanged(app, it) }
    }

    private fun silentTrack(ms: Int, rate: Int): Pair<AudioTrack, Int> {
        val pcm = MediaKeys.silentPcm(ms, rate = rate)
        // A real media player (music), so Android counts the app as the one that played last.
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        t.write(pcm, 0, pcm.size)
        return t to pcm.size
    }

    /**
     * A short silent clip so Android routes media buttons to this app's session (it picks the app that played last).
     * 4.2.4: a music stream ([MediaKeys.CLAIM_MS]; 4.2.2's was a "sonification" one, which Android may not count as a
     * media player), on the main thread's schedule, never while [audioBusy].
     */
    fun playSilent(context: Context) {
        appContext = context.applicationContext
        main.post { if (!clipOn) playClaim() }
    }

    private fun playClaim() {
        claimNeeded = false
        keysLost = false
        clipOn = true
        val t = runCatching { silentTrack(Tuning.now[Knob.B5], LOOP_RATE).first }.getOrElse { e ->
            clipOn = false
            log?.invoke("Headset keys: the claim clip didn't play (${e.javaClass.simpleName})")
            return
        }
        runCatching { t.play() }.onFailure { e -> log?.invoke("Headset keys: the claim clip didn't play (${e.javaClass.simpleName})") }
        log?.invoke("Headset keys: short claim clip played (the app is the latest media player; no audio loops)")
        main.postDelayed({
            runCatching { t.stop() }
            runCatching { t.release() }
            clipOn = false
            ownStoppedAt = SystemClock.elapsedRealtime()
            appContext?.let { app -> main.postDelayed({ recheckMusic(app) }, LOOP_GRACE_MS + 200) }
        }, Tuning.now[Knob.B5] + 150L)
    }

    /**
     * 4.2.3: a silent clip that loops while the app owns the keys (4.2.4: only with "Keep audio link open for taps",
     * and never while [audioBusy]). Half a second of 8 kHz silence, looped in place: no work per loop.
     */
    private fun startLoop() {
        if (loopPlaying()) return
        loop?.let { t -> runCatching { loopOn = true; t.play() }; if (loopPlaying()) { claimNeeded = false; return }; stopLoop(recheck = false) }
        runCatching {
            val (t, n) = silentTrack(500, LOOP_RATE)
            t.setLoopPoints(0, n, -1)
            loopOn = true
            loop = t
            t.play()
            claimNeeded = false
            keysLost = false
            log?.invoke("Headset keys: silent loop playing (the audio link stays open while the app owns the keys)")
        }.onFailure { e -> loopOn = false; loop = null; log?.invoke("Headset keys: the silent loop didn't start (${e.javaClass.simpleName})") }
    }

    /** 4.2.3: pauses and plays the loop again, so Android counts the app as the latest player (another app played since). */
    private fun kickLoop() {
        val t = loop ?: return startLoop()
        runCatching { t.pause(); t.play() }
        claimNeeded = false
        keysLost = false
        if (!loopPlaying()) { stopLoop(recheck = false); startLoop() }
    }

    private fun stopLoop(recheck: Boolean = true) {
        val t = loop ?: return
        loop = null
        runCatching { t.pause(); t.flush(); t.stop() }
        runCatching { t.release() }
        loopOn = false
        ownStoppedAt = SystemClock.elapsedRealtime()
        if (recheck) appContext?.let { app ->
            log?.invoke("Headset keys: silent loop stopped")
            main.postDelayed({ recheckMusic(app) }, LOOP_GRACE_MS + 200)
        }
    }

    /**
     * 4.2.4: the app's own audio for the keys, now ([MediaKeys.audioPlan]): the loop on or off, a due claim clip.
     * [allowClip] false (right after a key): no clip, as the tap's own action (a voice turn) is about to use the link.
     */
    private fun applyAudio(allowClip: Boolean) {
        val busy = if (testLink || mode == MediaKeys.KeyMode.RELEASE) null else runCatching { audioBusy() }.getOrNull()
        if (busy != lastBusy) {
            if (busy != null && (loopOn || claimNeeded)) log?.invoke("Headset keys: the app's audio waits while ${busy.label} uses the link")
            lastBusy = busy
        }
        val plan = MediaKeys.audioPlan(mode, runCatching { keepAudioLink() }.getOrDefault(false), busy, claimNeeded, keysLost, testLink)
        if (plan.loop) { if (claimNeeded && loopOn) kickLoop() else startLoop() } else stopLoop()
        if (plan.clip && allowClip && !clipOn) playClaim()
    }

    /**
     * 4.2.4: the Quick check's audio-link phase: [on] plays the silent loop (as 4.2.3 always did on screen) whatever
     * else runs, so live view can be measured with and without it; off puts the usual rule back.
     */
    fun testAudioLink(context: Context, on: Boolean) {
        appContext = context.applicationContext
        main.post { testLink = on; applyAudio(allowClip = false) }
    }

    /** 4.2.3: "playing" with every transport action, so the glasses keep sending the same key. 4.2.4: only when it changed. */
    private fun assertPlaying(s: MediaSession) {
        val state = MediaKeys.stateAfterKey(mode) ?: return
        runCatching {
            if (!MediaKeys.needsPlayingState(s.controller.playbackState?.state, s.isActive)) return
            s.setPlaybackState(PlaybackState.Builder().setActions(MediaKeys.ACTIONS)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f, SystemClock.elapsedRealtime()).build())
            if (!s.isActive) s.isActive = true
        }
    }

    /** 4.2.3: after every key or call: playing again. 4.2.4: no clip right after a key (its action may need the link). */
    private fun afterKey() {
        session?.let { assertPlaying(it) }
        applyAudio(allowClip = false)
    }

    /** 4.2.3: the Full glasses test's media-key step: the keys made the app's again, now. */
    fun reassertNow(context: Context) {
        appContext = context.applicationContext
        main.post {
            if (mode != MediaKeys.KeyMode.OWN) return@post
            session?.let { assertPlaying(it) }
            claimNeeded = true
            if (loopOn) kickLoop() else applyAudio(allowClip = true)
        }
    }

    /**
     * 4.5.0: a key Android sent to [MediaButtonReceiver] because the session was inactive (the app in the background).
     * It goes the same way as a key the session got; the link's service is started when the glasses should stay connected.
     */
    fun fromReceiver(context: Context, intent: Intent) {
        @Suppress("DEPRECATION")
        val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return
        val app = context.applicationContext
        appContext = app
        main.post {
            val down = ev.action == KeyEvent.ACTION_DOWN
            if (!down && ev.action != KeyEvent.ACTION_UP) return@post
            if (down && ev.repeatCount == 0) log?.invoke("Key from the media-button receiver (app in the background): ${KeyEvent.keyCodeToString(ev.keyCode)}")
            onRawKey(KeyEvent.keyCodeToString(ev.keyCode), ev.keyCode, MediaKeys.kindOf(ev.keyCode), down, ev.repeatCount,
                (ev.flags and KeyEvent.FLAG_LONG_PRESS) != 0, SystemClock.elapsedRealtime())
            if (ev.repeatCount == 0 && down) afterKey()
        }
    }

    /** One raw key (down or up) from the session: logged with its time, recorded, and turned into gestures. */
    private fun onRawKey(name: String, code: Int, kind: MediaKeys.Kind?, down: Boolean, repeat: Int, longFlag: Boolean, now: Long) {
        if (repeat == 0) { record(RawKey(name, code, down, now)); keyTap?.invoke(name, code, down, now) }
        val at = MediaKeys.rawSuffix(now, mode.name)
        if (kind == null) {
            if (repeat == 0) log?.invoke("Key from the headset: $name ($code) ${if (down) "down" else "up"}, not used$at")
            return
        }
        val m = mapperNow()
        val out = (if (down) m.down(kind, now, repeat, longFlag) else m.up(kind, now)).map { MediaKeys.forGlasses(it) }
        // 4.2.3: every key down and up is logged with its time (repeats only when they make a gesture).
        if (repeat == 0 || out.isNotEmpty()) log?.invoke(MediaKeys.logLine(name, code, down, m.lastHeldMs, m.lastGapMs, out) + at)
        out.forEach { onGesture?.invoke(it) }
        if (m.waiting) { main.removeCallbacks(pollKeys); main.postDelayed(pollKeys, m.doubleMs + 30) }
    }

    /** 4.2.3: a session call (a controller's play, pause, stop, next, previous): one full press of that key. */
    private fun onCallback(name: String) {
        val now = SystemClock.elapsedRealtime()
        val kind = MediaKeys.callbackKind(name)
        onRawKey(name, -1, kind, true, 0, false, now)
        onRawKey(name, -1, kind, false, 0, false, now)
        afterKey()
    }

    private fun newSession(context: Context): MediaSession {
        val s = MediaSession(context.applicationContext, "P3 Companion")
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                @Suppress("DEPRECATION")
                val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                val down = ev.action == KeyEvent.ACTION_DOWN
                if (!down && ev.action != KeyEvent.ACTION_UP) return true
                val now = SystemClock.elapsedRealtime()
                onRawKey(KeyEvent.keyCodeToString(ev.keyCode), ev.keyCode, MediaKeys.kindOf(ev.keyCode), down, ev.repeatCount,
                    (ev.flags and KeyEvent.FLAG_LONG_PRESS) != 0, now)
                // 4.2.4: once a press (on the down; some headsets send no up), not on both the down and the up.
                if (ev.repeatCount == 0 && down) afterKey()
                return true
            }
            override fun onPlay() = onCallback(MediaKeys.CB_PLAY)
            override fun onPause() = onCallback(MediaKeys.CB_PAUSE)
            override fun onStop() = onCallback(MediaKeys.CB_STOP)
            override fun onSkipToNext() = onCallback(MediaKeys.CB_NEXT)
            override fun onSkipToPrevious() = onCallback(MediaKeys.CB_PREVIOUS)
        })
        // 4.5.0 (research #6): a receiver, so a tap that arrives while this session is inactive isn't dropped by Android.
        if (Tuning.on(Knob.B7)) runCatching {
            val c = context.applicationContext
            val cn = android.content.ComponentName(c, MediaButtonReceiver::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 31) s.setMediaButtonBroadcastReceiver(cn)
            else @Suppress("DEPRECATION") s.setMediaButtonReceiver(android.app.PendingIntent.getBroadcast(c, 0,
                Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(cn), android.app.PendingIntent.FLAG_IMMUTABLE))
        }
        // Media buttons go to the session that played last; "playing" while it's active.
        s.setPlaybackState(PlaybackState.Builder().setActions(MediaKeys.ACTIONS)
            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f, SystemClock.elapsedRealtime()).build())
        s.isActive = true
        return s
    }

    /**
     * Takes the media keys while [on] (as the current state says: owned, or the background hold) or hands them back.
     * A capturing test sets [pinned] first, so this owns them.
     */
    fun setActive(context: Context, on: Boolean) {
        appContext = context.applicationContext
        val m = when {
            !on -> MediaKeys.KeyMode.RELEASE
            pinned || mode == MediaKeys.KeyMode.OWN -> MediaKeys.KeyMode.OWN
            else -> MediaKeys.KeyMode.HOLD
        }
        apply(context, m)
    }

    private fun apply(context: Context, m: MediaKeys.KeyMode) {
        main.post {
            val was = mode
            mode = m
            when (m) {
                MediaKeys.KeyMode.RELEASE -> {
                    main.removeCallbacks(tick)
                    applyAudio(allowClip = false)
                    if (session != null) {
                        runCatching { session?.isActive = false; session?.release() }
                        session = null
                        log?.invoke("Headset keys: media keys handed back")
                    }
                }
                MediaKeys.KeyMode.HOLD, MediaKeys.KeyMode.OWN -> {
                    val created = session == null
                    if (created) runCatching {
                        session = newSession(context)
                        log?.invoke("Headset keys: the glasses' media keys now control the app")
                    }.onFailure { log?.invoke("Headset keys: couldn't take the media keys (${it.javaClass.simpleName})") }
                    // 4.2.4: a claim clip when the keys are taken (not a loop): Android then routes them here.
                    if (created || was == MediaKeys.KeyMode.RELEASE) claimNeeded = true
                    session?.let { assertPlaying(it) }
                    applyAudio(allowClip = true)
                    // While the keys are held the state is checked again every few seconds (a feature ended, the link freed).
                    main.removeCallbacks(tick)
                    main.postDelayed(tick, TICK_MS)
                }
            }
            if (was != m) log?.invoke("Headset keys: " + describe())
        }
    }

    private const val LOOP_RATE = 8_000
    private const val TICK_MS = 3_000L
    private const val LOOP_GRACE_MS = 1_000L

    /** Starts watching the phone's volume (idempotent). */
    fun watchVolume(context: Context, glassesName: () -> String?) {
        if (observer != null) return
        val app = context.applicationContext
        val am = app.getSystemService(AudioManager::class.java) ?: return
        val o = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                val music = am.getStreamVolume(AudioManager.STREAM_MUSIC); val mMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val call = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL); val cMax = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
                volumeText = "$music of $mMax"
                if (music != lastMusic && lastMusic >= 0) {
                    log?.invoke("Volume: media $music of $mMax (${VolumePolicy.percent(music, mMax)}%)" +
                        (glassesName()?.let { "; $it plays at this level if it supports absolute volume" } ?: ""))
                    // During voice chat on call audio, keep call audio as loud as media, so the reply sounds the same.
                    val want = VolumePolicy.mapStep(music, mMax, cMax).coerceAtLeast(1)
                    if (syncCallVolume && want != call) runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, want, 0) }
                } else if (call != lastCall && lastCall >= 0) log?.invoke("Volume: call audio $call of $cMax")
                lastMusic = music; lastCall = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            }
        }
        runCatching {
            app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, o)
            observer = o
            lastMusic = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            lastCall = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            volumeText = "$lastMusic of ${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
        }
    }

    /** One step of the phone's media volume (the glasses' speakers when they're the audio device). */
    fun stepVolume(context: Context, up: Boolean): String {
        val am = context.getSystemService(AudioManager::class.java) ?: return "No volume control."
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        val v = am.getStreamVolume(AudioManager.STREAM_MUSIC); val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return "Volume ${VolumePolicy.percent(v, max)}%."
    }
}
