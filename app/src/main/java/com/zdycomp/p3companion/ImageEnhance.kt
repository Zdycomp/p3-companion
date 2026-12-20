package com.zdycomp.p3companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * The on-phone picture enhancement for Bluetooth photos and live-view snapshots, in plain Kotlin on ARGB [IntArray]
 * pixels so the JVM tests run exactly the code the app runs (no Bitmap, no java.awt). Call it off the main thread.
 *
 * 4.6.0 (p3-sharpen-2026-12-20 BENCH §6.1): the 4.0 chain (a fixed bilateral that wiped faint text, then a 3×3
 * unsharp at the wrong scale) came out a little softer than a plain bicubic upscale. Now, on the brightness only:
 * deblock if the picture is blocky, a denoise matched to the measured noise, Lanczos-3 to 2×, then Richardson-Lucy
 * that undoes the camera's own blur (a Gaussian of [psf] source px: 1.2 for a photo, 0.6 for a live picture), held
 * within each pixel's neighbourhood range so it draws no halos. Colour is upscaled by Lanczos. The glasses only send
 * 640×480 (320×240 live), so nothing is invented: this undoes blur, grain and block edges.
 */
object ImageEnhance {

    class Image(val px: IntArray, val w: Int, val h: Int)

    /** The whole pipeline: [scale]× (2 is all the detail holds), [psf] the source blur, [live] a 4×4-block H.264 picture. */
    fun enhance(px: IntArray, w: Int, h: Int, scale: Int = 2, psf: Double = PSF_PHOTO, live: Boolean = false,
                iters: Int = RL_ITERS, denoise: Double = DENOISE_RANGE): Image {
        require(w > 0 && h > 0 && px.size >= w * h) { "bad image" }
        val k = scale.coerceIn(1, 4)
        val ycc = Ycc.of(px, w, h)
        var y = ycc.y
        // Block edges first (JPEG 8×8, H.264 4×4), only when they show.
        if (w >= 16 && h >= 16) y = Deblock.run(y, live).plane
        // A denoise matched to the measured noise (4.0 used a fixed 14 levels, which took faint strokes with it).
        val noise = Sharpen.noise(y.v, w, h)
        if (noise > DENOISE_ABOVE && denoise > 0) y = bilateral(y, (denoise * noise).toFloat())
        val bw = w * k; val bh = h * k
        val up = if (k > 1) lanczos(y, bw, bh) else y
        val cb = if (k > 1) lanczos(ycc.cb, bw, bh) else ycc.cb
        val cr = if (k > 1) lanczos(ycc.cr, bw, bh) else ycc.cr
        // Richardson-Lucy with the camera's blur on the big grid, then each pixel held in its neighbourhood's range.
        val sharp = if (k > 1 || psf > 0.3) {
            val rl = Deconv.rlTv(up, psf * k, iters, 0.0)
            clampTo(rl, up, k, HALO)
        } else up
        val out = Ycc(sharp, cb, cr).toArgb()
        return Image(tone(out, contrast = 1.03f, saturation = 1.05f), bw, bh)
    }

    /**
     * 4.6.0: the live picture as the AI gets it when no photo can be taken: block edges smoothed and Lanczos-3 to 2×,
     * with no sharpening at all (sharpened letters grow false strokes, and the AI then reads them wrong).
     */
    fun forAi(px: IntArray, w: Int, h: Int): Image {
        require(w > 0 && h > 0 && px.size >= w * h) { "bad image" }
        val ycc = Ycc.of(px, w, h)
        val y = if (w >= 16 && h >= 16) Deblock.run(ycc.y, true).plane else ycc.y
        val out = Ycc(lanczos(y, 2 * w, 2 * h), lanczos(ycc.cb, 2 * w, 2 * h), lanczos(ycc.cr, 2 * w, 2 * h)).toArgb()
        return Image(out, 2 * w, 2 * h)
    }

    /** 4.6.0: the camera's blur (bench "Calibrate"): σ in source px for a 640×480 photo and a 320×240 live picture. */
    const val PSF_PHOTO = BurstSR.PSF_PHOTO
    const val PSF_LIVE = BurstSR.PSF_LIVE
    const val RL_ITERS = 10
    const val HALO = 6f
    const val DENOISE_ABOVE = 1.2
    /** The bilateral's range is this many times the measured noise (3 kept SSIM up without eating 1-2 px strokes). */
    const val DENOISE_RANGE = 3.0

    /** Separable Lanczos-3 resize of a plane, edges repeated. */
    fun lanczos(p: Plane, dw: Int, dh: Int): Plane {
        val w = p.w; val h = p.h
        val tx = taps(w, dw); val ty = taps(h, dh)
        val mid = FloatArray(dw * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until dw) {
                var a = 0f
                val s0 = tx.start[x]
                for (t in 0 until tx.n) a += tx.weights[x * tx.n + t] * p.v[row + (s0 + t).coerceIn(0, w - 1)]
                mid[y * dw + x] = a
            }
        }
        val out = FloatArray(dw * dh)
        Sr.parallelRows(dh) { y ->
            val s0 = ty.start[y]
            val rows = IntArray(ty.n) { (s0 + it).coerceIn(0, h - 1) * dw }
            for (x in 0 until dw) {
                var a = 0f
                for (t in 0 until ty.n) a += ty.weights[y * ty.n + t] * mid[rows[t] + x]
                out[y * dw + x] = a
            }
        }
        return Plane(dw, dh, out)
    }

    /** A 3×3 bilateral on one plane: neighbours count less the more they differ ([sigmaRange] levels). */
    fun bilateral(p: Plane, sigmaRange: Float): Plane {
        val w = p.w; val h = p.h
        val o = Plane(w, h)
        val inv = 1f / (2 * sigmaRange * sigmaRange)
        val lut = FloatArray(256) { d -> exp(-(d * d) * inv) }
        val sp = floatArrayOf(0.6065f, 1f, 0.6065f)
        for (y in 0 until h) for (x in 0 until w) {
            val c = p.v[y * w + x]
            var s = 0f; var ws = 0f
            for (dy in -1..1) {
                val yy = (y + dy).coerceIn(0, h - 1) * w
                for (dx in -1..1) {
                    val q = p.v[yy + (x + dx).coerceIn(0, w - 1)]
                    val wt = sp[dx + 1] * sp[dy + 1] * lut[min(255, abs(q - c).toInt())]
                    s += wt * q; ws += wt
                }
            }
            o.v[y * w + x] = s / ws
        }
        return o
    }

    /** Each pixel of [v] held within the (2·[k]+1)² range of [ref] ± [margin] levels. */
    fun clampTo(v: Plane, ref: Plane, k: Int, margin: Float): Plane {
        var lo = ref; var hi = ref
        repeat(k) { lo = Sr.min3(lo); hi = Sr.max3(hi) }
        return Plane(v.w, v.h, FloatArray(v.v.size) { i -> v.v[i].coerceIn(lo.v[i] - margin, hi.v[i] + margin) })
    }

    // ---------------- Lanczos-3 resize ----------------

    /** Lanczos window with a = 3: sinc(x)·sinc(x/3) for |x| < 3. */
    fun lanczos3(x: Double): Double {
        val ax = abs(x)
        if (ax < 1e-9) return 1.0
        if (ax >= 3.0) return 0.0
        val px = PI * x
        return 3.0 * sin(px) * sin(px / 3.0) / (px * px)
    }

    /** For each of [dst] output positions: the first source index and 6 normalised weights (clamped at the edges). */
    class Taps(val start: IntArray, val weights: FloatArray, val n: Int = 6)

    fun taps(src: Int, dst: Int): Taps {
        val n = 6
        val start = IntArray(dst)
        val wts = FloatArray(dst * n)
        val ratio = src.toDouble() / dst
        for (o in 0 until dst) {
            val center = (o + 0.5) * ratio - 0.5
            val first = floor(center).toInt() - 2
            start[o] = first
            var sum = 0.0
            for (t in 0 until n) {
                val v = lanczos3(center - (first + t))
                wts[o * n + t] = v.toFloat()
                sum += v
            }
            for (t in 0 until n) wts[o * n + t] = (wts[o * n + t] / sum).toFloat()
        }
        return Taps(start, wts, n)
    }

    /** Separable Lanczos-3 resize to [dw]×[dh]; edge pixels repeat outwards. */
    fun upscale(px: IntArray, w: Int, h: Int, dw: Int, dh: Int): IntArray {
        val tx = taps(w, dw)
        val ty = taps(h, dh)
        // Horizontal pass into floats: 3 channels.
        val mid = FloatArray(dw * h * 3)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until dw) {
                var r = 0f; var g = 0f; var b = 0f
                val s0 = tx.start[x]
                for (t in 0 until tx.n) {
                    val sx = (s0 + t).coerceIn(0, w - 1)
                    val c = px[row + sx]
                    val wt = tx.weights[x * tx.n + t]
                    r += wt * ((c shr 16) and 0xFF); g += wt * ((c shr 8) and 0xFF); b += wt * (c and 0xFF)
                }
                val i = (y * dw + x) * 3
                mid[i] = r; mid[i + 1] = g; mid[i + 2] = b
            }
        }
        val out = IntArray(dw * dh)
        for (y in 0 until dh) {
            val s0 = ty.start[y]
            for (x in 0 until dw) {
                var r = 0f; var g = 0f; var b = 0f
                for (t in 0 until ty.n) {
                    val sy = (s0 + t).coerceIn(0, h - 1)
                    val i = (sy * dw + x) * 3
                    val wt = ty.weights[y * ty.n + t]
                    r += wt * mid[i]; g += wt * mid[i + 1]; b += wt * mid[i + 2]
                }
                out[y * dw + x] = argb(r, g, b)
            }
        }
        return out
    }





    // ---------------- colour ----------------

    /** Contrast around mid-grey and saturation around each pixel's own brightness; grey stays grey. */
    fun tone(px: IntArray, contrast: Float = 1.05f, saturation: Float = 1.08f): IntArray = IntArray(px.size) { i ->
        val c = px[i]
        var r = ((c shr 16) and 0xFF).toFloat(); var g = ((c shr 8) and 0xFF).toFloat(); var b = (c and 0xFF).toFloat()
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        r = y + (r - y) * saturation; g = y + (g - y) * saturation; b = y + (b - y) * saturation
        argb((r - 128f) * contrast + 128f, (g - 128f) * contrast + 128f, (b - 128f) * contrast + 128f)
    }

    fun luma(c: Int): Float = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)

    private fun clamp8(v: Float): Int = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()

    private fun argb(r: Float, g: Float, b: Float): Int = (0xFF shl 24) or (clamp8(r) shl 16) or (clamp8(g) shl 8) or clamp8(b)

    /** "Enhanced 1280×960 from 640×480" for the gallery's details. */
    fun label(w: Int, h: Int, srcW: Int, srcH: Int): String = "Enhanced ${w}×$h from ${srcW}×$srcH"
}

/**
 * 4.0: a JPEG comment (COM, FF FE) that says how a picture was enhanced, written right after the start
 * marker so the gallery's details can read it from the file's first bytes and say so honestly.
 */
object JpegCom {
    const val TAG = "P3 Companion: "

    /** [jpeg] with a COM segment holding [text] right after SOI. Not a JPEG: unchanged. */
    fun insert(jpeg: ByteArray, text: String): ByteArray {
        if (jpeg.size < 2 || (jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8) return jpeg
        val body = (TAG + text).toByteArray(Charsets.UTF_8).let { if (it.size > 60_000) it.copyOf(60_000) else it }
        val len = body.size + 2
        val out = ByteArray(jpeg.size + 4 + body.size)
        out[0] = 0xFF.toByte(); out[1] = 0xD8.toByte()
        out[2] = 0xFF.toByte(); out[3] = 0xFE.toByte()
        out[4] = (len shr 8).toByte(); out[5] = (len and 0xFF).toByte()
        System.arraycopy(body, 0, out, 6, body.size)
        System.arraycopy(jpeg, 2, out, 6 + body.size, jpeg.size - 2)
        return out
    }

    /** The app's comment text (without [TAG]) from the start of a JPEG, or null. Stops at the first frame header. */
    fun read(b: ByteArray, len: Int = b.size): String? {
        if (len < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
        var p = 2
        while (p + 4 <= len) {
            if ((b[p].toInt() and 0xFF) != 0xFF) return null
            val m = b[p + 1].toInt() and 0xFF
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { p += 2; continue }
            if (m == 0xDA || JpegInfo.isSof(m)) return null
            val segLen = ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
            if (segLen < 2) return null
            if (m == 0xFE && p + 2 + segLen <= len) {
                val text = String(b, p + 4, segLen - 2, Charsets.UTF_8)
                if (text.startsWith(TAG)) return text.removePrefix(TAG)
            }
            p += 2 + segLen
        }
        return null
    }
}
