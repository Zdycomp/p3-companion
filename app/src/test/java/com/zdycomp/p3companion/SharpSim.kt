package com.zdycomp.p3companion

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 4.6.0 test-only camera for the sharpening tests (p3-sharpen-2026-12-20 DESIGN §8.1): a scene with small text
 * (3×5 glyphs at 4-8 px cap height), a 5° slanted edge for MTF50, texture and a gradient, drawn once on a canvas
 * at 8 samples per picture pixel. A frame is the scene moved by (dx, dy), blurred by the lens, area-sampled to the
 * picture grid, with noise, then (live) through an H.264-like codec: 4×4 DCT blocks with a dead-zone quantiser,
 * P-frames predicted from the last reconstruction with a ±2 px motion search (to half a pixel) per 16×16 block, and an
 * in-loop deblock. The ground truth is the same scene with no blur, noise or codec on the 2× grid.
 */
class SharpScene(val w: Int, val h: Int, seed: Long = 5) {
    private val margin = 16
    private val cw = (w + 2 * margin) * S
    private val chh = (h + 2 * margin) * S
    private val canvas = FloatArray(cw * chh)
    /** The slanted edge's box (picture px of an unshifted frame): x0, y0, x1, y1. */
    val edgeBox = intArrayOf((w * 0.05).toInt(), (h * 0.08).toInt(), (w * 0.05).toInt() + 24, (h * 0.08).toInt() + 30)
    /** Where the text is (picture px): x0, y0, x1, y1. */
    val textBox = intArrayOf((w * 0.30).toInt(), (h * 0.06).toInt(), (w * 0.97).toInt(), (h * 0.62).toInt())

    init {
        val rnd = Random(seed)
        // Background: gradient and texture.
        for (cy in 0 until chh) for (cx in 0 until cw) {
            val x = cx.toDouble() / S - margin; val y = cy.toDouble() / S - margin
            canvas[cy * cw + cx] = (60 + 120 * (0.5 * x / w + 0.5 * y / h) + 28 * sin(0.37 * x + 0.21 * y) * sin(0.29 * y - 0.13 * x)).toFloat()
        }
        // The slanted edge (5° from vertical): dark left, light right.
        val (ex0, ey0, ex1, ey1) = edgeBox.toList()
        val t5 = tan(Math.toRadians(5.0))
        val midX = (ex0 + ex1) / 2.0
        fill(ex0 - 2.0, ey0 - 2.0, ex1 + 2.0, ey1 + 2.0) { x, y -> if (x - midX < (y - (ey0 + ey1) / 2.0) * t5) 55f else 200f }
        // Text: paper, then rows of glyphs with cap heights 4, 5, 6 and 8 px.
        val (tx0, ty0, tx1, ty1) = textBox.toList()
        fill(tx0.toDouble(), ty0.toDouble(), tx1.toDouble(), ty1.toDouble()) { _, _ -> 205f }
        var yRow = ty0 + 2.0
        for (cap in doubleArrayOf(4.0, 5.0, 6.0, 8.0, 4.0, 5.0)) {
            if (yRow + cap > ty1 - 1) break
            val stroke = cap / 5.0
            var xg = tx0 + 2.0
            while (xg + 3 * stroke < tx1 - 2) {
                val g = GLYPHS[rnd.nextInt(GLYPHS.size)]
                for (r in 0 until 5) for (c in 0 until 3) if (g[r][c] == '#')
                    fill(xg + c * stroke, yRow + r * stroke, xg + (c + 1) * stroke, yRow + (r + 1) * stroke) { _, _ -> 45f }
                xg += 4 * stroke
            }
            yRow += cap * 1.6
        }
        // Thin bars below the text.
        var bx = w * 0.32
        for (width in doubleArrayOf(1.0, 1.5, 2.0)) {
            repeat(6) { fill(bx, h * 0.68, bx + width, h * 0.80) { _, _ -> 35f }; bx += 2 * width }
            bx += 5
        }
    }

    private fun fill(x0: Double, y0: Double, x1: Double, y1: Double, f: (Double, Double) -> Float) {
        val c0 = max(0, ((x0 + margin) * S).roundToInt()); val c1 = min(cw, ((x1 + margin) * S).roundToInt())
        val r0 = max(0, ((y0 + margin) * S).roundToInt()); val r1 = min(chh, ((y1 + margin) * S).roundToInt())
        for (cy in r0 until r1) for (cx in c0 until c1) canvas[cy * cw + cx] = f((cx + 0.5) / S - margin, (cy + 0.5) / S - margin)
    }

    /** The scene moved by (dx, dy) picture px, area-sampled at [k] samples per picture px over [ow]×[oh] (k divides [S]). */
    private fun sample(dx: Double, dy: Double, k: Int): Plane {
        val ow = w * k; val oh = h * k
        val sx = ((dx + margin) * S).roundToInt(); val sy = ((dy + margin) * S).roundToInt()
        val f = S / k
        val out = Plane(ow, oh)
        for (v in 0 until oh) for (u in 0 until ow) {
            var s = 0f
            val cx0 = sx + u * f; val cy0 = sy + v * f
            for (b in 0 until f) { val row = (cy0 + b).coerceIn(0, chh - 1) * cw; for (a in 0 until f) s += canvas[row + (cx0 + a).coerceIn(0, cw - 1)] }
            out.v[v * ow + u] = s / (f * f)
        }
        return out
    }

    /** One camera frame at 1× (picture px), before any codec: lens blur σ [lens] px, noise σ [noise]. */
    fun frame(dx: Double, dy: Double, lens: Double, noise: Double, seed: Long): Plane {
        val fine = sample(dx, dy, 4)
        val blurred = if (lens > 0) Sr.gauss(fine, lens * 4) else fine
        val out = Plane(w, h)
        val rnd = Random(seed)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (b in 0 until 4) for (a in 0 until 4) s += blurred.v[(4 * y + b) * fine.w + 4 * x + a]
            out.v[y * w + x] = (s / 16f + noise * rnd.nextGaussian()).toFloat().coerceIn(0f, 255f).roundToInt().toFloat()
        }
        return out
    }

    /** The truth on the [k]× grid: no blur, no noise. */
    fun truth(dx: Double, dy: Double, k: Int = 2): Plane = sample(dx, dy, k)

    companion object {
        const val S = 8
        val GLYPHS = listOf(
            listOf("###", "#.#", "#.#", "#.#", "###"), listOf(".#.", "##.", ".#.", ".#.", "###"), listOf("###", "..#", "###", "#..", "###"),
            listOf("###", "..#", "###", "..#", "###"), listOf("#.#", "#.#", "###", "..#", "..#"), listOf("###", "#..", "###", "..#", "###"),
            listOf("###", "#..", "###", "#.#", "###"), listOf("###", "..#", ".#.", ".#.", ".#."), listOf("###", "#.#", "###", "#.#", "###"),
            listOf("#.#", "#.#", "###", "#.#", "#.#"), listOf("##.", "#.#", "##.", "#.#", "##."), listOf("###", "#..", "#..", "#..", "###"),
            listOf("#..", "#..", "#..", "#..", "###"), listOf("###", "#..", "##.", "#..", "#.."),
        ).map { rows -> rows.map { it.toCharArray() } }

        /** Head motion: a random walk of σ [step] px per frame, as live view sees it. */
        fun walk(n: Int, step: Double, seed: Long): List<DoubleArray> {
            val r = Random(seed)
            var x = 0.0; var y = 0.0
            return List(n) { if (it > 0) { x += step * r.nextGaussian(); y += step * r.nextGaussian() }; doubleArrayOf(x, y) }
        }
    }
}

/** An H.264-like codec on luma planes (see [SharpScene]). */
object H264ish {
    private val C = Array(4) { k -> DoubleArray(4) { n -> cos(PI * (n + 0.5) * k / 4) * (if (k == 0) sqrt(0.25) else sqrt(0.5)) } }

    private fun code(blk: DoubleArray, q: Double, intra: Boolean): Pair<DoubleArray, Boolean> {
        val co = DoubleArray(16)
        for (v in 0 until 4) for (u in 0 until 4) {
            var s = 0.0
            for (y in 0 until 4) for (x in 0 until 4) s += C[u][x] * C[v][y] * blk[y * 4 + x]
            co[v * 4 + u] = s
        }
        val f = if (intra) 1.0 / 3 else 1.0 / 6
        var any = false
        for (i in 0 until 16) {
            val lv = floor(abs(co[i]) / q + f)
            if (lv != 0.0) any = true
            co[i] = Math.copySign(lv * q, co[i])
        }
        val out = DoubleArray(16)
        if (!any) return out to false
        for (y in 0 until 4) for (x in 0 until 4) {
            var s = 0.0
            for (v in 0 until 4) for (u in 0 until 4) s += C[u][x] * C[v][y] * co[v * 4 + u]
            out[y * 4 + x] = s
        }
        return out to true
    }

    /** Encodes and decodes [frames] (luma, same size, a multiple of 16) with quantiser step [q]; I-frame every [gop]. */
    fun run(frames: List<Plane>, q: Double, gop: Int = 30): List<Plane> {
        val out = ArrayList<Plane>()
        var prev: Plane? = null
        for ((t, f) in frames.withIndex()) {
            val w = f.w; val h = f.h
            val rec = Plane(w, h)
            val intra = prev == null || t % gop == 0
            for (my in 0 until h / 16) for (mx in 0 until w / 16) {
                // Motion search (±2 px, whole pixels) on the previous reconstruction.
                var bdx = 0; var bdy = 0
                if (!intra) {
                    var best = Double.MAX_VALUE
                    for (sy in -2..2) for (sx in -2..2) {
                        var sad = 0.0
                        for (y in 0 until 16) for (x in 0 until 16) sad += abs(f.v[(my * 16 + y) * w + mx * 16 + x] - prev!!.at(mx * 16 + x + sx, my * 16 + y + sy))
                        if (sad < best - 1e-9 || (sad <= best + 1e-9 && abs(sx) + abs(sy) < abs(bdx) + abs(bdy))) { best = sad; bdx = sx; bdy = sy }
                    }
                }
                // Half-pixel refinement around the best whole-pixel match (bilinear prediction), as H.264 does.
                var hx = bdx.toDouble(); var hy = bdy.toDouble()
                if (!intra) {
                    var best = Double.MAX_VALUE
                    for (sy in -1..1) for (sx in -1..1) {
                        val cx = bdx + 0.5 * sx; val cy = bdy + 0.5 * sy
                        var sad = 0.0
                        for (y in 0 until 16) for (x in 0 until 16) sad += abs(f.v[(my * 16 + y) * w + mx * 16 + x] - prev!!.bilinear(mx * 16 + x + cx, my * 16 + y + cy))
                        if (sad < best - 1e-9 || (sad <= best + 1e-9 && sx == 0 && sy == 0)) { best = sad; hx = cx; hy = cy }
                    }
                }
                for (by in 0 until 4) for (bx in 0 until 4) {
                    val x0 = mx * 16 + bx * 4; val y0 = my * 16 + by * 4
                    val pred = DoubleArray(16) { i -> if (intra) 128.0 else prev!!.bilinear(x0 + i % 4 + hx, y0 + i / 4 + hy).toDouble() }
                    val res = DoubleArray(16) { i -> f.v[(y0 + i / 4) * w + x0 + i % 4] - pred[i] }
                    val (r, _) = code(res, q, intra)
                    for (i in 0 until 16) rec.v[(y0 + i / 4) * w + x0 + i % 4] = (pred[i] + r[i]).coerceIn(0.0, 255.0).toFloat()
                }
            }
            deblock(rec, q)
            for (i in rec.v.indices) rec.v[i] = rec.v[i].roundToInt().toFloat()
            out += rec
            prev = rec
        }
        return out
    }

    /** In-loop deblocking on the 4×4 grid: smooths small steps (under ~q/2) across block edges. */
    private fun deblock(p: Plane, q: Double) {
        val alpha = (0.6 * q).toFloat(); val tc = (0.25 * q).toFloat()
        val w = p.w
        for (y in 0 until p.h) for (x in 4 until w step 4) {
            val i = y * w + x
            val a = p.v[i - 1]; val b = p.v[i]
            if (abs(a - b) < alpha) { val d = ((b - a) / 4f).coerceIn(-tc, tc); p.v[i - 1] = a + d; p.v[i] = b - d }
        }
        for (y in 4 until p.h step 4) for (x in 0 until w) {
            val i = y * w + x
            val a = p.v[i - w]; val b = p.v[i]
            if (abs(a - b) < alpha) { val d = ((b - a) / 4f).coerceIn(-tc, tc); p.v[i - w] = a + d; p.v[i] = b - d }
        }
    }
}

/** Picture quality numbers: PSNR, SSIM and slanted-edge MTF50. */
object Metrics {
    fun psnr(a: Plane, b: Plane, border: Int = 8): Double = Sr.psnr(a, b, border)

    /** Mean SSIM (Gaussian window σ 1.5) over the picture less [border]. */
    fun ssim(a: Plane, b: Plane, border: Int = 8): Double {
        val n = a.v.size
        val c1 = (0.01 * 255).let { it * it }; val c2 = (0.03 * 255).let { it * it }
        val ma = Sr.gauss(a, 1.5); val mb = Sr.gauss(b, 1.5)
        val aa = Sr.gauss(Plane(a.w, a.h, FloatArray(n) { a.v[it] * a.v[it] }), 1.5)
        val bb = Sr.gauss(Plane(a.w, a.h, FloatArray(n) { b.v[it] * b.v[it] }), 1.5)
        val ab = Sr.gauss(Plane(a.w, a.h, FloatArray(n) { a.v[it] * b.v[it] }), 1.5)
        var s = 0.0; var cnt = 0
        for (y in border until a.h - border) for (x in border until a.w - border) {
            val i = y * a.w + x
            val mx = ma.v[i].toDouble(); val my = mb.v[i].toDouble()
            val vx = aa.v[i] - mx * mx; val vy = bb.v[i] - my * my; val cxy = ab.v[i] - mx * my
            s += ((2 * mx * my + c1) * (2 * cxy + c2)) / ((mx * mx + my * my + c1) * (vx + vy + c2)); cnt++
        }
        return s / cnt
    }

    /**
     * MTF50 of a near-vertical edge inside [box] (x0, y0, x1, y1 on [p]'s grid), in cycles per pixel of a grid
     * [perPx] times coarser (2 for a 2× picture read in picture px). ISO 12233-style: per-row centroids, a fitted line,
     * a 4× binned edge profile, its derivative under a Hamming window, a DFT.
     */
    fun mtf50(p: Plane, box: IntArray, perPx: Double = 1.0): Double {
        val (x0, y0, x1, y1) = box.toList()
        val ys = ArrayList<Double>(); val cs = ArrayList<Double>()
        for (y in y0 until y1) {
            var s = 0.0; var sw = 0.0
            for (x in x0 + 1 until x1 - 1) { val d = abs(p[x + 1, y] - p[x - 1, y]).toDouble(); s += d * x; sw += d }
            if (sw > 0) { ys += y.toDouble(); cs += s / sw }
        }
        if (ys.size < 4) return 0.0
        val my = ys.average(); val mc = cs.average()
        var num = 0.0; var den = 0.0
        for (i in ys.indices) { num += (ys[i] - my) * (cs[i] - mc); den += (ys[i] - my) * (ys[i] - my) }
        val slope = if (den > 0) num / den else 0.0
        val nb = (x1 - x0) * 4 + 8
        val sum = DoubleArray(nb); val cnt = IntArray(nb)
        for (y in y0 until y1) for (x in x0 until x1) {
            val d = x - (mc + slope * (y - my))
            val b = floor(d * 4).toInt() + nb / 2
            if (b in 0 until nb) { sum[b] += p[x, y].toDouble(); cnt[b]++ }
        }
        val esf = DoubleArray(nb)
        for (b in 0 until nb) esf[b] = if (cnt[b] > 0) sum[b] / cnt[b] else Double.NaN
        // Fill empty bins from their neighbours.
        for (b in 0 until nb) if (esf[b].isNaN()) {
            var l = b - 1; while (l >= 0 && esf[l].isNaN()) l--
            var r = b + 1; while (r < nb && esf[r].isNaN()) r++
            esf[b] = when { l >= 0 && r < nb -> (esf[l] + esf[r]) / 2; l >= 0 -> esf[l]; r < nb -> esf[r]; else -> 0.0 }
        }
        val lsf = DoubleArray(nb) { b -> if (b == 0 || b == nb - 1) 0.0 else (esf[b + 1] - esf[b - 1]) / 2 }
        // Centre the window on the LSF peak.
        val peak = lsf.indices.maxByOrNull { abs(lsf[it]) }!!
        val wl = nb
        val win = DoubleArray(nb) { b -> val t = (b - peak).toDouble() / wl; if (abs(t) > 0.5) 0.0 else 0.54 + 0.46 * cos(2 * PI * t) }
        val l2 = DoubleArray(nb) { lsf[it] * win[it] }
        fun mag(f: Double): Double { var re = 0.0; var im = 0.0; for (b in 0 until nb) { re += l2[b] * cos(2 * PI * f * b); im -= l2[b] * sin(2 * PI * f * b) }; return sqrt(re * re + im * im) }
        val dc = mag(0.0)
        if (dc <= 0) return 0.0
        // f in cycles per bin; a bin is 1/4 px of p.
        var prev = 1.0; var prevF = 0.0
        var f = 0.0
        while (f < 0.5) {
            f += 0.0025
            val m = mag(f) / dc
            if (m < 0.5) {
                val ff = prevF + (f - prevF) * (prev - 0.5) / (prev - m)
                return ff * 4 * perPx
            }
            prev = m; prevF = f
        }
        return 2.0 * perPx
    }

    /** Standard deviation of [p] over a box. */
    fun std(p: Plane, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        var s = 0.0; var s2 = 0.0; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { val v = p[x, y].toDouble(); s += v; s2 += v * v; n++ }
        val m = s / n
        return sqrt(max(0.0, s2 / n - m * m))
    }

    fun line(name: String, p: Plane, truth: Plane, edge: IntArray, perPx: Double): String =
        "%-34s PSNR %.2f dB  SSIM %.3f  MTF50 %.3f".format(java.util.Locale.US, name, psnr(p, truth), ssim(p, truth), mtf50(p, edge, perPx))

    @Suppress("unused") private fun gaussian(x: Double, s: Double) = exp(-x * x / (2 * s * s))
}
