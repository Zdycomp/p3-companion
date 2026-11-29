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
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Gesture.MEDIA_PREVIOUS
        KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> Gesture.VOICE_KEY
        else -> null
    }

    // ---------------- 4.2: taps as media keys (docs/PROTOCOL-RESEARCH.md §5) ----------------

    /** Who the taps go to (Settings › Glasses buttons). */
    @Volatile var control: () -> TapsControl = { TapsControl.APP }
    /** Whether the glasses are connected now. */
    @Volatile var glassesConnected: () -> Boolean = { false }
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
    private var silentUntil = 0L
    private var playbackWatch: AudioManager.AudioPlaybackCallback? = null
    private var lastVoiceChat = false
    private var lastAlways = false
    private val pollKeys = Runnable { mapper?.poll(SystemClock.elapsedRealtime())?.forEach { onGesture?.invoke(it) } }

    private fun mapperNow(): MediaKeyMapper {
        val w = waitForDouble
        return mapper?.takeIf { mapperWaits == w } ?: MediaKeyMapper(waitForDouble = w).also { mapper = it; mapperWaits = w }
    }

    /** Holds or hands back the media keys for the current state (connection, voice chat, music, the setting). */
    fun refresh(context: Context, voiceChat: Boolean, always: Boolean) {
        lastVoiceChat = voiceChat; lastAlways = always
        watchPlayback(context)
        setActive(context, MediaKeys.shouldHold(control(), glassesConnected(), voiceChat, otherMusicPlaying, always, pinned))
    }

    private fun watchPlayback(context: Context) {
        if (playbackWatch != null) return
        val app = context.applicationContext
        val am = app.getSystemService(AudioManager::class.java) ?: return
        val cb = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                val now = SystemClock.elapsedRealtime()
                // 4.2.1: beeps and tones (the shutter, the app's own find tone) aren't another app's music.
                val music = now > silentUntil && !FindTone.playing && configs.any {
                    val a = it.audioAttributes
                    (a.usage == AudioAttributes.USAGE_MEDIA || a.usage == AudioAttributes.USAGE_GAME) &&
                        a.contentType != AudioAttributes.CONTENT_TYPE_SPEECH && a.contentType != AudioAttributes.CONTENT_TYPE_SONIFICATION
                }
                if (music == otherMusicPlaying) return
                otherMusicPlaying = music
                log?.invoke(if (music) "Headset keys: music is playing in another app, so its play/pause keys stay with it"
                    else "Headset keys: the other app's music stopped")
                val wasHeld = session != null
                refresh(app, lastVoiceChat, lastAlways)
                // The other app played last, so Android routes the keys there until the app plays something itself.
                if (!music && wasHeld) playSilent(app)
            }
        }
        runCatching { am.registerAudioPlaybackCallback(cb, main); playbackWatch = cb }
    }

    /** A short silent clip so Android routes media buttons to this app's session (it picks the app that played last). */
    fun playSilent(context: Context) {
        val pcm = MediaKeys.silentPcm(300)
        silentUntil = SystemClock.elapsedRealtime() + 1_500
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

    /** Takes the media keys while [on] (voice chat, the glasses connected, or the "always" setting). */
    fun setActive(context: Context, on: Boolean) {
        main.post {
            if (on && session == null) {
                runCatching {
                    val s = MediaSession(context.applicationContext, "P3 Companion")
                    s.setCallback(object : MediaSession.Callback() {
                        override fun onMediaButtonEvent(intent: Intent): Boolean {
                            @Suppress("DEPRECATION")
                            val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                            val down = ev.action == KeyEvent.ACTION_DOWN
                            if (!down && ev.action != KeyEvent.ACTION_UP) return true
                            val now = SystemClock.elapsedRealtime()
                            val name = KeyEvent.keyCodeToString(ev.keyCode)
                            if (ev.repeatCount == 0) keyTap?.invoke(name, ev.keyCode, down, now)
                            val kind = MediaKeys.kindOf(ev.keyCode)
                            if (kind == null) {
                                if (down && ev.repeatCount == 0) log?.invoke("Key from the headset: $name (${ev.keyCode}), not used")
                                return true
                            }
                            val m = mapperNow()
                            val out = if (down) m.down(kind, now, ev.repeatCount, (ev.flags and KeyEvent.FLAG_LONG_PRESS) != 0) else m.up(kind, now)
                            if (ev.repeatCount == 0 || out.isNotEmpty()) log?.invoke(MediaKeys.logLine(name, ev.keyCode, down, m.lastHeldMs, m.lastGapMs, out))
                            out.forEach { onGesture?.invoke(it) }
                            if (m.waiting) { main.removeCallbacks(pollKeys); main.postDelayed(pollKeys, m.doubleMs + 30) }
                            return true
                        }
                    })
                    // Media buttons go to the session that played last; "playing" while it's active, no audio of its own.
                    s.setPlaybackState(PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                        .setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
                    s.isActive = true
                    session = s
                    log?.invoke("Headset keys: the glasses' media keys now control the app")
                    // 4.2: become the media-button session for real (Android picks the app that played audio last).
                    playSilent(context)
                }.onFailure { log?.invoke("Headset keys: couldn't take the media keys (${it.javaClass.simpleName})") }
            } else if (!on && session != null) {
                runCatching { session?.isActive = false; session?.release() }
                session = null
                log?.invoke("Headset keys: media keys handed back")
            }
        }
    }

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
