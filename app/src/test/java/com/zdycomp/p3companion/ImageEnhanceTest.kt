package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** 4.0: the picture enhancement kernels on plain IntArray pixels (no java.awt or javax.imageio). */
class ImageEnhanceTest {

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun flat(w: Int, h: Int, c: Int) = IntArray(w * h) { c }

    @Test fun upscalesToTwiceAndThreeTimesTheSize() {
        val px = IntArray(640 * 480) { rgb(it % 256, (it / 640) % 256, 128) }
        val two = ImageEnhance.enhance(px, 640, 480, scale = 2)
        assertEquals(1280, two.w); assertEquals(960, two.h); assertEquals(1280 * 960, two.px.size)
        val small = IntArray(64 * 48) { rgb(100, 150, 200) }
        val three = ImageEnhance.enhance(small, 64, 48, scale = 3)
        assertEquals(192, three.w); assertEquals(144, three.h)
        assertEquals(ImageEnhance.label(1280, 960, 640, 480), "Enhanced 1280×960 from 640×480")
    }

    @Test fun lanczosWeightsSumToOneAndTheWindowIsRight() {
        assertEquals(1.0, ImageEnhance.lanczos3(0.0), 1e-12)
        assertEquals(0.0, ImageEnhance.lanczos3(3.0), 1e-12)
        assertEquals(0.0, ImageEnhance.lanczos3(1.0), 1e-9)
        assertTrue(ImageEnhance.lanczos3(1.5) < 0) // the negative lobe that makes it sharp
        val t = ImageEnhance.taps(640, 1280)
        for (o in 0 until 1280) {
            var sum = 0.0
            for (k in 0 until t.n) sum += t.weights[o * t.n + k]
            assertEquals("output $o", 1.0, sum, 1e-4)
        }
    }

    @Test fun aFlatPictureStaysExactlyFlatThroughEveryStage() {
        val c = rgb(90, 140, 210)
        val px = flat(37, 23, c)
        ImageEnhance.upscale(px, 37, 23, 74, 46).forEach { assertEquals(c, it) }
        // 4.6.0: the whole new chain (deblock, denoise, Lanczos, RL, halo clamp) keeps a flat grey flat.
        val g = rgb(128, 128, 128)
        ImageEnhance.enhance(flat(37, 23, g), 37, 23).px.forEach { assertEquals(128.0, r(it).toDouble(), 1.0); assertEquals(r(it), b(it)) }
        // Grey stays grey (tone moves contrast, and colour only where there is colour).
        val grey = rgb(128, 128, 128)
        assertEquals(grey, ImageEnhance.tone(intArrayOf(grey))[0])
    }

    @Test fun edgesRepeatOutwardsSoBordersDontDarken() {
        // Bright everywhere: the corners of the upscaled picture must be as bright as the middle.
        val px = flat(8, 6, rgb(250, 250, 250))
        val up = ImageEnhance.upscale(px, 8, 6, 24, 18)
        listOf(0, 23, 24 * 17, 24 * 18 - 1).forEach { assertEquals(rgb(250, 250, 250), up[it]) }
        // Tiny pictures work: 1×1 and 2×1.
        assertEquals(4, ImageEnhance.enhance(intArrayOf(rgb(1, 2, 3)), 1, 1).px.size)
        assertEquals(2 * 2 * 2, ImageEnhance.enhance(intArrayOf(rgb(0, 0, 0), rgb(255, 255, 255)), 2, 1).px.size)
    }

    @Test fun lanczosStaysInRangeOnAHardEdge() {
        val w = 20; val h = 4
        val px = IntArray(w * h) { if (it % w < 10) rgb(0, 0, 0) else rgb(255, 255, 255) }
        val up = ImageEnhance.upscale(px, w, h, 40, 8)
        up.forEach { assertTrue(r(it) in 0..255 && g(it) in 0..255) }
        // The step is still there, between the halves.
        assertTrue(r(up[2]) < 10)
        assertTrue(r(up[37]) > 245)
    }

    @Test fun deblurMakesAnEdgeCrisperWithoutHalos() {
        val w = 32; val h = 16
        // A soft edge from 60 to 190 around columns 13..17 (a blur of about 1.2 px, like the glasses' photos).
        val px = IntArray(w * h) { i ->
            val x = i % w
            val v = (60 + 130 / (1 + kotlin.math.exp(-(x - 15.5) / 0.75))).toInt()
            rgb(v, v, v)
        }
        val out = ImageEnhance.enhance(px, w, h)
        val row = 8 * 2 * w
        // On the 2× grid the edge is at 31-32: its 10-90 % rise gets shorter.
        fun rise(a: IntArray, rw: Int, r0: Int): Int {
            val lo = 60 + 13; val hi = 190 - 13
            val x10 = (0 until rw).first { r(a[r0 + it]) >= lo }; val x90 = (0 until rw).first { r(a[r0 + it]) >= hi }
            return x90 - x10
        }
        val plain = ImageEnhance.upscale(px, w, h, 2 * w, 2 * h)
        assertTrue("rise ${rise(out.px, 2 * w, row)} vs ${rise(plain, 2 * w, row)}", rise(out.px, 2 * w, row) < rise(plain, 2 * w, row))
        // No halo: nothing goes more than the clamp's 6 levels (plus the light tone) past the picture's range.
        out.px.forEach { assertTrue(r(it) in 50..200) }
    }

    @Test fun grainInFlatAreasGoesDownNotUp() {
        val rnd = Random(3)
        val w = 48; val h = 48
        val px = IntArray(w * h) { val v = 120 + rnd.nextInt(-6, 7); rgb(v, v, v) }
        val out = ImageEnhance.enhance(px, w, h)
        fun std(a: IntArray, aw: Int, x0: Int, y0: Int, x1: Int, y1: Int): Double {
            var s = 0.0; var s2 = 0.0; var n = 0
            for (y in y0 until y1) for (x in x0 until x1) { val v = r(a[y * aw + x]).toDouble(); s += v; s2 += v * v; n++ }
            val m = s / n; return kotlin.math.sqrt(s2 / n - m * m)
        }
        val before = std(px, w, 8, 8, 40, 40)
        val after = std(out.px, 2 * w, 16, 16, 80, 80)
        assertTrue("grain $before → $after", after < before)
    }

    @Test fun toneAddsALittleContrastAndColour() {
        val c = rgb(180, 120, 90)
        val t = ImageEnhance.tone(intArrayOf(c), contrast = 1.1f, saturation = 1.2f)[0]
        assertTrue(r(t) > r(c))
        assertTrue(b(t) < b(c))
        assertEquals(255, (t ushr 24) and 0xFF)
    }

    // ---------------- the JPEG comment that says it was enhanced ----------------

    @Test fun jpegCommentIsWrittenAfterSoiAndReadBack() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 1, 2,
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 8, 0x03, 0xC0.toByte(), 0x05, 0x00, 0x03, 1, 0x11, 0)
        val text = "Enhanced 1280×960 from 640×480 on the phone"
        val withNote = JpegCom.insert(jpeg, text)
        assertEquals(0xFF, withNote[2].toInt() and 0xFF)
        assertEquals(0xFE, withNote[3].toInt() and 0xFF)
        assertEquals(text, JpegCom.read(withNote))
        assertNull(JpegCom.read(jpeg))
        // The rest of the file is unchanged after the comment, so the frame header is still found.
        assertEquals(jpeg.size + 4 + (JpegCom.TAG + text).toByteArray(Charsets.UTF_8).size, withNote.size)
        val info = JpegInfo.parse(withNote)
        assertEquals(1280, info?.width)
        assertEquals(960, info?.height)
        // Not a JPEG: untouched.
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        assertTrue(JpegCom.insert(png, text).contentEquals(png))
    }
}
