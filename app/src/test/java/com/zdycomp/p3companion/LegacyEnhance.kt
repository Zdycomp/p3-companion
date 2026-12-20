package com.zdycomp.p3companion

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 4.6.0: the 4.5.0 picture kernels, kept only so the tests can show the new ones beat them: the photo/snapshot
 * Enhance (fixed bilateral, Lanczos, 3×3 adaptive unsharp), the live 3×3 GPU kernel's reference, and the snapshot
 * "2× + Sharpen" unsharp (ViewMath.unsharp). Copied unchanged from 4.5.0 (cc6f158).
 */
object LegacyEnhance {
    const val DEFAULT_STRENGTH = 0.6f
    private fun luma(c: Int): Float = ImageEnhance.luma(c)
    private fun clamp8(v: Float): Int = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()
    private fun argb(r: Float, g: Float, b: Float): Int = (0xFF shl 24) or (clamp8(r) shl 16) or (clamp8(g) shl 8) or clamp8(b)

    /** The whole pipeline. [scale] 2 or 3; [strength] 0..1 (0.6 is the default "natural" look). */
    fun enhance(px: IntArray, w: Int, h: Int, scale: Int = 2, strength: Float = DEFAULT_STRENGTH): ImageEnhance.Image {
        require(w > 0 && h > 0 && px.size >= w * h) { "bad image" }
        val s = strength.coerceIn(0f, 1f)
        val k = scale.coerceIn(1, 4)
        val clean = if (s > 0f) bilateral3(px, w, h, sigmaRange = 6f + 14f * s) else px.copyOf(w * h)
        val big = if (k > 1) ImageEnhance.upscale(clean, w, h, w * k, h * k) else clean
        val bw = w * k
        val bh = h * k
        val sharp = if (s > 0f) unsharp(big, bw, bh, amount = 0.35f + 0.9f * s, threshold = 2f + 2f * (1 - s)) else big
        val toned = if (s > 0f) ImageEnhance.tone(sharp, contrast = 1f + 0.08f * s, saturation = 1f + 0.12f * s) else sharp
        return ImageEnhance.Image(toned, bw, bh)
    }

    /**
     * A 3×3 bilateral filter: neighbours count less the more their colour differs ([sigmaRange] in 0..255
     * levels), so grain and JPEG blocks smooth out while real edges stay sharp.
     */
    fun bilateral3(px: IntArray, w: Int, h: Int, sigmaRange: Float = 12f): IntArray {
        val out = IntArray(w * h)
        val spatial = floatArrayOf(0.6065f, 1f, 0.6065f) // exp(-d²/2) for d = 1, 0, 1 (σ = 1 px)
        val lut = FloatArray(766) { d -> exp(-(d / 3.0).let { it * it } / (2.0 * sigmaRange * sigmaRange)).toFloat() }
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
            var r = 0f; var g = 0f; var b = 0f; var sum = 0f
            for (dy in -1..1) {
                val yy = (y + dy).coerceIn(0, h - 1)
                for (dx in -1..1) {
                    val n = px[yy * w + (x + dx).coerceIn(0, w - 1)]
                    val nr = (n shr 16) and 0xFF; val ng = (n shr 8) and 0xFF; val nb = n and 0xFF
                    val diff = abs(nr - cr) + abs(ng - cg) + abs(nb - cb)
                    val wt = spatial[dx + 1] * spatial[dy + 1] * lut[diff]
                    r += wt * nr; g += wt * ng; b += wt * nb; sum += wt
                }
            }
            out[y * w + x] = argb(r / sum, g / sum, b / sum)
        }
        return out
    }

    /** A 3×3 median per channel (an alternative denoise for salt-and-pepper noise). */
    fun median3(px: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        val rs = IntArray(9); val gs = IntArray(9); val bs = IntArray(9)
        for (y in 0 until h) for (x in 0 until w) {
            var k = 0
            for (dy in -1..1) for (dx in -1..1) {
                val n = px[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                rs[k] = (n shr 16) and 0xFF; gs[k] = (n shr 8) and 0xFF; bs[k] = n and 0xFF; k++
            }
            rs.sort(); gs.sort(); bs.sort()
            out[y * w + x] = (0xFF shl 24) or (rs[4] shl 16) or (gs[4] shl 8) or bs[4]
        }
        return out
    }

    /**
     * Adaptive unsharp mask: the detail (pixel minus a 3×3 Gaussian blur of the brightness) is added back
     * [amount] times, faded out for differences under [threshold] levels (noise stays as it is), and each
     * result is held within its 3×3 neighbourhood's range plus a small margin, so edges get crisper
     * without light or dark halos.
     */
    fun unsharp(px: IntArray, w: Int, h: Int, amount: Float = 0.8f, threshold: Float = 3f): IntArray {
        val lum = FloatArray(w * h) { luma(px[it]) }
        val out = IntArray(w * h)
        val margin = 6
        for (y in 0 until h) for (x in 0 until w) {
            var blur = 0f
            for (dy in -1..1) {
                val yy = (y + dy).coerceIn(0, h - 1)
                val wy = if (dy == 0) 2f else 1f
                for (dx in -1..1) {
                    val wx = if (dx == 0) 2f else 1f
                    blur += wx * wy * lum[yy * w + (x + dx).coerceIn(0, w - 1)]
                }
            }
            blur /= 16f
            val c = px[y * w + x]
            val d = lum[y * w + x] - blur
            val ad = abs(d)
            val gain = if (ad <= threshold) 0f else amount * ((ad - threshold) / (threshold * 2f)).coerceAtMost(1f)
            if (gain == 0f) { out[y * w + x] = c or (0xFF shl 24); continue }
            var minR = 255; var minG = 255; var minB = 255; var maxR = 0; var maxG = 0; var maxB = 0
            for (dy in -1..1) for (dx in -1..1) {
                val n = px[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                val nr = (n shr 16) and 0xFF; val ng = (n shr 8) and 0xFF; val nb = n and 0xFF
                if (nr < minR) minR = nr; if (nr > maxR) maxR = nr
                if (ng < minG) minG = ng; if (ng > maxG) maxG = ng
                if (nb < minB) minB = nb; if (nb > maxB) maxB = nb
            }
            val add = gain * d
            val r = (((c shr 16) and 0xFF) + add).coerceIn((minR - margin).toFloat(), (maxR + margin).toFloat())
            val g = (((c shr 8) and 0xFF) + add).coerceIn((minG - margin).toFloat(), (maxG + margin).toFloat())
            val b = ((c and 0xFF) + add).coerceIn((minB - margin).toFloat(), (maxB + margin).toFloat())
            out[y * w + x] = argb(r, g, b)
        }
        return out
    }

    /**
     * The light 3×3 kernel for the live picture: centre 1 + 4·[amount], the four neighbours −[amount]
     * (the live view runs the same kernel on the GPU; this is its reference).
     */
    fun sharpen3x3(px: IntArray, w: Int, h: Int, amount: Float = 0.5f): IntArray {
        val out = IntArray(w * h)
        val c0 = 1f + 4f * amount
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            val up = px[(y - 1).coerceAtLeast(0) * w + x]
            val dn = px[(y + 1).coerceAtMost(h - 1) * w + x]
            val lf = px[y * w + (x - 1).coerceAtLeast(0)]
            val rt = px[y * w + (x + 1).coerceAtMost(w - 1)]
            fun ch(sh: Int): Float = c0 * ((c shr sh) and 0xFF) - amount * (((up shr sh) and 0xFF) + ((dn shr sh) and 0xFF) + ((lf shr sh) and 0xFF) + ((rt shr sh) and 0xFF))
            out[y * w + x] = argb(ch(16), ch(8), ch(0))
        }
        return out
    }

    /**
     * Unsharp mask on ARGB pixels: each channel + [amount] × (channel − 3×3 box blur), alpha kept.
     * Edges get crisper, flat areas stay the same. Returns a new array.
     */
    fun snapshotUnsharp(px: IntArray, w: Int, h: Int, amount: Float = 0.6f): IntArray {
        require(px.size >= w * h && w > 0 && h > 0)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0; var n = 0
                for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) {
                    val c = px[yy * w + xx]
                    r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
                }
                val c = px[y * w + x]
                fun ch(v: Int, blur: Int): Int = (v + amount * (v - blur.toFloat() / n)).toInt().coerceIn(0, 255)
                val nr = ch((c shr 16) and 0xFF, r)
                val ng = ch((c shr 8) and 0xFF, g)
                val nb = ch(c and 0xFF, b)
                out[y * w + x] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        return out
    }
}
