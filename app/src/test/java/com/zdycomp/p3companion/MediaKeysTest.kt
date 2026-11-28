package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2: taps as media keys (PROTOCOL-RESEARCH §5): press classification, the hold policy and the defaults. */
class MediaKeysTest {
    private val pp = MediaKeys.Kind.PLAY_PAUSE

    @Test fun keyCodesMapToKinds() {
        assertEquals(pp, MediaKeys.kindOf(85))
        assertEquals(pp, MediaKeys.kindOf(79))
        assertEquals(pp, MediaKeys.kindOf(126))
        assertEquals(pp, MediaKeys.kindOf(127))
        assertEquals(MediaKeys.Kind.NEXT, MediaKeys.kindOf(87))
        assertEquals(MediaKeys.Kind.PREVIOUS, MediaKeys.kindOf(88))
        assertEquals(MediaKeys.Kind.VOICE, MediaKeys.kindOf(231))
        assertEquals(null, MediaKeys.kindOf(24))
    }

    @Test fun singlePressWaitsForASecondThenFires() {
        val m = MediaKeyMapper()
        assertEquals(emptyList<Gesture>(), m.down(pp, 0))
        assertEquals(emptyList<Gesture>(), m.up(pp, 120))
        assertTrue(m.waiting)
        assertEquals(emptyList<Gesture>(), m.poll(300))
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), m.poll(600))
        assertFalse(m.waiting)
    }

    @Test fun twoQuickPressesAreADoublePress() {
        val m = MediaKeyMapper()
        m.down(pp, 0); m.up(pp, 100)
        m.down(pp, 250)
        assertEquals(listOf(Gesture.MEDIA_DOUBLE), m.up(pp, 330))
        assertEquals(emptyList<Gesture>(), m.poll(2_000))
    }

    @Test fun heldPressIsLongWithAndWithoutTheLongPressFlag() {
        val m = MediaKeyMapper()
        m.down(pp, 0); m.up(pp, 100); m.poll(1_000) // first press teaches that ups arrive
        m.down(pp, 2_000)
        assertEquals(listOf(Gesture.MEDIA_LONG), m.down(pp, 2_700, repeat = 1))
        assertEquals(emptyList<Gesture>(), m.up(pp, 3_000))
        // Flag only, before the time.
        m.down(pp, 5_000)
        assertEquals(listOf(Gesture.MEDIA_LONG), m.down(pp, 5_100, repeat = 1, longPressFlag = true))
        // No repeats at all: judged on the up.
        m.down(pp, 8_000)
        assertEquals(listOf(Gesture.MEDIA_LONG), m.up(pp, 8_900))
        assertEquals(900L, m.lastHeldMs)
    }

    @Test fun headsetsThatSendOnlyDownsStillWork() {
        val m = MediaKeyMapper()
        assertEquals(emptyList<Gesture>(), m.down(pp, 0))
        assertEquals(listOf(Gesture.MEDIA_DOUBLE), m.down(pp, 300))
        m.down(pp, 2_000)
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), m.poll(2_500))
    }

    @Test fun nextPreviousAndVoiceFireAtOnceAndFlushAPendingPress() {
        val m = MediaKeyMapper()
        m.down(pp, 0); m.up(pp, 80)
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE, Gesture.MEDIA_NEXT), m.down(MediaKeys.Kind.NEXT, 200))
        assertEquals(listOf(Gesture.MEDIA_PREVIOUS), m.down(MediaKeys.Kind.PREVIOUS, 900))
        assertEquals(emptyList<Gesture>(), m.down(MediaKeys.Kind.PREVIOUS, 950, repeat = 1))
        assertEquals(listOf(Gesture.VOICE_KEY), m.down(MediaKeys.Kind.VOICE, 2_000))
        assertEquals(1_100L, m.lastGapMs)
    }

    @Test fun withoutADoublePressActionAPressFiresAtOnce() {
        val m = MediaKeyMapper(waitForDouble = false)
        // Before any up was seen the down decides; after that, the up (so a hold can still be long).
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), m.down(pp, 0))
        assertEquals(emptyList<Gesture>(), m.up(pp, 90))
        assertEquals(emptyList<Gesture>(), m.down(pp, 200))
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), m.up(pp, 260))
    }

    @Test fun holdPolicy() {
        // P3 Companion: held while connected, not while another app plays music, always in voice chat.
        assertTrue(MediaKeys.shouldHold(TapsControl.APP, glassesConnected = true, voiceChat = false, otherMusicPlaying = false, always = false))
        assertFalse(MediaKeys.shouldHold(TapsControl.APP, glassesConnected = false, voiceChat = false, otherMusicPlaying = false, always = false))
        assertFalse(MediaKeys.shouldHold(TapsControl.APP, glassesConnected = true, voiceChat = false, otherMusicPlaying = true, always = false))
        assertTrue(MediaKeys.shouldHold(TapsControl.APP, glassesConnected = true, voiceChat = true, otherMusicPlaying = true, always = false))
        // My music app: never, except during voice chat or with the old "always" switch.
        assertFalse(MediaKeys.shouldHold(TapsControl.MUSIC, glassesConnected = true, voiceChat = false, otherMusicPlaying = false, always = false))
        assertTrue(MediaKeys.shouldHold(TapsControl.MUSIC, glassesConnected = true, voiceChat = true, otherMusicPlaying = false, always = false))
        assertTrue(MediaKeys.shouldHold(TapsControl.MUSIC, glassesConnected = false, voiceChat = false, otherMusicPlaying = true, always = true))
    }

    @Test fun silentClipAndLogLine() {
        assertEquals(4_800, MediaKeys.silentPcm(300).size)
        assertTrue(MediaKeys.silentPcm(300).all { it.toInt() == 0 })
        assertEquals(800, MediaKeys.silentPcm(1, 16_000).size) // at least 50 ms
        val line = MediaKeys.logLine("KEYCODE_MEDIA_PLAY_PAUSE", 85, down = false, heldMs = 120, gapMs = -1, gestures = listOf(Gesture.MEDIA_DOUBLE))
        assertEquals("Key from the headset: KEYCODE_MEDIA_PLAY_PAUSE (85) up, held 120 ms → Media key: double press", line)
        assertTrue(MediaKeys.logLine("K", 87, down = true, heldMs = -1, gapMs = 830, gestures = emptyList()).endsWith("830 ms after the last key"))
    }

    @Test fun defaultsAreTalkPhotoAndLook() {
        val m = GestureMap.parse(null)
        assertEquals(HwAction.VOICE_TURN, m[Gesture.MEDIA_PLAY_PAUSE])
        assertEquals(HwAction.TAKE_PHOTO, m[Gesture.MEDIA_DOUBLE])
        assertEquals(HwAction.LOOK, m[Gesture.MEDIA_LONG])
        assertEquals(m, GestureMap.parse(GestureMap.format(m)))
        assertEquals(HwAction.REMEMBER, GestureMap.parse("MEDIA_LONG:REMEMBER")[Gesture.MEDIA_LONG])
        val p = Prefs(FakeSharedPreferences())
        assertEquals(TapsControl.APP, p.tapsControl)
        p.tapsControl = TapsControl.MUSIC
        assertEquals(TapsControl.MUSIC, p.tapsControl)
    }
}
