package com.zdycomp.p3companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.media.Image
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.util.concurrent.atomic.AtomicReference

/** 4.6.0: one decoded live picture in memory: luma at [w]×[h], chroma at [cw]×[ch] (4:2:0), BT.601. */
class YuvFrame(val w: Int, val h: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray, val cw: Int, val ch: Int, val full: Boolean) {
    fun copy() = YuvFrame(w, h, y.copyOf(), u.copyOf(), v.copyOf(), cw, ch, full)

    /** As ARGB (no processing), for the Sharp shot, snapshots and the AI. */
    fun argb(): IntArray {
        val f = FloatArray(w * h)
        Sharpen.toFloat(y, f, w * h)
        return IntArray(w * h).also { Sharpen.yuvToArgb(f, u, v, w, h, cw, ch, full, it) }
    }

    companion object {
        /** Copies a decoder [Image] (YUV_420_888: any strides, inside its crop). */
        fun of(img: Image, full: Boolean): YuvFrame {
            val crop = img.cropRect
            val w = crop.width(); val h = crop.height()
            val cw = (w + 1) / 2; val ch = (h + 1) / 2
            val planes = img.planes
            val y = ByteArray(w * h); val u = ByteArray(cw * ch); val v = ByteArray(cw * ch)
            fun copy(p: Image.Plane, out: ByteArray, ow: Int, oh: Int, x0: Int, y0: Int) {
                val b = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
                val base = b.position()
                if (ps == 1) {
                    for (r in 0 until oh) { b.position(base + (y0 + r) * rs + x0); b.get(out, r * ow, ow) }
                } else {
                    for (r in 0 until oh) { val row = base + (y0 + r) * rs + x0 * ps; for (c in 0 until ow) out[r * ow + c] = b.get(row + c * ps) }
                }
                b.position(base)
            }
            copy(planes[0], y, w, h, crop.left, crop.top)
            copy(planes[1], u, cw, ch, crop.left / 2, crop.top / 2)
            copy(planes[2], v, cw, ch, crop.left / 2, crop.top / 2)
            return YuvFrame(w, h, y, u, v, cw, ch, full)
        }
    }
}

/**
 * 4.6.0: the sharpened live view's work, on its own thread ("p3-live-sharp"): each decoded picture is edge-sharpened at
 * its own size ([LiveClear]), turned to ARGB and handed to the screen ([ClearLiveView]) through a triple buffer (the
 * newest wins; nothing tears). It also keeps the last [RING] pictures for the Sharp shot, so the screen never copies
 * pictures off the GPU. When it can't keep up (over [SLOW_MS] a picture on average for 3 s) it says so through
 * [onSlow] once, and the screen goes back to the plain picture.
 */
class LiveSharpener(private val onFrame: (IntArray, Int, Int) -> Unit, private val onSlow: (String) -> Unit) {
    private val thread = HandlerThread("p3-live-sharp").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val latest = AtomicReference<YuvFrame?>()
    @Volatile private var running = true
    private var clear: LiveClear? = null
    private var luma = FloatArray(0)
    private val lock = Any()
    private var back = IntArray(0); private var ready = IntArray(0); private var front = IntArray(0)
    private var fresh = false
    private var fw = 0; private var fh = 0
    @Volatile private var posted = false
    private val ring = ArrayDeque<YuvFrame>()

    /** Milliseconds a picture took, smoothed; the pictures done; whether it gave up. */
    @Volatile var avgMs = 0.0; private set
    @Volatile var done = 0L; private set
    @Volatile var slow = false; private set
    private var slowSince = 0L
    /** The newest picture as it came (for snapshots and the AI), or null. */
    @Volatile var last: YuvFrame? = null; private set

    /** Decoder thread: the newest picture; one still waiting is dropped. */
    fun offer(f: YuvFrame) {
        if (!running) return
        if (latest.getAndSet(f) == null) handler.post { work() }
    }

    private fun work() {
        val f = latest.getAndSet(null) ?: return
        if (!running) return
        val t0 = SystemClock.elapsedRealtimeNanos()
        val n = f.w * f.h
        var lc = clear
        if (lc == null || lc.w != f.w || lc.h != f.h) { lc = LiveClear(f.w, f.h); clear = lc; luma = FloatArray(n) }
        Sharpen.toFloat(f.y, luma, n)
        lc.process(luma)
        synchronized(lock) { if (back.size != n) { back = IntArray(n); ready = IntArray(n); front = IntArray(n) } }
        Sharpen.yuvToArgb(lc.shown, f.u, f.v, f.w, f.h, f.cw, f.ch, f.full, back)
        synchronized(lock) { val t = ready; ready = back; back = t; fresh = true; fw = f.w; fh = f.h }
        if (!posted) { posted = true; main.post { show() } }
        last = f
        synchronized(ring) { ring.addLast(f); while (ring.size > RING) ring.removeFirst() }
        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        avgMs = if (done == 0L) ms else avgMs * 0.95 + ms * 0.05
        done++
        // Can't keep up: 3 s in a row over the budget (after the first second's warm-up).
        val now = SystemClock.elapsedRealtime()
        if (done > 30 && avgMs > SLOW_MS) {
            if (slowSince == 0L) slowSince = now
            else if (now - slowSince > 3_000 && !slow) {
                slow = true
                val why = String.format(java.util.Locale.US, "sharpening took %.0f ms a picture (it needs under %.0f)", avgMs, SLOW_MS)
                main.post { onSlow(why) }
            }
        } else slowSince = 0L
    }

    private fun show() {
        posted = false
        if (!running) return
        val px: IntArray; val w: Int; val h: Int
        synchronized(lock) {
            if (!fresh) return
            val t = front; front = ready; ready = t; fresh = false
            px = front; w = fw; h = fh
        }
        onFrame(px, w, h)
    }

    /** The last [n] pictures, oldest first (for the Sharp shot). */
    fun lastFrames(n: Int): List<YuvFrame> = synchronized(ring) { ring.toList().takeLast(n) }

    val held: Int get() = synchronized(ring) { ring.size }

    fun stop() {
        running = false
        latest.set(null)
        synchronized(ring) { ring.clear() }
        thread.quitSafely()
    }

    companion object {
        /** Pictures kept for the Sharp shot (its largest choice). */
        const val RING = 16
        /** A picture has 33 ms at 30 fps; past this the screen would fall behind. */
        const val SLOW_MS = 28.0
    }
}

/**
 * 4.6.0: draws the sharpened live picture at its own size and lets the GPU enlarge it with the bicubic shader
 * ([LiveClear.BICUBIC_AGSL], Android 13 and up; below that, the plain filtered stretch). [transform] maps picture
 * pixels to the view (fit or fill, rotation, zoom, pan), as the TextureView's matrix does.
 */
class ClearLiveView(ctx: Context) : View(ctx) {
    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var shaderOk = Build.VERSION.SDK_INT >= 33
    val transform = Matrix()
    /** Pictures drawn (the Device check's count). */
    @Volatile var drawn = 0L; private set
    /** Whether the bicubic shader draws (else the plain stretch), and why not when it failed. */
    var bicubic = false; private set
    var onShaderFailed: ((String) -> Unit)? = null

    /** Main thread: the newest picture. */
    fun setFrame(px: IntArray, w: Int, h: Int) {
        var b = bitmap
        if (b == null || b.width != w || b.height != h) {
            b?.recycle()
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap = b
            makeShader(b)
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
        invalidate()
    }

    private fun makeShader(b: Bitmap) {
        paint.shader = null
        bicubic = false
        if (!shaderOk || Build.VERSION.SDK_INT < 33) return
        try {
            val rs = android.graphics.RuntimeShader(LiveClear.BICUBIC_AGSL)
            val bs = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            bs.filterMode = BitmapShader.FILTER_MODE_NEAREST
            rs.setInputShader("image", bs)
            rs.setFloatUniform("size", b.width.toFloat(), b.height.toFloat())
            paint.shader = rs
            bicubic = true
        } catch (e: Throwable) {
            shaderOk = false
            onShaderFailed?.invoke("${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        }
    }

    val pictureSize: Pair<Int, Int>? get() = bitmap?.let { it.width to it.height }

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        canvas.save()
        canvas.concat(transform)
        if (bicubic) canvas.drawRect(0f, 0f, b.width.toFloat(), b.height.toFloat(), paint)
        else canvas.drawBitmap(b, 0f, 0f, paint)
        canvas.restore()
        drawn++
    }

    fun release() { bitmap?.recycle(); bitmap = null; paint.shader = null }
}
