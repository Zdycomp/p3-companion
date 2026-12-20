package com.zdycomp.p3companion

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 4.6.0: the live picture, sharpened at its own size (p3-sharpen-2026-12-20 DESIGN §5.1.4-5.2). Each decoded
 * 320×240 picture is sharpened on its edges only ([Sharpen.edges]: flat areas are smoothed a little instead, so grain
 * and video blocks don't get louder), turned to ARGB, and the screen draws it with a bicubic shader ([BICUBIC_AGSL])
 * instead of the plain bilinear stretch of 4.5.0.
 *
 * Averaging several aligned live pictures (DESIGN item 1) was built and measured first: on an H.264-like stream it
 * gained nothing over this (the codec already removes grain, and its pictures copy each other), so the pictures are
 * combined only for the Sharp shot ([BurstSR]), where it pays. Pure Kotlin on arrays: the JVM tests run this code.
 */
class LiveClear(val w: Int, val h: Int) {
    private val n = w * h
    /** The shown luma (edge-sharpened). */
    val shown = FloatArray(n)
    private val s1 = FloatArray(n); private val s2 = FloatArray(n); private val s3 = FloatArray(n)
    /** Noise of the last picture (levels), measured every [NOISE_EVERY] pictures. */
    var noise = 2.0; private set
    var frames = 0L; private set

    /** One picture's luma (0..255 codes) into [shown]. */
    fun process(y: FloatArray) {
        require(y.size >= n)
        if (frames % NOISE_EVERY == 0L) noise = Sharpen.noise(y, w, h).coerceIn(1.0, 8.0)
        frames++
        Sharpen.edges(y, shown, w, h, noise, AMOUNT, SIZE, SMOOTH, HALO, s1, s2, s3)
    }

    companion object {
        const val NOISE_EVERY = 15L
        /** The live edge sharpening: amount, size (live px), flat-area smoothing and halo limit (levels). */
        const val AMOUNT = 2.0f
        const val SIZE = 0.7f
        const val SMOOTH = 0.3f
        const val HALO = 8f

        /**
         * The screen's bicubic (Catmull-Rom) upscale of the native picture, drawn in picture coordinates (the canvas
         * matrix does fit, rotation, zoom and pan), held within the 2×2 neighbours' range so it never rings.
         */
        const val BICUBIC_AGSL = """
            uniform shader image;
            uniform float2 size;
            half4 tex(float2 c) { return image.eval(clamp(c, float2(0.5), size - float2(0.5))); }
            half4 row(float2 base, float dy, float4 wx) {
                return tex(base + float2(-1.0, dy)) * half(wx.x) + tex(base + float2(0.0, dy)) * half(wx.y) +
                       tex(base + float2(1.0, dy)) * half(wx.z) + tex(base + float2(2.0, dy)) * half(wx.w);
            }
            float4 cr(float f) {
                return float4(f * (-0.5 + f * (1.0 - 0.5 * f)), 1.0 + f * f * (-2.5 + 1.5 * f),
                              f * (0.5 + f * (2.0 - 1.5 * f)), f * f * (-0.5 + 0.5 * f));
            }
            half4 main(float2 p) {
                float2 t = p - 0.5;
                float2 i = floor(t);
                float2 f = t - i;
                float2 base = i + 0.5;
                float4 wx = cr(f.x);
                float4 wy = cr(f.y);
                half4 c = row(base, -1.0, wx) * half(wy.x) + row(base, 0.0, wx) * half(wy.y) +
                          row(base, 1.0, wx) * half(wy.z) + row(base, 2.0, wx) * half(wy.w);
                half4 a = tex(base); half4 b = tex(base + float2(1.0, 0.0));
                half4 d = tex(base + float2(0.0, 1.0)); half4 e = tex(base + float2(1.0, 1.0));
                half4 lo = min(min(a, b), min(d, e)); half4 hi = max(max(a, b), max(d, e));
                return clamp(c, lo, hi);
            }
        """
    }
}

/** 4.6.0: the picture kernels shared by live view, snapshots and photos (luma planes, 0..255). */
object Sharpen {
    /** Immerkær noise on a 2-px grid (levels), 0.5..12. */
    fun noise(p: FloatArray, w: Int, h: Int): Double {
        val hist = IntArray(1024)
        var c = 0
        for (y in 1 until h - 1 step 2) for (x in 1 until w - 1 step 2) {
            val i = y * w + x
            val l = abs(p[i - w] + p[i - 1] - 4 * p[i] + p[i + 1] + p[i + w])
            hist[min(1023, (l * 4).toInt())]++; c++
        }
        if (c == 0) return 2.0
        var cum = 0; var med = 0
        for (b in 0 until 1024) { cum += hist[b]; if (cum * 2 >= c) { med = b; break } }
        return (1.4826 * ((med + 0.5) / 4.0) / sqrt(20.0)).coerceIn(0.5, 12.0)
    }

    fun kernel5(sigma: Float): FloatArray {
        val k1 = exp(-1f / (2 * sigma * sigma)); val k2 = exp(-4f / (2 * sigma * sigma))
        val s = 1f + 2 * k1 + 2 * k2
        return floatArrayOf(k2 / s, k1 / s, 1f / s, k1 / s, k2 / s)
    }

    /** Separable 5-tap filter, edges clamped. */
    fun sep5(src: FloatArray, out: FloatArray, tmp: FloatArray, w: Int, h: Int, k: FloatArray) {
        val a = k[0]; val b = k[1]; val c = k[2]
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                val xm2 = r + max(0, x - 2); val xm1 = r + max(0, x - 1); val xp1 = r + min(w - 1, x + 1); val xp2 = r + min(w - 1, x + 2)
                tmp[r + x] = a * (src[xm2] + src[xp2]) + b * (src[xm1] + src[xp1]) + c * src[r + x]
            }
        }
        for (y in 0 until h) {
            val ym2 = max(0, y - 2) * w; val ym1 = max(0, y - 1) * w; val yp1 = min(h - 1, y + 1) * w; val yp2 = min(h - 1, y + 2) * w
            val r = y * w
            for (x in 0 until w) out[r + x] = a * (tmp[ym2 + x] + tmp[yp2 + x]) + b * (tmp[ym1 + x] + tmp[yp1 + x]) + c * tmp[r + x]
        }
    }

    /**
     * Edge-only sharpening ("sharpen the edges, not the middles"): the fine detail D = Y − G_s(Y) is added back
     * [amount] times where the local edge is well above the noise, after taking [noise] off its size (coring); in
     * flat areas [smooth] of D is taken away instead. Each pixel stays within its 3×3 range ± [halo] levels.
     */
    fun edges(src: FloatArray, out: FloatArray, w: Int, h: Int, noise: Double, amount: Float, size: Float, smooth: Float, halo: Float,
              b: FloatArray = FloatArray(w * h), t: FloatArray = FloatArray(w * h), mx: FloatArray = FloatArray(w * h)) {
        sep5(src, b, t, w, h, kernel5(size.coerceIn(0.4f, 1.2f)))
        val sn = noise.toFloat()
        val lo = 1.5f * sn; val hi = 4f * sn
        val lo2 = lo * lo; val hi2 = hi * hi
        val core = sn
        // Row min/max over 3 (t = min, b2 = max), then columns.
        val mn = t
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                val a0 = src[r + max(0, x - 1)]; val a1 = src[r + x]; val a2 = src[r + min(w - 1, x + 1)]
                mn[r + x] = min(a0, min(a1, a2)); mx[r + x] = max(a0, max(a1, a2))
            }
        }
        for (y in 0 until h) {
            val ra = max(0, y - 1) * w; val rb = y * w; val rc = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val i = rb + x
                val lo3 = min(mn[ra + x], min(mn[i], mn[rc + x])) - halo
                val hi3 = max(mx[ra + x], max(mx[i], mx[rc + x])) + halo
                val gx = 0.5f * (b[rb + min(w - 1, x + 1)] - b[rb + max(0, x - 1)])
                val gy = 0.5f * (b[rc + x] - b[ra + x])
                val g2 = gx * gx + gy * gy
                val e = if (g2 <= lo2) 0f else if (g2 >= hi2) 1f else {
                    val s = (sqrt(g2) - lo) / (hi - lo); s * s * (3 - 2 * s)
                }
                val d = src[i] - b[i]
                val ad = abs(d)
                val dc = if (ad <= core) 0f else if (d > 0) d - core else d + core
                val v = src[i] + amount * e * dc - smooth * (1 - e) * d
                out[i] = if (v < lo3) lo3 else if (v > hi3) hi3 else v
            }
        }
    }

    // ---------------- YUV ----------------

    /**
     * BT.601 YUV 4:2:0 to ARGB: [y] at w×h (already processed, floats), [u]/[v] at cw×ch bytes, bilinear chroma.
     * [full] for full-range video (JPEG-style), else limited range (16-235), as decoders send by default.
     */
    fun yuvToArgb(y: FloatArray, u: ByteArray, v: ByteArray, w: Int, h: Int, cw: Int, ch: Int, full: Boolean, out: IntArray) {
        val ys = if (full) 1f else 255f / 219f; val y0 = if (full) 0f else 16f
        val cs = if (full) 1f else 255f / 224f
        for (yy in 0 until h) {
            val cy = ((yy + 0.5f) / 2f - 0.5f).coerceIn(0f, (ch - 1).toFloat())
            val cy0 = cy.toInt(); val cy1 = min(ch - 1, cy0 + 1); val fy = cy - cy0
            val r = yy * w
            for (xx in 0 until w) {
                val cx = ((xx + 0.5f) / 2f - 0.5f).coerceIn(0f, (cw - 1).toFloat())
                val cx0 = cx.toInt(); val cx1 = min(cw - 1, cx0 + 1); val fx = cx - cx0
                val i00 = cy0 * cw + cx0; val i10 = cy0 * cw + cx1; val i01 = cy1 * cw + cx0; val i11 = cy1 * cw + cx1
                val uu = lerp2(u, i00, i10, i01, i11, fx, fy) - 128f
                val vv = lerp2(v, i00, i10, i01, i11, fx, fy) - 128f
                val l = (y[r + xx] - y0) * ys
                val cb = uu * cs; val cr = vv * cs
                out[r + xx] = argb(l + 1.402f * cr, l - 0.344136f * cb - 0.714136f * cr, l + 1.772f * cb)
            }
        }
    }

    private fun lerp2(p: ByteArray, i00: Int, i10: Int, i01: Int, i11: Int, fx: Float, fy: Float): Float {
        val a = (p[i00].toInt() and 0xFF) + ((p[i10].toInt() and 0xFF) - (p[i00].toInt() and 0xFF)) * fx
        val b = (p[i01].toInt() and 0xFF) + ((p[i11].toInt() and 0xFF) - (p[i01].toInt() and 0xFF)) * fx
        return a + (b - a) * fy
    }

    fun argb(r: Float, g: Float, b: Float): Int = (0xFF shl 24) or (c8(r) shl 16) or (c8(g) shl 8) or c8(b)
    private fun c8(v: Float): Int = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()

    /** Luma bytes to floats. */
    fun toFloat(src: ByteArray, out: FloatArray, n: Int) { for (i in 0 until n) out[i] = (src[i].toInt() and 0xFF).toFloat() }

    /** A grey ARGB picture of a luma plane (tests and logs). */
    fun grey(p: FloatArray): IntArray = IntArray(p.size) { val g = p[it].roundToInt().coerceIn(0, 255); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
}
