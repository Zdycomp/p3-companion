package com.zdycomp.p3companion

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Decodes the glasses' H.264 onto a Surface and, when asked, records it to an MP4 on the phone.
 * Video arrives on the Bluetooth reader thread through [offer], which never blocks: decoding and
 * writing run on their own threads, and a backlog is dropped back to the next key frame.
 *
 * 3.6 latency: every picture is decoded (later ones need it), but only the newest decoded picture is
 * shown; one that is already late when a newer one is ready is dropped instead of queued. Output is
 * collected every 4 ms while pictures are in the decoder, and the time from the last fragment of a
 * picture to its render is kept as [latencyMs].
 */
class VideoPipeline(private val ctx: Context, private val album: String) {
    private val decT = HandlerThread("p3-dec").apply { start() }
    private val dec = Handler(decT.looper)
    private val muxT = HandlerThread("p3-mux").apply { start() }
    private val mux = Handler(muxT.looper)
    private val queued = AtomicInteger()
    private val muxQueued = AtomicInteger()
    @Volatile private var needKey = true
    /** 3.5: when a broken picture was dropped (elapsedRealtime), 0 for none; the decoder waits for a key picture then. */
    @Volatile private var gapAt = 0L
    @Volatile var lastAuAt = 0L; private set
    @Volatile var received = 0L; private set
    /** 3.4: Annex-B bytes received, for the kbps on screen. */
    @Volatile var receivedBytes = 0L; private set
    /** 3.4: units dropped while waiting for the first picture the decoder can start on. */
    @Volatile var waitingForKey = 0L; private set
    @Volatile var dropped = 0L; private set
    @Volatile var shown = 0L; private set
    /** 3.6: decoded pictures not shown because a newer one was already ready. */
    @Volatile var lateDropped = 0L; private set
    /** 3.6: last fragment of a picture to its render, smoothed (ms), or -1 before the first. */
    @Volatile var latencyMs = -1.0; private set
    @Volatile var lastRenderAt = 0L; private set
    @Volatile var size: Pair<Int, Int> = 320 to 240; private set
    @Volatile var recordingSince = 0L; private set
    /** 3.6: the current recording has the phone's mic. */
    @Volatile var recordingAudio = false; private set
    var onSize: ((Pair<Int, Int>) -> Unit)? = null
    /** 4.2 "Save that": the last 30 s of access units (null = off). */
    @Volatile var clipRing: VideoClipRing<VideoAu>? = null
    @Volatile private var lastSps: ByteArray? = null
    @Volatile private var lastPps: ByteArray? = null

    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    /**
     * 4.6.0: decoded pictures as YUV for the sharpened live view ([LiveSharpener]) instead of a Surface. Decoder thread
     * only; [setCpu] and [setSurface] switch between the two (one producer at a time).
     */
    private var cpu: ((YuvFrame) -> Unit)? = null
    private var cpuMisses = 0
    private var fullRange = false
    /** 4.6.0: the decoder gave no YUV picture several times running (main thread): the screen goes back to the Surface. */
    var onCpuFailed: ((String) -> Unit)? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private val info = MediaCodec.BufferInfo()
    private var inDecoder = 0 // pictures queued and not yet out (decoder thread only)
    private var recorder: PreviewRecorder? = null // mux thread only
    private var mic: MicAac? = null
    @Volatile private var closed = false
    /**
     * 4.4.1: the units since the last key picture (from the reader thread, numbered by [received]): a rebuilt screen's
     * new Surface starts from them (4.4.0 dropped the replayed key picture before the Surface existed: black until the
     * next IDR) and a recording starts from them (4.4.0 waited for the next key picture, which may never come).
     */
    private val sinceEntry = SinceEntry<VideoAu>(SinceEntry.MAX_UNITS)
    /** The newest unit numbered [received] that went to the decoder (decoder thread) and to the recorder (mux thread). */
    private var fedSeq = 0L
    private var muxSeq = 0L

    init { mux.post { PreviewRecorder.cleanStale(ctx, album) } }

    /** Called on the reader thread for every access unit. */
    fun offer(au: VideoAu) {
        if (closed) return
        received++
        receivedBytes += au.annexB.size
        lastAuAt = SystemClock.elapsedRealtime()
        au.sps?.let { lastSps = it }
        au.pps?.let { lastPps = it }
        clipRing?.add(au)
        val seq = received
        sinceEntry.add(seq, au, au.entry)
        // About 0.3 s behind: skip to the next key frame (4.4.1: at most 2 s, like a dropped picture).
        if (queued.get() >= MAX_QUEUE) { dropped++; resync() }
        else {
            queued.incrementAndGet()
            dec.post { queued.decrementAndGet(); decode(au, seq) }
        }
        if (recordingSince != 0L) {
            if (muxQueued.get() > 300) {
                mux.post { finishRecording("The phone couldn't keep up; the video so far was saved.") }
            } else {
                muxQueued.incrementAndGet()
                mux.post { muxQueued.decrementAndGet(); record(seq, au) }
            }
        }
    }

    /**
     * 3.5: a picture was dropped before it was whole. No command is known that asks the glasses for a
     * key picture, so the decoder waits for the next one, at most [LiveResync.MAX_WAIT_MS].
     */
    fun resync() {
        // 4.4.1: the 2 s count from the first drop (4.4.0 restarted it on every drop, so drops under 2 s apart froze it).
        gapAt = LiveResync.gapStart(gapAt, SystemClock.elapsedRealtime())
        needKey = true
    }

    /**
     * One producer per Surface: the old decoder is released first. 4.4.1: a new Surface starts from the units since the
     * last key picture; with none kept while video flows, the 2 s wait for a key picture starts.
     */
    fun setSurface(s: Surface?) = dec.post {
        releaseCodec(); surface = s; if (s != null) cpu = null; needKey = true
        if (s != null) {
            // A new decoder needs the key picture again, even when the old Surface already showed these units.
            val held = sinceEntry.snapshot()
            if (held.isNotEmpty() && held.size <= SinceEntry.MAX_REPLAY) { fedSeq = held.first().first - 1; held.forEach { (seq, au) -> decode(au, seq) } }
            else if (received > 0) resync()
        }
    }

    /** 4.6.0: pictures go to [sink] as YUV (null: back to no output). Starts from the units since the last key picture. */
    fun setCpu(sink: ((YuvFrame) -> Unit)?) = dec.post {
        releaseCodec(); cpu = sink; if (sink != null) surface = null; needKey = true; cpuMisses = 0
        if (sink != null) {
            val held = sinceEntry.snapshot()
            if (held.isNotEmpty() && held.size <= SinceEntry.MAX_REPLAY) { fedSeq = held.first().first - 1; held.forEach { (seq, au) -> decode(au, seq) } }
            else if (received > 0) resync()
        }
    }

    /** The mux thread: writes each unit once (a recording's start replays the units since the last key picture). */
    private fun record(seq: Long, au: VideoAu) {
        if (seq <= muxSeq) return
        muxSeq = seq
        recorder?.write(au)
    }

    private fun decode(au: VideoAu, seq: Long) {
        if (seq <= fedSeq) return // already decoded from a new Surface's replay
        au.sps?.let { s ->
            if (!s.contentEquals(sps)) {
                sps = s
                H264.spsSize(s)?.let { if (it != size) { size = it; Handler(Looper.getMainLooper()).post { onSize?.invoke(it) } } }
                releaseCodec()
            }
        }
        au.pps?.let { pps = it }
        // 4.4.1: no Surface yet: the unit stays in [sinceEntry] for the Surface to start from.
        val s = surface
        val sink = cpu
        if (s == null && sink == null) return
        fedSeq = seq
        val sp = sps ?: return
        val pp = pps ?: return
        // The decoder starts on an IDR, or on an intra picture carrying its own SPS and PPS (3.4).
        // Only a key picture starts the decoder; after a dropped picture (3.5) the running decoder waits for one, at most 2 s.
        val gap = gapAt.takeIf { it != 0L }?.let { SystemClock.elapsedRealtime() - it }
        // 4.4.1: the 2 s escape holds whether or not a decoder is running (after a Surface change or an error too).
        val mayGo = LiveResync.mayDecode(needKey, au.entry, gap)
        if (!mayGo) { waitingForKey++; return }
        try {
            val c = codec ?: MediaCodec.createDecoderByType("video/avc").also { c ->
                val f = MediaFormat.createVideoFormat("video/avc", size.first, size.second).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(VideoAu.START + sp))
                    setByteBuffer("csd-1", ByteBuffer.wrap(VideoAu.START + pp))
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 512 * 1024)
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, 60)
                }
                // 4.6.0: for the sharpened live view, YUV pictures in memory (any decoder must offer this flexible format).
                if (s == null) f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                try {
                    c.configure(f, s, null, 0)
                } catch (e: Exception) {
                    f.removeKey(MediaFormat.KEY_LOW_LATENCY)
                    f.removeKey(MediaFormat.KEY_OPERATING_RATE)
                    c.configure(f, s, null, 0)
                }
                c.start()
                codec = c
                inDecoder = 0
            }
            needKey = false
            gapAt = 0L
            drain(c)
            val i = c.dequeueInputBuffer(5_000)
            if (i < 0) { dropped++; resync(); return }
            val b = c.getInputBuffer(i) ?: return
            if (b.capacity() < au.annexB.size) { dropped++; c.queueInputBuffer(i, 0, 0, 0, 0); return }
            b.clear()
            b.put(au.annexB)
            // The presentation time is the picture's arrival (elapsedRealtimeNanos / 1000), so the latency is known on render.
            c.queueInputBuffer(i, 0, au.annexB.size, au.arrivalNs / 1000, 0)
            inDecoder++
            drain(c)
            scheduleDrain(DRAIN_TRIES)
        } catch (e: Exception) {
            releaseCodec()
            resync()
        }
    }

    /** 3.6: looks for decoded pictures every 4 ms while some are still inside the decoder. */
    private fun scheduleDrain(tries: Int) {
        dec.removeCallbacksAndMessages(DRAIN)
        if (tries <= 0) return
        dec.postAtTime({
            val c = codec ?: return@postAtTime
            runCatching { drain(c) }
            if (inDecoder > 0) scheduleDrain(tries - 1)
        }, DRAIN, SystemClock.uptimeMillis() + DRAIN_EVERY_MS)
    }

    /** Shows only the newest decoded picture; older ones that are ready at the same time are late and dropped. */
    private fun drain(c: MediaCodec) {
        var pending = -1
        var pendingPts = 0L
        while (true) {
            val o = c.dequeueOutputBuffer(info, 0)
            if (o >= 0) {
                if (inDecoder > 0) inDecoder--
                if (pending >= 0) { c.releaseOutputBuffer(pending, false); lateDropped++ }
                pending = o
                pendingPts = info.presentationTimeUs
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                fullRange = runCatching { c.outputFormat.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL }.getOrDefault(false)
            } else if (o != MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) break
        }
        if (pending >= 0) {
            val sink = cpu
            if (sink != null) {
                // 4.6.0: copy the picture out (honouring strides and the crop) and give the buffer straight back.
                val frame = runCatching { c.getOutputImage(pending)?.let { YuvFrame.of(it, fullRange) } }.getOrNull()
                c.releaseOutputBuffer(pending, false)
                if (frame == null) {
                    if (++cpuMisses == 5) Handler(Looper.getMainLooper()).post { onCpuFailed?.invoke("the phone's decoder gave no picture in memory") }
                    return
                }
                cpuMisses = 0
                sink(frame)
            } else c.releaseOutputBuffer(pending, true)
            shown++
            val now = SystemClock.elapsedRealtimeNanos()
            lastRenderAt = SystemClock.elapsedRealtime()
            val ms = (now - pendingPts * 1000) / 1e6
            if (ms in 0.0..10_000.0) latencyMs = if (latencyMs < 0) ms else latencyMs * 0.85 + ms * 0.15
        }
    }

    private fun releaseCodec() {
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        codec = null
        inDecoder = 0
    }

    /**
     * [onDone] runs on the main thread with the saved video, or null and a reason. 3.6: [withMic] adds the
     * phone's mic as an AAC track (asked for RECORD_AUDIO first); if it can't start, the video is recorded alone.
     */
    fun startRecording(withMic: Boolean = false, onDone: (Uri?, String?) -> Unit) {
        if (recordingSince != 0L) return
        recordingSince = SystemClock.elapsedRealtime()
        var m: MicAac? = null
        if (withMic) {
            m = MicAac { data, ptsNs -> if (recordingSince != 0L) mux.post { recorder?.writeAudio(data, ptsNs) } }
            if (!m.start()) m = null
        }
        mic = m
        recordingAudio = m != null
        val rate = m?.let { MicAac.RATE }
        val noMic = withMic && m == null
        mux.post {
            // 4.4.1: the recording starts from the last key picture already received, not the next one.
            val held = sinceEntry.snapshot()
            recorder = PreviewRecorder(ctx, album, rate) { uri, why ->
                recordingSince = 0L
                recordingAudio = false
                val reason = if (noMic && uri != null) listOfNotNull(why, "The phone's mic couldn't start, so it has no sound.").joinToString(" ") else why
                Handler(Looper.getMainLooper()).post { onDone(uri, reason) }
            }
            muxSeq = 0L
            held.forEach { (seq, au) -> record(seq, au) }
        }
    }

    fun stopRecording(reason: String? = null) = mux.post { finishRecording(reason) }

    /**
     * 4.2 "Save that": writes the ring (the last 30 s) to an MP4 in Movies › album. The first unit gets the
     * stream's SPS and PPS when it doesn't carry them. [onDone] on the main thread with the video and its seconds.
     */
    fun saveClip(onDone: (Uri?, Int) -> Unit) {
        val ring = clipRing ?: run { Handler(Looper.getMainLooper()).post { onDone(null, 0) }; return }
        val units = ring.snapshot()
        val secs = ring.seconds()
        val sps = lastSps; val pps = lastPps
        if (units.isEmpty() || sps == null || pps == null) { Handler(Looper.getMainLooper()).post { onDone(null, 0) }; return }
        mux.post {
            var done = false
            val rec = PreviewRecorder(ctx, album, null) { uri, _ -> if (!done) { done = true; Handler(Looper.getMainLooper()).post { onDone(uri, secs) } } }
            val first = units.first()
            val head = if (first.sps == null || first.pps == null) VideoAu(VideoAu.START + sps + VideoAu.START + pps + first.annexB, first.arrivalNs) else first
            rec.write(head)
            units.drop(1).forEach { rec.write(it) }
            rec.finish(null)
        }
    }

    private fun finishRecording(reason: String?) {
        mic?.stop()
        mic = null
        recorder?.finish(reason)
        recorder = null
        recordingSince = 0L
        recordingAudio = false
    }

    fun close() {
        closed = true
        stopRecording("Live view closed; the video was saved.")
        dec.post { releaseCodec(); surface = null }
        decT.quitSafely()
        muxT.quitSafely()
    }

    private companion object {
        val DRAIN = Any()
        /** Pictures waiting for the decoder before the backlog is dropped back to the next key frame. */
        const val MAX_QUEUE = 10
        const val DRAIN_EVERY_MS = 4L
        const val DRAIN_TRIES = 40
    }
}

/**
 * 3.6: the phone's mic as AAC-LC (44.1 kHz mono) for a live view recording. Its own thread reads the
 * mic, feeds the encoder and hands each AAC frame with its time (elapsedRealtimeNanos) to [onFrame].
 */
class MicAac(private val onFrame: (ByteArray, Long) -> Unit) {
    private var record: AudioRecord? = null
    private var enc: MediaCodec? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean = try {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192) * 2)
        record = r
        require(r.state == AudioRecord.STATE_INITIALIZED) { "mic not ready" }
        val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc = e
        e.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        e.start()
        r.startRecording()
        running = true
        thread = Thread({ loop() }, "p3-mic-aac").apply { start() }
        true
    } catch (e: Exception) {
        release()
        false
    }

    private fun loop() {
        val r = record ?: return
        val e = enc ?: return
        val info = MediaCodec.BufferInfo()
        try {
            while (running) {
                val i = e.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = e.getInputBuffer(i)
                    if (buf != null) {
                        buf.clear()
                        val n = r.read(buf, minOf(buf.capacity(), 4096))
                        val end = SystemClock.elapsedRealtimeNanos()
                        val ns = end - (maxOf(n, 0) / 2) * 1_000_000_000L / RATE
                        e.queueInputBuffer(i, 0, maxOf(n, 0), ns / 1000, 0)
                    }
                }
                while (true) {
                    val o = e.dequeueOutputBuffer(info, 0)
                    if (o < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val out = e.getOutputBuffer(o)
                        if (out != null) {
                            val bytes = ByteArray(info.size)
                            out.position(info.offset)
                            out.get(bytes)
                            onFrame(bytes, info.presentationTimeUs * 1000)
                        }
                    }
                    e.releaseOutputBuffer(o, false)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun stop() {
        running = false
        runCatching { thread?.join(500) }
        thread = null
        release()
    }

    private fun release() {
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        runCatching { enc?.stop() }
        runCatching { enc?.release() }
        enc = null
    }

    companion object { const val RATE = 44_100 }
}

/**
 * Owns one MP4 in Movies/<album>, at the glasses' native size. It starts at the first key frame; every
 * call on the mux thread. 3.6: [audioRate] adds an AAC track for the phone's mic (null: video only).
 */
class PreviewRecorder(
    private val ctx: Context,
    private val album: String,
    private val audioRate: Int? = null,
    private val onDone: (Uri?, String?) -> Unit,
) {
    private val cr = ctx.contentResolver
    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var audioTrack = -1
    private var t0 = -1L
    private var lastPts = -1L
    private var lastAudioPts = -1L
    private var samples = 0
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var size = 320 to 240
    var ended = false
        private set

    fun write(au: VideoAu) {
        if (ended) return
        au.sps?.let {
            if (muxer != null && !it.contentEquals(sps)) { finish("The video size changed, so the recording was saved."); return }
            sps = it
            H264.spsSize(it)?.let { s -> size = s }
        }
        au.pps?.let { if (muxer == null) pps = it }
        if (muxer == null) {
            if (!au.entry || sps == null || pps == null) return
            if (!open()) return
            t0 = au.arrivalNs
        }
        if (!au.picture) return
        val pts = maxOf(lastPts + 1_000, (au.arrivalNs - t0) / 1000) // monotonic, at least 1 ms apart
        val data = au.sample()
        val bi = MediaCodec.BufferInfo().apply { set(0, data.size, pts, if (au.entry) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) }
        try {
            muxer!!.writeSampleData(track, ByteBuffer.wrap(data), bi)
            lastPts = pts
            samples++
        } catch (e: Exception) {
            finish("Recording stopped: ${e.javaClass.simpleName}")
        }
    }

    /** 3.6: one AAC frame from the phone's mic; dropped until the video has started. */
    fun writeAudio(data: ByteArray, ptsNs: Long) {
        val m = muxer ?: return
        if (ended || audioTrack < 0 || t0 < 0) return
        val pts = (ptsNs - t0) / 1000
        if (pts < 0 || pts <= lastAudioPts) return
        val bi = MediaCodec.BufferInfo().apply { set(0, data.size, pts, 0) }
        runCatching { m.writeSampleData(audioTrack, ByteBuffer.wrap(data), bi); lastAudioPts = pts }
    }

    private fun open(): Boolean = try {
        val name = "P3_VID_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + album)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
        }
        val u = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
            ?: throw IllegalStateException("couldn't create the file")
        uri = u
        val fd = cr.openFileDescriptor(u, "rw") ?: throw IllegalStateException("couldn't open the file")
        pfd = fd
        muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { m ->
            track = m.addTrack(MediaFormat.createVideoFormat("video/avc", size.first, size.second).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(VideoAu.START + sps!!))
                setByteBuffer("csd-1", ByteBuffer.wrap(VideoAu.START + pps!!))
            })
            audioRate?.let { rate ->
                audioTrack = runCatching {
                    m.addTrack(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setByteBuffer("csd-0", ByteBuffer.wrap(AacCsd.of(rate, 1)))
                    })
                }.getOrDefault(-1)
            }
            m.start()
        }
        true
    } catch (e: Exception) {
        finish("Couldn't start recording: ${e.message}")
        false
    }

    fun finish(reason: String?) {
        if (ended) return
        ended = true
        val m = muxer
        muxer = null
        var ok = false
        if (m != null) {
            ok = samples >= 2 && runCatching { m.stop() }.isSuccess
            runCatching { m.release() }
        }
        runCatching { pfd?.close() }
        pfd = null
        val u = uri
        uri = null
        if (u != null) {
            if (ok) {
                runCatching {
                    cr.update(u, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                        put(MediaStore.MediaColumns.WIDTH, size.first)
                        put(MediaStore.MediaColumns.HEIGHT, size.second)
                    }, null, null)
                }
            } else runCatching { cr.delete(u, null, null) }
        }
        onDone(if (ok) u else null, if (ok) reason else (reason ?: "No video arrived, so nothing was saved."))
    }

    companion object {
        /** Removes half-written videos left by a crash. */
        fun cleanStale(ctx: Context, album: String) = runCatching {
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val args = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 1")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("${Environment.DIRECTORY_MOVIES}/$album/"))
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            ctx.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), args, null)?.use { c ->
                while (c.moveToNext()) {
                    runCatching { ctx.contentResolver.delete(android.content.ContentUris.withAppendedId(collection, c.getLong(0)), null, null) }
                }
            }
        }
    }
}

/**
 * Live view from the glasses, with recording to the phone. Built once when shown and then updated
 * in place, so the video surface is never torn down by a screen refresh. Leaving it always closes
 * the live view on the glasses.
 *
 * 3.1: when no video arrives within 6 seconds, the live view test ([XkGlasses.runLiveProbe]) tries
 * every open command the glasses might use. When none sends video, the screen switches to Snapshot
 * view: it takes a photo with the glasses, shows it, and takes the next one.
 *
 * 3.6: the frame has the video's exact shape; fit or fill, rotation, pinch zoom and pan; full screen
 * in landscape with the controls hidden after 3 s; "Live" with the latency in the stats; snapshots
 * from the decoded picture at native size (optionally sharpened or 2× upscaled); recording with the
 * phone's mic; "Try higher quality"; and live view opens again by itself after Bluetooth drops.
 */
class LiveViewScreen(private val a: MainActivity) : Screen {
    override val label = "Live view"

    private val main = Handler(Looper.getMainLooper())
    private var pipeline: VideoPipeline? = null
    private var texture: TextureView? = null
    private var status: TextView? = null
    private var stats: TextView? = null
    private var recordButton: RecordButton? = null
    private var recordLabel: TextView? = null
    private var recPill: TextView? = null
    private var statusBox: LinearLayout? = null
    private var gridView: View? = null
    private var flashView: View? = null
    private var modeBox: LinearLayout? = null
    /** 3.4: rate, size and ack line under the mode chip while video plays. */
    private var rateLine: TextView? = null
    /** 3.4: (time, pictures shown, bytes received) once a second, for 5-second averages. */
    private val rateSamples = ArrayDeque<LongArray>()
    private var snapImage: ImageView? = null
    private var showGrid = false
    private var openedAt = 0L
    private var lastShown = 0L
    private var active = false

    // 3.6: layout, picture and full screen
    private var frame: FrameLayout? = null
    private var col: LinearLayout? = null
    private var root: LinearLayout? = null
    private var scroller: View? = null
    private var fsControls: LinearLayout? = null
    private var pictureBox: LinearLayout? = null
    private var fullscreen = false
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var colPadding = IntArray(4)
    private val hideControls = Runnable { fsControls?.animate()?.alpha(0f)?.setDuration(200)?.withEndAction { fsControls?.visibility = View.GONE }?.start() }
    /** 3.6: true while the Bluetooth link is down and the screen waits to open live view again. */
    private var linkDown = false
    private val glassesListener = XkGlasses.Listener { onGlassesChanged() }

    /** 4.3.0: "no picture yet" was said for this opening. */
    private var noPictureSaid = false
    private var videoSeen = false
    /** 3.3: small JPEG live pictures shown (some firmware sends the preview as pictures). */
    @Volatile private var jpegShown = 0L
    @Volatile private var jpegDecoding = false
    private var lastJpegShown = 0L

    /** The last JPEG live picture (some firmware sends the preview as pictures). */
    private var snapBitmap: Bitmap? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (!active) return
            update()
            main.postDelayed(this, 1_000)
        }
    }

    @Volatile private var texFrames = 0L

    // 4.6.0: the sharpened live view: the decoder hands YUV pictures to [LiveSharpener], which sharpens each on its own
    // thread, and [ClearLiveView] draws it with the bicubic shader. Off (Fine-tuning) or when it can't keep up: the plain
    // TextureView picture of 4.5.0.
    private var clearView: ClearLiveView? = null
    private var sharpener: LiveSharpener? = null
    private var clearOn = false
    private var surfaceTex: SurfaceTexture? = null
    private var clearSize: Pair<Int, Int>? = null
    /** Why the sharpened picture went back to the plain one this opening, or null. */
    private var fellBack: String? = null

    /** 4.4.1 (Device check P10): pictures the screen showed, and whether the sharpened picture is on now. */
    val shownPictures: Long get() = if (clearOn) clearView?.drawn ?: 0L else texFrames
    val sharpening: Boolean get() = clearOn

    /** Starts the sharpened picture on [p]. */
    private fun startClear(p: VideoPipeline) {
        val cv = clearView ?: return
        val sh = LiveSharpener({ px, w, h ->
            if (!clearOn) return@LiveSharpener
            cv.setFrame(px, w, h)
            if (clearSize != (w to h)) { clearSize = w to h; applyTransform() }
        }, { why -> fallBack(why) })
        sharpener = sh
        cv.onShaderFailed = { why -> a.glasses.addLog("Live view: the bicubic shader isn't available ($why); the sharpened picture is stretched plainly") }
        p.onCpuFailed = { why -> fallBack(why) }
        cv.visibility = View.VISIBLE
        clearOn = true
        p.setCpu { sh.offer(it) }
        a.glasses.addLog("Live view: sharpened picture on (edges sharpened at 320×240, bicubic to the screen)")
    }

    /** The sharpened picture can't run here: back to the plain one for this opening, said once. */
    private fun fallBack(why: String) {
        if (!clearOn) return
        clearOn = false
        fellBack = why
        sharpener?.stop(); sharpener = null
        clearView?.visibility = View.GONE
        val p = pipeline
        if (p != null) { val st = surfaceTex; if (st != null) p.setSurface(Surface(st)) else p.setCpu(null) }
        a.glasses.addLog("Live view: sharpening turned off for now: $why; showing the plain picture")
        a.toast("Live view sharpening is off for now: $why.")
    }

    override fun build(): View {
        val ui = a.ui
        val s = ui.s
        val g = a.glasses
        active = true
        if (fullscreen && !a.liveFullscreen) fullscreen = false
        val col = ui.page()
        this.col = col
        colPadding = intArrayOf(col.paddingLeft, col.paddingTop, col.paddingRight, col.paddingBottom)

        if (g.state != XkGlasses.State.READY && g.state != XkGlasses.State.BUSY) {
            col.addView(ui.emptyState(R.drawable.ic_videocam, "Glasses not connected",
                "Connect your glasses first, then open Live view again.", "Go to the Glasses tab") { a.show(MainActivity.TAB_GLASSES) })
            return ui.screen("Live view", col, back = { a.goBack() })
        }
        noPictureSaid = false
        videoSeen = false
        linkDown = false
        zoom = 1f; panX = 0f; panY = 0f

        val frame = FrameLayout(a).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, if (fullscreen) 0f else ui.dpf(24f))
                }
            }
            clipToOutline = true
        }
        this.frame = frame
        val tv = TextureView(a)
        texture = tv
        frame.addView(tv, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        val cv = ClearLiveView(a).apply { visibility = View.GONE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        clearView = cv
        frame.addView(cv, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        cv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyTransform() }
        val img = ImageView(a).apply {
            scaleType = ImageView.ScaleType.MATRIX
            visibility = View.GONE
            contentDescription = "Latest picture from the glasses"
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyTransform() }
        }
        snapImage = img
        frame.addView(img, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        val thirds = object : View(a) {
            private val paint = android.graphics.Paint().apply { color = 0x59FFFFFF; strokeWidth = ui.dpf(1f) }
            override fun onDraw(c: android.graphics.Canvas) {
                for (i in 1..2) {
                    c.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), paint)
                    c.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, paint)
                }
            }
        }.apply { visibility = if (showGrid) View.VISIBLE else View.GONE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        gridView = thirds
        frame.addView(thirds, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        frame.addView(touchLayer(), FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        val top = FrameLayout(a).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0x00000000)
            )
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
        }
        val rec = ui.text("", Type.LABEL_SMALL, android.graphics.Color.WHITE).apply {
            background = ui.rounded(s.error, 100)
            setTextColor(s.onError)
            fontFeatureSettings = "tnum"
            setPadding(ui.dp(8), ui.dp(3), ui.dp(10), ui.dp(3))
            visibility = View.GONE
        }
        recPill = rec
        top.addView(rec, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.START))
        val chip = ui.text("", Type.LABEL_SMALL, android.graphics.Color.WHITE).apply {
            background = ui.rounded(0x66000000, 100)
            fontFeatureSettings = "tnum"
            setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        stats = chip
        top.addView(chip, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.END))
        top.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        frame.addView(top, FrameLayout.LayoutParams(Ui.MATCH, ui.dp(72), Gravity.TOP))
        val overlay = ui.column().apply {
            gravity = Gravity.CENTER
            addView(ui.spinner(32, android.graphics.Color.WHITE))
            addView(ui.text("Opening live view…", Type.BODY_MEDIUM, android.graphics.Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(ui.dp(24), ui.dp(12), ui.dp(24), 0)
            })
        }
        status = overlay.getChildAt(1) as TextView
        statusBox = overlay
        frame.addView(overlay, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        val flash = View(a).apply { setBackgroundColor(android.graphics.Color.WHITE); alpha = 0f }
        flashView = flash
        frame.addView(flash, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        frame.addView(fullscreenControls(), FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM))
        col.addView(frame, LinearLayout.LayoutParams(Ui.MATCH, normalFrameHeight(320 to 240)))

        // What the screen is doing right now, and which mode is active.
        val mb = ui.column().apply { setPadding(0, ui.dp(12), 0, 0) }
        modeBox = mb
        col.addView(mb)

        // Controls under the frame: snapshot, record to phone, grid, full screen.
        val controls = ui.row().apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(16), 0, ui.dp(8)) }
        controls.addView(ui.iconButton(R.drawable.ic_photo_camera, "Save a snapshot", IconBtn.TONAL) { snapshot() }.apply {
            layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)); setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
        })
        // 4.3.0: recording and the sharp snapshot are experiments (Settings › Advanced › Experiments).
        val canRecord = a.prefs.experiment(Experiment.RECORD_LIVE)
        if (canRecord) {
            val recBtn = RecordButton(a, ui, s.outline).apply {
                contentDescription = "Record to phone"
                setOnClickListener { toggleRecording() }
            }
            recordButton = recBtn
            controls.addView(recBtn, LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)).apply { marginStart = ui.dp(24); marginEnd = ui.dp(24) })
        } else controls.addView(View(a), LinearLayout.LayoutParams(ui.dp(16), 1))
        // 4.6.0: the Sharp shot, always there: the last pictures (12 by default) aligned and combined into one 640×480 picture.
        controls.addView(ui.iconButton(R.drawable.ic_auto_awesome, "Sharp shot (the last live pictures combined)", IconBtn.TONAL) { sharpSnapshot() }.apply {
            layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)).apply { marginEnd = ui.dp(8) }
            setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
        })
        controls.addView(ui.iconButton(R.drawable.ic_grid, "Rule-of-thirds grid", if (showGrid) IconBtn.TONAL else IconBtn.OUTLINED) {
            showGrid = !showGrid
            gridView?.visibility = if (showGrid) View.VISIBLE else View.GONE
        }.apply { layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)); setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14)) })
        controls.addView(ui.iconButton(R.drawable.ic_open_in_new, "Full screen", IconBtn.OUTLINED) { setFullscreen(true) }.apply {
            layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)).apply { marginStart = ui.dp(8) }
            setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
        })
        col.addView(controls)
        recordLabel = ui.text("Record to phone", Type.LABEL_LARGE, s.onSurfaceVariant).apply {
            gravity = Gravity.CENTER
            fontFeatureSettings = "tnum"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (canRecord) col.addView(recordLabel)

        val pb = ui.column().apply { setPadding(0, ui.dp(12), 0, 0) }
        pictureBox = pb
        col.addView(pb)
        renderPicture()


        val p = VideoPipeline(a.applicationContext, a.prefs.albumName)
        // 4.2 "Save that": keep the last 30 s while live view runs (Settings › Capture).
        if (a.prefs.clipRing) p.clipRing = VideoClipRing(Tuning.now[Knob.L10] * 1000L, { it.arrivalNs }, { it.entry })
        pipeline = p
        p.onSize = { size -> layoutFrame(size); applyTransform() }
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surfaceTex = st; if (!clearOn) p.setSurface(Surface(st)); applyTransform() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { applyTransform() }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { surfaceTex = null; if (!clearOn) p.setSurface(null); return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                texFrames++
                // The plain picture: the last 16 pictures for the Sharp shot (a GPU copy of 320×240, about 1 ms).
                if (!clearOn) { val (vw, vh) = p.size; liveRing.add(tv, vw, vh) }
            }
        }
        // 4.6.0: the sharpened picture (Fine-tuning "Sharpen live view", on by default).
        fellBack = null
        clearSize = null
        if (Tuning.on(Knob.L13)) startClear(p)
        g.videoSink = { p.offer(it) }
        g.liveGapSink = { p.resync() }
        jpegShown = 0
        g.jpegSink = { bytes -> showJpegFrame(bytes) }
        g.previewStateSink = { open ->
            if (!open && active) {
                val down = g.state == XkGlasses.State.IDLE || g.state == XkGlasses.State.CONNECTING
                p.stopRecording(if (down) "Bluetooth dropped; the recording so far was saved." else "The glasses stopped the video; the recording was saved.")
                showStatus(if (down) "Bluetooth dropped. Reconnecting…" else "The glasses closed the live view.", spinning = down)
            }
        }
        g.removeListener(glassesListener)
        g.addListener(glassesListener)
        if (a.prefs.liveKeepScreenOn) a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // The glasses can't stream video while their mic link is in use (an idle voice session lets go of it).
        a.assistant.releaseAudio()
        val route = a.assistant.route
        if (route.active) {
            showStatus("The glasses' mic is in use (voice chat or recording).", spinning = false)
            col.addView(ui.banner("The mic is in use, so the glasses can't stream.", Tone.WARN), 1)
            col.addView(ui.button("Stop the mic and open live view", Btn.FILLED, R.drawable.ic_stop) {
                a.assistant.stop()
                a.recorder.stop()
                showStatus("Opening live view…", spinning = true)
                main.postDelayed({ if (active) start() }, 1_000)
            }, 2)
        } else {
            start()
        }
        renderMode()
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 1_000)
        val screen = ui.screen("Live view", col, back = { a.goBack() })
        root = screen
        scroller = screen.getChildAt(1)
        scroller?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (fullscreen) main.post { layoutFrame() } }
        if (fullscreen) main.post { if (active) setFullscreen(true) }
        return screen
    }

    private fun start() = open()

    /** A whole JPEG live picture from the glasses (reader thread): decoded off the main thread, extra ones dropped. */
    private fun showJpegFrame(bytes: ByteArray) {
        if (jpegDecoding || !active) return
        jpegDecoding = true
        Thread {
            val bmp = runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            a.runOnUiThread {
                jpegDecoding = false
                if (bmp == null) return@runOnUiThread
                if (!active) { bmp.recycle(); return@runOnUiThread }
                val old = snapBitmap
                snapImage?.setImageBitmap(bmp); (snapImage?.drawable as? android.graphics.drawable.BitmapDrawable)?.isFilterBitmap = true
                snapImage?.visibility = View.VISIBLE
                snapBitmap = bmp
                old?.recycle()
                jpegShown++
                statusBox?.visibility = View.GONE
                applyTransform()
            }
        }.start()
    }

    private fun showStatus(text: String, spinning: Boolean) {
        status?.text = text
        statusBox?.getChildAt(0)?.visibility = if (spinning) View.VISIBLE else View.GONE
        statusBox?.visibility = View.VISIBLE
    }

    private fun open() {
        snapImage?.visibility = View.GONE
        noPictureSaid = false
        openedAt = SystemClock.elapsedRealtime()
        showStatus("Opening live view…", spinning = true)
        renderMode()
        a.glasses.openPreview { msg ->
            if (!active) return@openPreview
            // 4.1.1: the open may have stepped down the detail settings; the 6 s wait starts now.
            openedAt = SystemClock.elapsedRealtime()
            if (msg != null) showStatus(msg, spinning = false)
            else renderPicture()
        }
    }

    // ---------------- 3.6: Bluetooth drops ----------------

    /** The link dropped while this screen is on: say so, and open live view again once the glasses are back. */
    private fun onGlassesChanged() {
        if (!active) return
        val g = a.glasses
        when (g.state) {
            XkGlasses.State.IDLE, XkGlasses.State.CONNECTING -> if (!linkDown) {
                linkDown = true
                pipeline?.stopRecording("Bluetooth dropped; the recording so far was saved.")
                showStatus("Bluetooth dropped. Reconnecting…", spinning = true)
                // With auto-reconnect off in Settings, this screen still asks once.
                if (!a.prefs.autoReconnect) main.postDelayed({ if (active && linkDown && g.state == XkGlasses.State.IDLE) g.reconnectSaved() }, 3_000)
            }
            XkGlasses.State.READY -> if (linkDown) {
                linkDown = false
                g.addLog("Live view: the glasses are back; opening live view again")
                showStatus("Reconnected. Opening live view…", spinning = true)
                main.postDelayed({ if (active && !linkDown && a.glasses.state == XkGlasses.State.READY) open() }, 1_000)
            }
            XkGlasses.State.BUSY -> {}
        }
    }

    // ---------------- what the screen says it's doing ----------------

    private fun renderMode() {
        val box = modeBox ?: return
        val ui = a.ui
        box.removeAllViews()
        rateLine = null
        val card = ui.tonalCard()
        card.addView(ui.statusChip(if (videoSeen) "Live video" else "Live video, waiting for the first picture",
            if (videoSeen) Tone.GOOD else Tone.BUSY, pulse = !videoSeen))
        card.addView(ui.body(
            "Straight from the glasses' camera over Bluetooth. " +
                if (videoSeen) "Pinch to zoom, drag to look around, double-tap to reset."
                else "If no picture comes, the app opens it once more by itself.",
            muted = true, sizeSp = 13f,
        ).apply { setPadding(0, ui.dp(8), 0, 0) })
        val rl = ui.mono("").apply { setPadding(0, ui.dp(8), 0, 0); maxLines = 4; visibility = View.GONE }
        rateLine = rl
        card.addView(rl)
        box.addView(card)
    }

    /** 3.6: the Picture card: quality, fit or fill, rotation and what snapshots and recordings get. */
    private fun renderPicture() {
        val box = pictureBox ?: return
        val ui = a.ui
        val s = ui.s
        val p = a.prefs
        box.removeAllViews()
        val card = ui.card()
        card.addView(ui.heading("Picture", R.drawable.ic_videocam))
        card.addView(ui.text("Quality: " + a.glasses.qualityLabel, Type.BODY_MEDIUM, s.onSurface).apply { setPadding(0, ui.dp(8), 0, 0) })
        card.addView(ui.choiceRow("Shape", listOf("Fit", "Fill"), if (p.liveFill) 1 else 0) { i ->
            p.liveFill = i == 1
            zoom = 1f; panX = 0f; panY = 0f
            applyTransform()
        })
        card.addView(ui.buttonRow(
            ui.button("Rotate ${ViewMath.nextRotation(p.liveRotation)}°", Btn.TONAL, R.drawable.ic_refresh, full = false) {
                p.liveRotation = ViewMath.nextRotation(p.liveRotation)
                zoom = 1f; panX = 0f; panY = 0f
                layoutFrame()
                applyTransform()
                renderPicture()
            },
            ui.button("Reset zoom", Btn.TEXT, R.drawable.ic_restart, full = false) { zoom = 1f; panX = 0f; panY = 0f; applyTransform() },
        ).apply { setPadding(0, ui.dp(8), 0, 0) })
        if (p.liveRotation != 0) card.addView(ui.text("Turned ${p.liveRotation}°; snapshots are saved the same way.", Type.BODY_SMALL, s.onSurfaceVariant))
        if (p.experiment(Experiment.RECORD_LIVE)) card.addView(ui.switchRow("Record with the phone's mic", "Adds sound from the phone to recordings (the glasses can't send sound while streaming)",
            p.liveRecordAudio, R.drawable.ic_mic) { on -> if (on) a.withMic { p.liveRecordAudio = true } else p.liveRecordAudio = false })
        box.addView(card)
    }

    // ---------------- 3.6: picture math on screen ----------------

    private fun videoSize(): Pair<Int, Int> {
        val p = pipeline
        if (p != null && p.received > 0) return p.size
        snapBitmap?.takeIf { !it.isRecycled }?.let { if (jpegShown > 0) return it.width to it.height }
        return p?.size ?: (320 to 240)
    }

    private fun normalFrameHeight(size: Pair<Int, Int>): Int {
        val ui = a.ui
        val dm = a.resources.displayMetrics
        val w = dm.widthPixels - ui.dp(32)
        return ViewMath.frameHeight(w, size.first, size.second, a.prefs.liveRotation, (dm.heightPixels * 0.62f).toInt())
    }

    /** The frame takes the video's exact shape (or the whole screen in full screen). */
    private fun layoutFrame(size: Pair<Int, Int> = videoSize()) {
        val f = frame ?: return
        val lp = f.layoutParams ?: return
        val h = if (fullscreen) (scroller?.height?.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels) else normalFrameHeight(size)
        if (lp.height != h) { lp.height = h; f.layoutParams = lp }
    }

    /** Fit or fill, rotation, zoom and pan, on the video and on a still picture alike. */
    private fun applyTransform() {
        val p = a.prefs
        val tv = texture
        if (tv != null && tv.width > 0 && tv.height > 0) {
            val (vw, vh) = pipeline?.size ?: (320 to 240)
            val t = ViewMath.transform(tv.width.toFloat(), tv.height.toFloat(), vw, vh, p.liveRotation, p.liveFill, zoom, panX, panY)
            zoom = t.zoom; panX = t.dx; panY = t.dy
            val cx = tv.width / 2f
            val cy = tv.height / 2f
            val m = Matrix()
            m.setScale(t.scaleX, t.scaleY, cx, cy)
            if (t.rotation != 0) m.postRotate(t.rotation.toFloat(), cx, cy)
            if (t.zoom != 1f) m.postScale(t.zoom, t.zoom, cx, cy)
            m.postTranslate(t.dx, t.dy)
            tv.setTransform(m)
            // 4.6.0: the sharpened picture draws in picture pixels: first stretched to the view (as a TextureView does), then the same matrix.
            clearView?.let { cv ->
                val (pw, ph) = clearSize ?: (vw to vh)
                cv.transform.setScale(tv.width.toFloat() / pw, tv.height.toFloat() / ph)
                cv.transform.postConcat(m)
                cv.invalidate()
            }
        }
        val img = snapImage ?: return
        val bmp = snapBitmap?.takeIf { !it.isRecycled } ?: return
        if (img.width <= 0 || img.height <= 0) return
        val t = ViewMath.transform(img.width.toFloat(), img.height.toFloat(), bmp.width, bmp.height, p.liveRotation, p.liveFill, zoom, panX, panY)
        val (sw, _) = ViewMath.shownSize(bmp.width, bmp.height, t.rotation)
        val k = t.shownW / sw
        val m = Matrix()
        m.postTranslate(-bmp.width / 2f, -bmp.height / 2f)
        if (t.rotation != 0) m.postRotate(t.rotation.toFloat())
        m.postScale(k, k)
        m.postTranslate(img.width / 2f + t.dx, img.height / 2f + t.dy)
        img.imageMatrix = m
    }

    /** Pinch to zoom, drag to pan when zoomed, double-tap to zoom in or reset, tap for the controls in full screen. */
    private fun touchLayer(): View {
        val v = View(a).apply { contentDescription = "Live picture. Pinch to zoom, double-tap to zoom in or reset." }
        val scale = ScaleGestureDetector(a, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val nz = ViewMath.clampZoom(zoom * d.scaleFactor)
                val (px, py) = ViewMath.zoomAbout(zoom, nz, panX, panY, d.focusX - v.width / 2f, d.focusY - v.height / 2f)
                zoom = nz; panX = px; panY = py
                applyTransform()
                return true
            }
        })
        val gestures = GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (zoom <= 1f) return false
                panX -= dx; panY -= dy
                applyTransform()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (zoom > 1.01f) { zoom = 1f; panX = 0f; panY = 0f }
                else {
                    val (px, py) = ViewMath.zoomAbout(1f, 2f, 0f, 0f, e.x - v.width / 2f, e.y - v.height / 2f)
                    zoom = 2f; panX = px; panY = py
                }
                applyTransform()
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (fullscreen) toggleControls()
                return true
            }
        })
        v.setOnTouchListener { view, e ->
            scale.onTouchEvent(e)
            gestures.onTouchEvent(e)
            if (zoom > 1f || scale.isInProgress || e.pointerCount > 1) view.parent?.requestDisallowInterceptTouchEvent(true)
            if (e.actionMasked == MotionEvent.ACTION_UP) view.performClick()
            true
        }
        return v
    }

    // ---------------- 3.6: full screen ----------------

    private fun fullscreenControls(): View {
        val ui = a.ui
        val bar = ui.row().apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0x00000000)
            )
            setPadding(ui.dp(12), ui.dp(24), ui.dp(12), ui.dp(16))
            visibility = View.GONE
        }
        fun btn(icon: Int, label: String, onClick: () -> Unit) = ui.iconButton(icon, label, IconBtn.STANDARD, android.graphics.Color.WHITE) {
            onClick(); showControls()
        }.apply { layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)).apply { marginStart = ui.dp(6); marginEnd = ui.dp(6) } }
        bar.addView(btn(R.drawable.ic_close, "Leave full screen") { setFullscreen(false) })
        bar.addView(btn(R.drawable.ic_photo_camera, "Save a snapshot") { snapshot() })
        bar.addView(btn(R.drawable.ic_auto_awesome, "Sharp shot") { sharpSnapshot() })
        bar.addView(btn(R.drawable.ic_record, "Record to phone or stop") { toggleRecording() })
        bar.addView(btn(R.drawable.ic_refresh, "Rotate the picture") {
            a.prefs.liveRotation = ViewMath.nextRotation(a.prefs.liveRotation)
            zoom = 1f; panX = 0f; panY = 0f
            applyTransform()
        })
        bar.addView(btn(R.drawable.ic_contrast, "Fit or fill") {
            a.prefs.liveFill = !a.prefs.liveFill
            zoom = 1f; panX = 0f; panY = 0f
            applyTransform()
        })
        fsControls = bar
        return bar
    }

    private fun showControls() {
        val c = fsControls ?: return
        main.removeCallbacks(hideControls)
        c.animate().cancel()
        c.visibility = View.VISIBLE
        c.alpha = 1f
        main.postDelayed(hideControls, CONTROLS_HIDE_MS)
    }

    private fun toggleControls() {
        val c = fsControls ?: return
        if (c.visibility == View.VISIBLE && c.alpha > 0.5f) { main.removeCallbacks(hideControls); hideControls.run() } else showControls()
    }

    /** Full screen: landscape, no bars, only the picture; the controls show on a tap and hide after 3 s. */
    private fun setFullscreen(on: Boolean) {
        val c = col ?: return
        val f = frame ?: return
        fullscreen = on
        a.setLiveFullscreen(on)
        root?.getChildAt(0)?.visibility = if (on) View.GONE else View.VISIBLE
        for (i in 0 until c.childCount) {
            val v = c.getChildAt(i)
            if (v !== f) v.visibility = if (on) View.GONE else View.VISIBLE
        }
        if (on) c.setPadding(0, 0, 0, 0) else c.setPadding(colPadding[0], colPadding[1], colPadding[2], colPadding[3])
        f.invalidateOutline()
        if (on) { scroller?.scrollTo(0, 0); showControls() }
        else { main.removeCallbacks(hideControls); fsControls?.visibility = View.GONE }
        zoom = 1f; panX = 0f; panY = 0f
        layoutFrame()
        main.post { layoutFrame(); applyTransform() }
    }

    /** The phone turned (full screen asks for landscape): fit the frame again, nothing is rebuilt. */
    fun onConfigChanged() {
        main.post { if (active) { layoutFrame(); applyTransform() } }
    }

    override fun onBack(): Boolean {
        if (fullscreen) { setFullscreen(false); return true }
        return false
    }

    // ---------------- updates ----------------

    private fun update() {
        val p = pipeline ?: return
        val g = a.glasses
        val shownNow = p.shown
        lastShown = shownNow
        val (w, h) = p.size
        val jpegs = jpegShown
        val jfps = jpegs - lastJpegShown
        lastJpegShown = jpegs
        // 3.4: pictures shown a second and kilobits a second, averaged over the last 5 seconds.
        val now = SystemClock.elapsedRealtime()
        rateSamples.addLast(longArrayOf(now, shownNow, p.receivedBytes))
        while (rateSamples.size > 1 && now - rateSamples.first()[0] > 5_000) rateSamples.removeFirst()
        val first = rateSamples.first()
        val span = now - first[0]
        val fps = if (span > 0) (shownNow - first[1]) * 1000.0 / span else 0.0
        val kbps = if (span > 0) (p.receivedBytes - first[2]) * 8.0 / span else 0.0
        val fpsText = if (fps >= 10 || fps == 0.0) "%.0f".format(Locale.US, fps) else "%.1f".format(Locale.US, fps)
        // 3.6: "Live" while pictures render, with the time from the last fragment to the screen.
        val live = p.lastRenderAt != 0L && now - p.lastRenderAt < 1_500
        val lat = p.latencyMs.takeIf { it >= 0 }?.let { " · ~${it.toInt()} ms" } ?: ""
        stats?.text = when {
            linkDown -> "Reconnecting…"
            jpegs > 0 && p.received == 0L -> "Pictures · $jfps fps"
            else -> (if (live) "● Live$lat · " else if (p.received > 0) "Paused · " else "") +
                "${w}×$h · $fpsText fps · ${"%.0f".format(Locale.US, kbps)} kbps" + if (p.dropped > 0) " · ${p.dropped} dropped" else ""
        }
        rateLine?.let { rl ->
            if (p.received > 0) {
                rl.visibility = View.VISIBLE
                rl.text = "${w}×$h · $fpsText fps · ${"%.0f".format(Locale.US, kbps)} kbps (5 s average) · ${g.qualityLabel}\n" +
                    sharpLine() + "\n" +
                    "Latency: " + (p.latencyMs.takeIf { it >= 0 }?.let { "%.0f ms from the last fragment to the screen".format(Locale.US, it) } ?: "measuring") +
                    (if (p.lateDropped > 0) " · ${p.lateDropped} late picture(s) skipped" else "") + "\n" +
                    "Acks: ${g.liveAckLabel}" + (if (g.liveDropped > 0) " · ${g.liveDropped} broken picture(s) skipped" else "") +
                    if (shownNow == 0L && p.waitingForKey > 0) "\nWaiting for a picture the phone can start decoding on…" else ""
            } else rl.visibility = View.GONE
        }
        if (p.received > 0 || jpegs > 0) {
            if (!linkDown) statusBox?.visibility = View.GONE
            if (!videoSeen) { videoSeen = true; renderMode() }
        } else if (openedAt != 0L && !noPictureSaid && !linkDown && SystemClock.elapsedRealtime() - openedAt > Tuning.ms(Knob.L2) &&
            !g.liveOpening && g.preview != XkGlasses.Preview.BUSY && g.state == XkGlasses.State.READY) {
            // 4.3.0: XkGlasses already opened it once more; say so plainly instead of testing commands.
            noPictureSaid = true
            g.addLog("Live view: no picture ${Tuning.ms(Knob.L2) / 1000} s after opening")
            showStatus("No picture from the glasses. Fold and unfold them, or close live view and open it again.", spinning = false)
        }
        if (!linkDown && p.received > 0 && now - p.lastAuAt < 1_000 && statusBox?.visibility == View.VISIBLE &&
            status?.text?.startsWith("Reconnected") == true) statusBox?.visibility = View.GONE
        val since = p.recordingSince
        if (since != 0L) {
            val clock = VoiceRecorder.clock(SystemClock.elapsedRealtime() - since)
            recordButton?.recording = true
            recordButton?.contentDescription = "Stop recording"
            recordLabel?.text = "Recording $clock" + (if (p.recordingAudio) " with sound" else "") + " · tap to stop"
            recPill?.text = "● REC $clock"
            recPill?.visibility = View.VISIBLE
            if (!a.ui.reduceMotion) recPill?.alpha = if ((SystemClock.elapsedRealtime() / 500) % 2 == 0L) 1f else 0.75f
            if (p.received > 0 && SystemClock.elapsedRealtime() - p.lastAuAt > 4_000) {
                p.stopRecording("The video stopped, so the recording was saved.")
            }
        } else {
            recordButton?.recording = false
            recordButton?.contentDescription = "Record to phone"
            recordLabel?.text = "Record to phone"
            recPill?.visibility = View.GONE
        }
    }

    /** 4.6.0: what the picture on screen is, for the rate lines. */
    private fun sharpLine(): String {
        val sh = sharpener
        return when {
            clearOn && sh != null -> "Sharpened (edges, at 320×240) · " + (if (clearView?.bicubic == true) "bicubic to the screen" else "plain stretch") +
                String.format(Locale.US, " · %.1f ms a picture", sh.avgMs)
            fellBack != null -> "Plain picture: sharpening is off for now (${fellBack})"
            else -> "Plain picture (Sharpen live view is off in Fine-tuning)"
        }
    }

    private fun toggleRecording() {
        val p = pipeline ?: return
        if (p.recordingSince != 0L) { a.ui.haptic(recordButton, Haptic.END); p.stopRecording(null); return }
        val go = { withMic: Boolean ->
            a.ui.haptic(recordButton, Haptic.START)
            p.startRecording(withMic) { uri, why ->
                // 4.4.1: the Device check's P9 reads this line.
                if (uri != null) a.glasses.addLog(DeviceCheck.LOG_RECORDING + " to Movies › ${a.prefs.albumName}")
                if (uri != null) a.toast(why ?: "Video saved to Movies › ${a.prefs.albumName}.")
                else a.toast(why ?: "Nothing was recorded.")
                update()
            }
            update()
        }
        if (a.prefs.liveRecordAudio) a.withMic { go(true) } else go(false)
    }

    /**
     * Saves what's on screen, or keeps the current snapshot. Also used by "save a snapshot". 3.6: the
     * decoded picture at the glasses' native size (not the screen's), turned like the screen, optionally
     * 2× upscaled and sharpened on the copy.
     */
    /** 4.1: zero-lag live burst. */
    private val liveRing = LiveRing(16)

    /**
     * 4.6.0 Sharp shot (the "dynamic shot"): the last pictures (Fine-tuning, 12 by default) aligned and combined into one
     * 640×480 picture in the gallery; the live view isn't touched. Takes 1-2.5 s on the phone (logged).
     */
    internal fun sharpSnapshot() {
        val n = Tuning.now[Knob.L14]
        val sh = sharpener
        val rotation = a.prefs.liveRotation
        val count: Int
        val start: (BurstCapture.Done) -> Unit
        if (clearOn && sh != null) {
            val frames = sh.lastFrames(n)
            count = frames.size
            start = { d -> BurstCapture.liveBurst(a, { frames.map { BurstCapture.Frame(it.argb(), it.w, it.h) } }, count, rotation, d) }
        } else {
            val frames = liveRing.snapshot().takeLast(n)
            val w = liveRing.w; val h = liveRing.h
            count = frames.size
            start = { d -> BurstCapture.liveBurst(a, { frames.map { BurstCapture.Frame(it, w, h) } }, count, rotation, d) }
        }
        if (count < 4) { a.toast("Live view hasn't shown enough pictures yet."); return }
        flashView?.let { f -> if (!a.ui.reduceMotion) { f.alpha = 0f; f.animate().alpha(0.6f).setDuration(60).withEndAction { f.animate().alpha(0f).setDuration(90).start() }.start() } }
        a.toast("Sharp shot: combining $count pictures…")
        start { uri, line ->
            a.glasses.addLog(line)
            a.toast(if (uri != null) "Sharp shot saved." else line)
            if (uri != null) a.refreshGalleryIfShown()
        }
    }

    /** 4.2: the picture on screen now, at the glasses' size and turned like the screen, or null (main thread). */
    internal fun frameBitmap(): Bitmap? {
        val raw = rawFrame() ?: return null
        val rotation = a.prefs.liveRotation
        if (rotation == 0) return raw
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
    }

    /** 4.2 "Save that": the last 30 seconds of live video to the album; [done] gets the spoken result. */
    internal fun saveClip(done: (String) -> Unit) {
        val p = pipeline ?: run { done("Open live view first."); return }
        if (p.clipRing == null) { done("Turn on \"${Experiment.SAVE_CLIP.label}\" in Settings › Advanced › Experiments, then reopen live view."); return }
        p.saveClip { uri, secs ->
            if (uri != null) a.refreshGalleryIfShown()
            // 4.4.1: the Device check's P9 reads this line.
            if (uri != null) a.glasses.addLog(DeviceCheck.LOG_CLIP + " ($secs s)")
            done(if (uri != null) VideoClipRing.spoken(secs) else "Live view hasn't sent enough video to save yet.")
        }
    }

    /**
     * 4.2 look with me: the newest live picture as JPEG for the AI, or null. 4.6.0: cleaned for reading, not sharpened
     * (block edges smoothed, Lanczos to 640×480, quality 90): sharpened letters grow false strokes the AI then misreads.
     */
    internal fun frameJpeg(): ByteArray? {
        val b = frameBitmap() ?: return null
        val w = b.width; val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        b.recycle()
        val big = if (w <= 400) ImageEnhance.forAi(px, w, h) else ImageEnhance.Image(px, w, h)
        val out = Bitmap.createBitmap(big.px, big.w, big.h, Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 90, it); out.recycle() }.toByteArray()
    }

    /**
     * The newest picture at the glasses' size, as it came (not sharpened), or null: from the sharpened view's own copy, a
     * TextureView read-back, or the JPEG picture some firmware sends.
     */
    private fun rawFrame(): Bitmap? {
        val jpegOnly = jpegShown > 0 && (pipeline?.received ?: 0L) == 0L
        if (jpegOnly) return snapBitmap?.copy(Bitmap.Config.ARGB_8888, false)
        if (clearOn) sharpener?.last?.let { f -> return Bitmap.createBitmap(f.argb(), f.w, f.h, Bitmap.Config.ARGB_8888) }
        val (vw, vh) = pipeline?.size ?: (320 to 240)
        return texture?.takeIf { it.isAvailable }?.let { runCatching { it.getBitmap(vw, vh) }.getOrNull() }
    }

    internal fun snapshot() {
        val jpegOnly = jpegShown > 0 && (pipeline?.received ?: 0L) == 0L
        val raw = rawFrame() ?: run { a.toast("No picture yet."); return }
        flashView?.let { f ->
            if (!a.ui.reduceMotion) {
                f.alpha = 0f
                f.animate().alpha(0.6f).setDuration(60).withEndAction { f.animate().alpha(0f).setDuration(90).start() }.start()
            }
        }
        val p = a.prefs
        val album = p.albumName
        val rotation = p.liveRotation
        val resolver = a.contentResolver
        Thread {
            val result = runCatching {
                var bmp = raw
                if (rotation != 0) {
                    val m = Matrix().apply { postRotate(rotation.toFloat()) }
                    bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
                }
                // 4.6.0: every snapshot gets the new Enhance (deblock, noise-matched denoise, Lanczos 2×, deblur of the
                // live picture's 0.6 px blur); 4.5.0's "2× + Sharpen" measured worse than doing nothing and is gone.
                val sw = bmp.width
                val sh = bmp.height
                val out = PhotoEnhancer.enhance(bmp, live = !jpegOnly)
                bmp.recycle()
                bmp = out
                val note = PhotoEnhancer.note(bmp.width, bmp.height, sw, sh)
                saveSnapshot(resolver, bmp, album, note)
                val size = "${bmp.width}×${bmp.height}, enhanced"
                bmp.recycle()
                size
            }
            a.runOnUiThread {
                // 4.5.0: logged, so the Device check's P10 can count it.
                a.glasses.addLog(result.fold({ "Live view: snapshot saved ($it)" }, { "Live view: snapshot failed (${it.message})" }))
                a.toast(result.fold({ "Snapshot saved ($it)." }, { "Couldn't save the snapshot." }))
            }
        }.start()
    }


    private fun saveSnapshot(resolver: android.content.ContentResolver, bmp: Bitmap, album: String, note: String? = null) {
        val name = "P3_SNAP_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + album)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val u = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
            ?: throw IllegalStateException("no row")
        try {
            resolver.openOutputStream(u, "w")!!.use { it.write(PhotoEnhancer.jpeg(bmp, note)) }
            resolver.update(u, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.WIDTH, bmp.width)
                put(MediaStore.MediaColumns.HEIGHT, bmp.height)
            }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(u, null, null) }
            throw e
        }
    }

    override fun onHidden() {
        if (!active) return
        active = false
        liveRing.clear()
        main.removeCallbacks(ticker)
        main.removeCallbacks(hideControls)
        // Full screen stays on through a rebuild (coming back to the app); MainActivity ends it when another screen opens.
        snapImage?.setImageDrawable(null)
        snapBitmap?.recycle()
        snapBitmap = null
        val g = a.glasses
        g.removeListener(glassesListener)
        g.videoSink = null
        g.liveGapSink = null
        g.jpegSink = null
        g.previewStateSink = null
        sharpener?.stop(); sharpener = null
        clearOn = false
        clearView?.release(); clearView = null
        surfaceTex = null
        pipeline?.close()
        pipeline = null
        g.closePreview()
        a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        texture = null
        status = null
        stats = null
        recordButton = null
        recordLabel = null
        recPill = null
        statusBox = null
        gridView = null
        flashView = null
        modeBox = null
        rateLine = null
        rateSamples.clear()
        snapImage = null
        frame = null
        col = null
        root = null
        scroller = null
        fsControls = null
        pictureBox = null
        openedAt = 0
        lastShown = 0
        linkDown = false
    }

    private companion object {
        /** No picture this long after opening (the glasses re-open once by themselves before this) says so. */
        const val NO_PICTURE_MS = 9_000L
        /** Full-screen controls hide this long after the last touch. */
        const val CONTROLS_HIDE_MS = 3_000L
    }
}
