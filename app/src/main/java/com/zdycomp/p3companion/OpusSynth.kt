package com.zdycomp.p3companion

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat

/**
 * 4.5.0: a short clip encoded to Ogg Opus on the phone (Android's own Opus encoder, API 29+), for the K1 key test when
 * no glasses question has been recorded yet. Null when the phone has no Opus encoder. Blocking; off the main thread.
 */
object OpusSynth {
    fun toneOgg(ms: Int, rate: Int = MicCapture.RATE): ByteArray? = runCatching {
        val pcm = ShortArray(rate * ms / 1000) { i -> (Math.sin(2 * Math.PI * 440 * i / rate) * 3000).toInt().toShort() }
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, 1).apply { setInteger(MediaFormat.KEY_BIT_RATE, 16_000) }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(fmt) ?: return null
        val codec = MediaCodec.createByCodecName(name)
        val packets = ArrayList<ByteArray>()
        try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val bytes = ByteArray(pcm.size * 2)
            for (i in pcm.indices) { bytes[2 * i] = (pcm[i].toInt() and 0xFF).toByte(); bytes[2 * i + 1] = (pcm[i].toInt() shr 8).toByte() }
            var fed = 0
            var inputDone = false
            val info = MediaCodec.BufferInfo()
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end) {
                if (!inputDone) {
                    val ix = codec.dequeueInputBuffer(10_000)
                    if (ix >= 0) {
                        val buf = codec.getInputBuffer(ix)!!
                        val n = minOf(buf.remaining(), bytes.size - fed, rate / 50 * 2)
                        if (n <= 0) { codec.queueInputBuffer(ix, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { buf.put(bytes, fed, n); codec.queueInputBuffer(ix, 0, n, fed / 2 * 1_000_000L / rate, 0); fed += n }
                    }
                }
                val ox = codec.dequeueOutputBuffer(info, 10_000)
                if (ox >= 0) {
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0) {
                        val out = codec.getOutputBuffer(ox)!!
                        val b = ByteArray(info.size); out.position(info.offset); out.get(b); packets += b
                    }
                    codec.releaseOutputBuffer(ox, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release()
        }
        if (packets.isEmpty()) null else OggOpus.build(packets)
    }.getOrNull()
}
