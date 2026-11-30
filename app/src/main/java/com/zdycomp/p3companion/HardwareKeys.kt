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
    /** 4.2.3: the looping silent clip, while the app owns the keys ([MediaKeys.KeyMode.OWN]). */
    private var loop: AudioTrack? = null
    @Volatile private var loopOn = false
    /** When the loop last stopped: a moment after, a change report may still list it. */
    @Volatile private var loopStoppedAt = -LOOP_GRACE_MS
    /** 4.2.3: another app's music played since the loop last (re)started, so it may have the keys: start it again. */
    private var musicSinceKick = false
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
        MediaKeys.KeyMode.OWN -> "owned: session ${if (session?.isActive == true) "active" else "not active"}, state playing, silent loop " +
            if (loopPlaying()) "playing" else "not playing"
        MediaKeys.KeyMode.HOLD -> "held (background hand-off): session ${if (session?.isActive == true) "active" else "not active"}"
        MediaKeys.KeyMode.RELEASE -> "handed back to other apps"
    }

    private fun loopPlaying(): Boolean = runCatching { loop?.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)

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

    /** 4.2.2: the app came on screen: keys given to another app's music (now stopped) may come back. */
    fun reclaim(context: Context, voiceChat: Boolean, always: Boolean) {
        yieldedToMusic = false
        refresh(context, voiceChat, always)
    }

    /** Music streams in [AudioManager.getActivePlaybackConfigurations], the app's own loop taken out: another app's music. */
    private fun musicIn(configs: List<AudioPlaybackConfiguration>): Boolean =
        !FindTone.playing && MediaKeys.otherMusic(configs.count { MediaKeys.isMusic(it.audioAttributes.usage, it.audioAttributes.contentType) },
            loopOn || SystemClock.elapsedRealtime() - loopStoppedAt < LOOP_GRACE_MS)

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
            musicSinceKick = true
            if (mode == MediaKeys.KeyMode.OWN) {
                // 4.2.3: on screen (or a feature running) the keys stay with the app; the loop starts again to keep them.
                log?.invoke("Headset keys: music is playing in another app; the app keeps the keys while it's on screen or a feature runs")
                kickLoop()
            } else {
                log?.invoke("Headset keys: music is playing in another app, so its play/pause keys stay with it")
                refresh(app, lastVoiceChat, lastAlways)
            }
        } else {
            // 4.2.2: the keys are never taken back here, so the glasses' tap can resume the music.
            log?.invoke("Headset keys: the other app's music stopped; its keys stay with it until the app is opened or the glasses connect again")
        }
    }

    /** 4.2.3: after the loop stops, whether other music plays is read again (the loop no longer counts). */
    private fun recheckMusic(app: Context) {
        val am = app.getSystemService(AudioManager::class.java) ?: return
        runCatching { musicIn(am.activePlaybackConfigurations) }.getOrNull()?.let { musicChanged(app, it) }
    }

    /** A short silent clip so Android routes media buttons to this app's session (it picks the app that played last). */
    fun playSilent(context: Context) {
        val pcm = MediaKeys.silentPcm(300)
        Thread {
            runCatching {
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
                t.write(pcm, 0, pcm.size)
                t.play()
                Thread.sleep(450)
                t.stop(); t.release()
            }.onFailure { e -> main.post { log?.invoke("Headset keys: the silent clip didn't play (${e.javaClass.simpleName})") } }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 4.2.3: a silent clip that loops while the app owns the keys: a real media player ([AudioAttributes.USAGE_MEDIA],
     * music), so Android keeps routing the keys to the app's session and the glasses see audio playing (they send
     * pause, not play, for a tap). Half a second of 8 kHz silence, looped in place: no work per loop.
     */
    private fun startLoop() {
        if (loopPlaying()) return
        loop?.let { t -> runCatching { loopOn = true; t.play() }; if (loopPlaying()) { musicSinceKick = false; return }; stopLoop(recheck = false) }
        runCatching {
            val pcm = MediaKeys.silentPcm(500, rate = LOOP_RATE)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(LOOP_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
            t.write(pcm, 0, pcm.size)
            t.setLoopPoints(0, pcm.size, -1)
            loopOn = true
            loop = t
            t.play()
            musicSinceKick = false
            log?.invoke("Headset keys: silent loop playing (the app is the media player while it owns the keys)")
        }.onFailure { e -> loopOn = false; loop = null; log?.invoke("Headset keys: the silent loop didn't start (${e.javaClass.simpleName})") }
    }

    /** 4.2.3: pauses and plays the loop again, so Android counts the app as the latest player (another app played since). */
    private fun kickLoop() {
        val t = loop ?: return startLoop()
        runCatching { t.pause(); t.play() }
        musicSinceKick = false
        if (!loopPlaying()) { stopLoop(recheck = false); startLoop() }
    }

    private fun stopLoop(recheck: Boolean = true) {
        val t = loop ?: return
        loop = null
        runCatching { t.pause(); t.flush(); t.stop() }
        runCatching { t.release() }
        loopOn = false
        loopStoppedAt = SystemClock.elapsedRealtime()
        if (recheck) appContext?.let { app ->
            log?.invoke("Headset keys: silent loop stopped")
            main.postDelayed({ recheckMusic(app) }, LOOP_GRACE_MS + 200)
        }
    }

    /** 4.2.3: "playing" again, with every transport action, so the glasses keep sending the same key. */
    private fun assertPlaying(s: MediaSession) {
        val state = MediaKeys.stateAfterKey(mode) ?: return
        runCatching {
            s.setPlaybackState(PlaybackState.Builder().setActions(MediaKeys.ACTIONS)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f, SystemClock.elapsedRealtime()).build())
            if (!s.isActive) s.isActive = true
        }
    }

    /** 4.2.3: after every key or call: playing again, and in [MediaKeys.KeyMode.OWN] the loop kept (or made the latest) player. */
    private fun afterKey() {
        session?.let { assertPlaying(it) }
        if (mode == MediaKeys.KeyMode.OWN) { if (musicSinceKick) kickLoop() else startLoop() }
    }

    /** 4.2.3: the Full glasses test's media-key step: the keys made the app's again, now. */
    fun reassertNow(context: Context) {
        appContext = context.applicationContext
        main.post { if (mode == MediaKeys.KeyMode.OWN) { session?.let { assertPlaying(it) }; kickLoop() } }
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
                if (ev.repeatCount == 0) afterKey()
                return true
            }
            override fun onPlay() = onCallback(MediaKeys.CB_PLAY)
            override fun onPause() = onCallback(MediaKeys.CB_PAUSE)
            override fun onStop() = onCallback(MediaKeys.CB_STOP)
            override fun onSkipToNext() = onCallback(MediaKeys.CB_NEXT)
            override fun onSkipToPrevious() = onCallback(MediaKeys.CB_PREVIOUS)
        })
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
                    stopLoop()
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
                    val s = session
                    if (s != null) {
                        assertPlaying(s)
                        if (m == MediaKeys.KeyMode.OWN) startLoop()
                        else {
                            // 4.2.2's background hand-off: the session, and a short clip when it starts (no loop).
                            stopLoop()
                            if (created) playSilent(context)
                        }
                    }
                    // While the keys are held the state is checked again every few seconds (a feature ended, the loop died).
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
