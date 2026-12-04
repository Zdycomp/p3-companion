package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** 4.2: the notification reader's VIP filter (#5), sound alerts (#15) and the full glasses test's plan, safety and report. */
class AlertsAndFullTestTest {

    // 4.3.0: the notification reader and sound alerts were cut, with their tests.

    // ---- full glasses test ----

    @Test fun onlySafeNodesCanBeSent() {
        for (n in listOf("1017", "5712", "5770", "1007", "2600", "4110", "2410", "2420")) assertTrue(n, SafeNodes.allowed(n, SafeNodes.READ))
        // Never, even when "opted in": unbind/power off, dials, delete media, OTA, unknown media control, raw sensors.
        for (n in listOf("102E", "3100", "7400", "102A", "5610", "1030", "9000", "9001", "A000", "1004")) {
            for (act in 1..3) assertFalse("$n/$act", SafeNodes.allowed(n, act, optedIn = true))
        }
        assertFalse(SafeNodes.allowed("57B0", SafeNodes.EXECUTE, optedIn = true))
        assertFalse(SafeNodes.allowed("2420", SafeNodes.WRITE))
        assertTrue(SafeNodes.allowed("2420", SafeNodes.WRITE, optedIn = true))
        assertFalse(SafeNodes.allowed("5110", SafeNodes.EXECUTE))
        assertTrue(SafeNodes.allowed("5110", SafeNodes.EXECUTE, optedIn = true))
        assertTrue(SafeNodes.allowed("5120", SafeNodes.EXECUTE, optedIn = true))
        assertFalse(SafeNodes.allowed("1017", SafeNodes.WRITE, optedIn = true))
        assertFalse(SafeNodes.allowed("2B", SafeNodes.WRITE, optedIn = true))
        assertTrue(SafeNodes.languageWriteOk(listOf("en", "zh-cn"), "en"))
        assertFalse(SafeNodes.languageWriteOk(listOf("zh-cn"), "en"))
        assertTrue("5410" in SafeNodes.LISTEN && "5210" in SafeNodes.LISTEN && "C101" in SafeNodes.LISTEN && "C107" in SafeNodes.LISTEN)
        assertTrue(SafeNodes.LISTEN.none { SafeNodes.allowed(it, SafeNodes.WRITE, true) || SafeNodes.allowed(it, SafeNodes.EXECUTE, true) && it !in setOf("5110", "5120") })
    }

    @Test fun planOrderAndSkips() {
        val all = FullTestPlan.make(connected = true, hasGemini = true, language = true, find = true)
        assertEquals(FullStep.values().toList(), all.steps)
        assertTrue(all.skipped.isEmpty())
        // The guided taps come first, in the T1 order, then the media-key test, then the reads.
        assertEquals(listOf(FullStep.TAP, FullStep.DOUBLE, FullStep.LONG, FullStep.SWIPE_FWD, FullStep.SWIPE_BACK, FullStep.PHOTO_BUTTON, FullStep.REAR_BUTTON, FullStep.MEDIA_KEYS, FullStep.READS),
            all.steps.take(9))
        val plain = FullTestPlan.make(connected = true, hasGemini = false, language = false, find = false)
        assertFalse(FullStep.LANGUAGE in plain.steps || FullStep.FIND in plain.steps || FullStep.OGG in plain.steps)
        assertEquals("not chosen (opt-in)", plain.skipped[FullStep.FIND])
        assertEquals("needs a Gemini key (AI setup)", plain.skipped[FullStep.OGG])
        val off = FullTestPlan.make(connected = false, hasGemini = true, language = true, find = true)
        assertEquals(listOf(FullStep.CUSTOM_2B), off.steps)
        assertEquals("the glasses aren't connected", off.skipped[FullStep.TAP])
    }

    @Test fun stepResults() {
        val caps = listOf(Capture("key", "KEYCODE_MEDIA_PLAY_PAUSE", 1_200, 90), Capture("spp", "C107:01", 1_250))
        val r = FullTest.gestureLine(FullStep.TAP, caps, 1_000)
        assertEquals(FullTest.Status.PASS, r.status)
        assertEquals("media keys: KEYCODE_MEDIA_PLAY_PAUSE @200 ms (held 90 ms); link pushes: C107:01 @250 ms", r.text)
        assertEquals(FullTest.Status.NONE, FullTest.gestureLine(FullStep.REAR_BUTTON, emptyList(), 0).status)
        val keys = (1..5).map { Capture("key", "KEYCODE_MEDIA_PLAY_PAUSE", it * 5_000L, 100) }
        assertTrue(FullTest.mediaKeyVerdict(keys).text.startsWith("taps arrive as media keys (AVRCP): 5 key events for 5 taps (KEYCODE_MEDIA_PLAY_PAUSE ×5)"))
        assertEquals(FullTest.Status.INFO, FullTest.mediaKeyVerdict(listOf(Capture("spp", "C107:01", 0))).status)
        assertEquals(FullTest.Status.NONE, FullTest.mediaKeyVerdict(emptyList()).status)
        assertEquals("cmd 01 ×3 (asks for an answer; not answered: layout unknown), cmd 02 ×1 (no answer needed)", FullTest.customLine(mapOf(2 to 1, 1 to 3)).text)
        assertEquals(FullTest.Status.NONE, FullTest.customLine(emptyMap()).status)
        assertTrue(FullTest.echoLine(-60.0, -57.0).text.endsWith("little echo: barge-in by voice should work"))
        assertTrue(FullTest.echoLine(-60.0, -40.0).text.contains("+20.0 dB"))
        assertEquals("6.2 s, 5.8 s per photo; average 6.0 s", FullTest.burstLine(listOf(6_200, 5_800)).text)
        assertEquals(FullTest.Status.FAIL, FullTest.burstLine(emptyList()).status)
        assertEquals("1007: INVALID_URN", FullTest.readLine("1007", true, "INVALID_URN", "", null))
        assertEquals("5712: no answer (unknown)", FullTest.readLine("5712", false, null, null, null))
        assertEquals("1017: 00 00 00 01", FullTest.readLine("1017", true, null, "00 00 00 01", null))
    }

    @Test fun reportHasEveryStepAndHidesKeys() {
        val key = "AIzaSySECRETKEY0123456789"
        val results = listOf(FullTest.Result(FullStep.TAP, FullTest.Status.PASS, "media keys: x"), FullTest.Result(FullStep.READS, FullTest.Status.INFO, "1017: 00"))
        val text = FullTest.report("4.2.0", "NovaSight P3", "1.0.0", 0, results, mapOf(FullStep.FIND to "not chosen (opt-in)"),
            mapOf("C107" to 5), listOf("log line with $key inside"), listOf(key))
        assertTrue(text.startsWith("P3 Companion 4.2.0: full glasses test"))
        FullStep.values().forEach { assertTrue(it.title, text.contains("] ${it.title}: ")) }
        assertTrue(text.contains("[OK] Tap once: media keys: x"))
        assertTrue(text.contains("[SKIPPED] Find device: not chosen (opt-in)"))
        assertTrue(text.contains("[SKIPPED] Echo and barge-in: not reached"))
        assertTrue(text.contains("C107 ×5") && text.contains("5410 ×0"))
        assertTrue(text.contains("2B frames are never answered"))
        assertFalse(text.contains(key))
        assertTrue(text.contains(AiWire.maskKey(key)))
        assertNull(FullStep.values().firstOrNull { it.prompt.isBlank() })
    }
}
