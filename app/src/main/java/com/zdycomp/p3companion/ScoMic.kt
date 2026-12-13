package com.zdycomp.p3companion

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build

/**
 * 4.5.0 (Fine-tuning › Voice & mic › Glasses' mic: "Glasses call audio (experimental)"): the glasses' mic over call
 * audio (SCO), with the recipe the research found (EXTERNAL-RESEARCH #4): 4.3.0 measured the level 400 ms after the
 * route came up, the window in which Bluetooth sends exact zeros, so the mic was judged silent too early. Here: the
 * call device is set and its callback awaited ([AudioRoute.acquire]), then [ScoPlan.SETTLE_MS] more, then
 * VOICE_COMMUNICATION on the glasses' input with a silence primer playing, and the first non-silent sound (not the
 * first byte) counts as "listening", within a longer first-sound window. Whether Android silenced the recording is
 * logged. The route is held while the stream runs (a whole voice chat). The data-link mic stays the default.
 */
object ScoPlan {
    const val SETTLE_MS = 500L
    const val FIRST_SOUND_MS = 4_000L
    /** Below this RMS a 20 ms frame is "no real audio" (4.3.0's -94 and -120 dBFS takes were zeros, not quiet rooms). */
    const val SILENT_DB = -85.0

    fun isSound(pcm: ShortArray, count: Int = pcm.size): Boolean = count > 0 && Level.of(pcm, count) > SILENT_DB

    /** The FAIL reason when no sound came in time, from what was seen. */
    fun why(frames: Int, zeroFrames: Int, silenced: Boolean?, routedTo: String?, ms: Long): String =
        "no sound from the glasses' call audio in ${ms / 1000.0} s (" + listOfNotNull(
            if (frames == 0) "no audio frames at all" else "$zeroFrames of $frames frames silent",
            when (silenced) { true -> "Android silenced this recording (another app holds the mic)"; false -> "not silenced by Android"; null -> null },
            routedTo?.let { "routed to $it" },
        ).joinToString("; ") + ")"
}

class ScoMicStream(context: Context, private val route: AudioRoute, private val glasses: XkGlasses,
                   private val firstSoundMs: Long = ScoPlan.FIRST_SOUND_MS, private val settleMs: Long = ScoPlan.SETTLE_MS) : MicStream() {
    private val app = context.applicationContext
    private val am = app.getSystemService(AudioManager::class.java)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var primer: AudioTrack? = null
    @Volatile private var running = false
    @Volatile private var silenced: Boolean? = null
    @Volatile private var routedTo: String? = null
    @Volatile private var frames = 0
    @Volatile private var zeroFrames = 0
    private var acquired = false
    private var callback: AudioManager.AudioRecordingCallback? = null

    override fun glassesLog(line: String) = glasses.addLog(line)
    override fun firstSoundLine(ms: Long): String = "Call audio mic: sound after $ms ms" + (routedTo?.let { " on $it" } ?: "") +
        (silenced?.let { if (it) "; Android silenced it" else "; not silenced" } ?: "")

    override fun isSound(pcm: ShortArray): Boolean = ScoPlan.isSound(pcm)

    override fun begin() {
        glasses.addLog("Call audio mic: asking for the glasses as the call device (experimental)")
        acquired = true
        route.acquire({ ok ->
            if (stopped) return@acquire
            if (!ok) { fail("the glasses' call audio didn't open: " + (route.lastReport ?: "no route")); return@acquire }
            // The route callback says the device switched, not that its mic sends sound yet: settle first.
            main.postDelayed({ if (!stopped) open() }, settleMs)
        })
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        val rate = MicCapture.RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5 * 2))
        }.getOrNull()
        if (r == null || r.state != AudioRecord.STATE_INITIALIZED) { r?.release(); fail("the call audio mic couldn't be opened"); return }
        route.glassesInput()?.let { r.setPreferredDevice(it) }
        recorder = r
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    val mine = configs.firstOrNull { it.clientAudioSessionId == r.audioSessionId } ?: return
                    val s = mine.isClientSilenced
                    if (s != silenced) { silenced = s; glasses.addLog("Call audio mic: " + if (s) "Android silenced it (another app holds the mic: ${configs.size} recording(s))" else "not silenced by Android") }
                }
            }
            am?.registerAudioRecordingCallback(cb, main)
            callback = cb
        }
        startPrimer()
        running = true
        runCatching { r.startRecording() }.onFailure { fail("the call audio mic didn't start: ${it.message}"); return }
        Thread({
            val buf = ShortArray(rate / 50)
            while (running) {
                val n = runCatching { r.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n < 0) break
                if (n == 0) continue
                if (routedTo == null) routedTo = r.routedDevice?.let { "${it.productName} (type ${it.type})" }
                frames++
                if (!ScoPlan.isSound(buf, n)) zeroFrames++
                pcm(buf.copyOf(n))
            }
        }, "p3-sco-mic").apply { isDaemon = true; start() }
        main.postDelayed({
            if (!reported) fail(ScoPlan.why(frames, zeroFrames, silenced, routedTo, firstSoundMs))
        }, firstSoundMs)
    }

    /** Some audio HALs send zeros from a Bluetooth mic until something plays on the call stream: 3 s of silence. */
    private fun startPrimer() {
        runCatching {
            val rate = 16_000
            val pcm = ShortArray(rate * 3)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
            t.write(pcm, 0, pcm.size)
            t.play()
            primer = t
        }
    }

    override fun report(): String = "call audio: $frames frames, $zeroFrames silent" + (routedTo?.let { ", routed to $it" } ?: "") +
        (silenced?.let { if (it) ", silenced by Android" else ", not silenced" } ?: "")

    override fun end() {
        running = false
        recorder?.let { r -> runCatching { r.stop() }; runCatching { r.release() } }
        recorder = null
        primer?.let { t -> runCatching { t.stop() }; runCatching { t.release() } }
        primer = null
        if (Build.VERSION.SDK_INT >= 29) callback?.let { runCatching { am?.unregisterAudioRecordingCallback(it) } }
        callback = null
        if (acquired) { acquired = false; route.release() }
        glasses.addLog("Call audio mic stopped (${report()})")
    }
}
