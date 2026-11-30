package com.zdycomp.p3companion

import android.media.session.PlaybackState
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2.3: every glasses gesture reaches the app while it's on screen, a test runs or a glasses feature runs. */
class MediaKeys423Test {

    // ---------------- key → gesture ----------------

    @Test fun keyCodesMatchAndroid() {
        assertEquals(KeyEvent.KEYCODE_HEADSETHOOK, MediaKeys.HEADSETHOOK)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, MediaKeys.PLAY_PAUSE)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, MediaKeys.PLAY)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, MediaKeys.PAUSE)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, MediaKeys.NEXT)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, MediaKeys.PREVIOUS)
        assertEquals(KeyEvent.KEYCODE_VOICE_ASSIST, MediaKeys.VOICE_ASSIST)
        assertEquals(KeyEvent.KEYCODE_ASSIST, MediaKeys.ASSIST)
    }

    @Test fun everyKeyCodeIsAGesture() {
        // Play, pause, play/pause and the headset hook are the tap (a tap, a hold and both swipes).
        listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)
            .forEach { assertEquals("key $it", Gesture.MEDIA_PLAY_PAUSE, MediaKeys.gestureOf(it)) }
        // Next and previous are both the double tap (the glasses pick one by the reported playback state).
        assertEquals(Gesture.MEDIA_NEXT, MediaKeys.gestureOf(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(Gesture.MEDIA_NEXT, MediaKeys.gestureOf(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(Gesture.VOICE_KEY, MediaKeys.gestureOf(KeyEvent.KEYCODE_VOICE_ASSIST))
        assertEquals(Gesture.VOICE_KEY, MediaKeys.gestureOf(KeyEvent.KEYCODE_ASSIST))
        assertNull(MediaKeys.gestureOf(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(MediaKeys.gestureOf(KeyEvent.KEYCODE_MEDIA_STOP))
        // The double-tap row in Settings is the one both arrive as.
        assertEquals(Gesture.MEDIA_NEXT, GlassesInputs.ROWS.first { it.title == "Double tap" }.gesture)
        assertEquals(Gesture.MEDIA_NEXT, MediaKeys.forGlasses(Gesture.MEDIA_PREVIOUS))
        Gesture.values().filter { it != Gesture.MEDIA_PREVIOUS }.forEach { assertEquals(it, MediaKeys.forGlasses(it)) }
    }

    @Test fun sessionCallbacksAreKeysToo() {
        assertEquals(MediaKeys.Kind.PLAY_PAUSE, MediaKeys.callbackKind(MediaKeys.CB_PLAY))
        assertEquals(MediaKeys.Kind.PLAY_PAUSE, MediaKeys.callbackKind(MediaKeys.CB_PAUSE))
        assertEquals(MediaKeys.Kind.PLAY_PAUSE, MediaKeys.callbackKind(MediaKeys.CB_STOP))
        assertEquals(MediaKeys.Kind.NEXT, MediaKeys.callbackKind(MediaKeys.CB_NEXT))
        assertEquals(MediaKeys.Kind.PREVIOUS, MediaKeys.callbackKind(MediaKeys.CB_PREVIOUS))
        assertNull(MediaKeys.callbackKind("onSeekTo"))
    }

    /** Rick's 4.2.2 glasses: a tap as PLAY, the next as PAUSE, a double tap as PREVIOUS. Every one is a gesture now. */
    @Test fun alternatingPlayAndPauseAreEachATap() {
        val m = MediaKeyMapper(waitForDouble = false)
        val out = ArrayList<Gesture>()
        var t = 1_000L
        for (code in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)) {
            val k = MediaKeys.kindOf(code)!!
            out += m.down(k, t).map { MediaKeys.forGlasses(it) }
            out += m.up(k, t + 150).map { MediaKeys.forGlasses(it) }
            t += 3_000
        }
        assertEquals(List(5) { Gesture.MEDIA_PLAY_PAUSE }, out)
        // A double tap as previous, or as next: the double tap.
        assertEquals(listOf(Gesture.MEDIA_NEXT), m.down(MediaKeys.Kind.PREVIOUS, t).map { MediaKeys.forGlasses(it) })
        assertEquals(listOf(Gesture.MEDIA_NEXT), m.down(MediaKeys.Kind.NEXT, t + 3_000).map { MediaKeys.forGlasses(it) })
        // A session call is one full press.
        val c = MediaKeyMapper(waitForDouble = false)
        val k = MediaKeys.callbackKind(MediaKeys.CB_PLAY)!!
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), c.down(k, 5_000) + c.up(k, 5_000))
    }

    // ---------------- who holds the keys ----------------

    private fun mode(control: TapsControl = TapsControl.APP, pinned: Boolean = false, foreground: Boolean = false, feature: Boolean = false,
                     connected: Boolean = true, voiceChat: Boolean = false, music: Boolean = false, always: Boolean = false, background: Boolean = false) =
        MediaKeys.keyMode(control, pinned, foreground, feature, connected, voiceChat, music, always, background)

    @Test fun ownershipTable() {
        val own = MediaKeys.KeyMode.OWN; val hold = MediaKeys.KeyMode.HOLD; val off = MediaKeys.KeyMode.RELEASE
        // On screen with the glasses connected: owned, even while another app plays music.
        assertEquals(own, mode(foreground = true))
        assertEquals(own, mode(foreground = true, music = true))
        // The Full glasses test: owned whatever else is true, "my music app" and no glasses included.
        assertEquals(own, mode(pinned = true))
        assertEquals(own, mode(pinned = true, control = TapsControl.MUSIC, connected = false, music = true))
        // A glasses feature running, off screen: owned.
        assertEquals(own, mode(feature = true))
        assertEquals(own, mode(feature = true, music = true))
        // Off screen and nothing running: the 4.2.2 hand-off (held only when the tap works there, no music playing).
        assertEquals(off, mode())
        assertEquals(hold, mode(background = true))
        assertEquals(off, mode(background = true, music = true))
        assertEquals(off, mode(background = true, connected = false))
        // "My music app": the music app has them, on screen and during features too.
        assertEquals(off, mode(control = TapsControl.MUSIC, foreground = true))
        assertEquals(off, mode(control = TapsControl.MUSIC, feature = true, voiceChat = true))
        assertEquals(off, mode(control = TapsControl.MUSIC, background = true, always = true))
        // No glasses: not owned on screen, unless voice chat (phone mic) or the "always" switch.
        assertEquals(off, mode(foreground = true, connected = false))
        assertEquals(own, mode(foreground = true, connected = false, voiceChat = true))
        assertEquals(own, mode(foreground = true, connected = false, always = true))
        assertEquals(off, mode(feature = true, connected = false))
    }

    @Test fun featuresThatOwnTheKeys() {
        assertFalse(KeyOwnership.featureRunning(false, false, false, false, false, false))
        for (i in 0 until 6) {
            val f = BooleanArray(6) { it == i }
            assertTrue("flag $i", KeyOwnership.featureRunning(f[0], f[1], f[2], f[3], f[4], f[5]))
        }
    }

    @Test fun stateIsPlayingAgainAfterEveryKey() {
        assertEquals(PlaybackState.STATE_PLAYING, MediaKeys.STATE_PLAYING)
        assertEquals(PlaybackState.STATE_PLAYING, MediaKeys.stateAfterKey(MediaKeys.KeyMode.OWN))
        assertEquals(PlaybackState.STATE_PLAYING, MediaKeys.stateAfterKey(MediaKeys.KeyMode.HOLD))
        assertNull(MediaKeys.stateAfterKey(MediaKeys.KeyMode.RELEASE))
        listOf(PlaybackState.ACTION_PLAY, PlaybackState.ACTION_PAUSE, PlaybackState.ACTION_PLAY_PAUSE, PlaybackState.ACTION_SKIP_TO_NEXT,
            PlaybackState.ACTION_SKIP_TO_PREVIOUS, PlaybackState.ACTION_STOP).forEach { assertTrue("action $it", MediaKeys.ACTIONS and it == it) }
    }

    @Test fun theAppsOwnLoopIsNotAnotherAppsMusic() {
        assertTrue(MediaKeys.isMusic(MediaKeys.USAGE_MEDIA, MediaKeys.CONTENT_TYPE_MUSIC))
        assertFalse(MediaKeys.otherMusic(1, ownLoop = true))
        assertTrue(MediaKeys.otherMusic(2, ownLoop = true))
        assertTrue(MediaKeys.otherMusic(1, ownLoop = false))
        assertFalse(MediaKeys.otherMusic(0, ownLoop = false))
        assertFalse(MediaKeys.otherMusic(0, ownLoop = true))
    }

    // ---------------- the Full glasses test ----------------

    @Test fun mediaKeyStepSaysWhatEachStepGot() {
        val byStep = linkedMapOf(
            FullStep.DOUBLE to listOf("KEYCODE_MEDIA_PREVIOUS"),
            FullStep.TAP to listOf("KEYCODE_MEDIA_PAUSE"),
            FullStep.LONG to emptyList(),
            FullStep.SWIPE_FWD to listOf("KEYCODE_MEDIA_PAUSE", "KEYCODE_MEDIA_PAUSE"),
        )
        assertEquals("Tap once: KEYCODE_MEDIA_PAUSE; Double tap: KEYCODE_MEDIA_PREVIOUS; Long press: none; Swipe forward: KEYCODE_MEDIA_PAUSE ×2",
            FullTest.keysByStep(byStep))
        val keys = (1..5).map { Capture("key", "KEYCODE_MEDIA_PAUSE", it * 5_000L) }
        val r = FullTest.mediaKeyVerdict(keys, byStep = byStep, held = "owned")
        assertEquals(FullTest.Status.PASS, r.status)
        assertTrue(r.text.startsWith("taps arrive as media keys (AVRCP): 5 key events for 5 taps (KEYCODE_MEDIA_PAUSE ×5)"))
        assertTrue(r.text.contains("; per step: Tap once: KEYCODE_MEDIA_PAUSE"))
        assertTrue(r.text.endsWith("; keys owned"))
        val miss = FullTest.mediaKeyVerdict(emptyList(), earlier = listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 0)), holding = true)
        assertEquals(FullTest.Status.FAIL, miss.status)
        assertTrue(miss.text.contains("the app held the session"))
    }

    @Test fun logLineCarriesTheTime() {
        assertEquals(" at 81234 ms (keys own)", MediaKeys.rawSuffix(81_234, MediaKeys.KeyMode.OWN.name))
    }

    @Test fun signInStorageReadWaitsLonger() {
        assertEquals(2_500L, SignInReads.STORAGE_TIMEOUT_MS)
    }
}
