package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2.1: what the 4.2.0 full glasses test on an E13C-5 showed, turned into defaults, filters and facts. */
class Glasses421Test {

    @Test fun defaultsMatchWhatTheGlassesSend() {
        val m = GestureMap.parse(null)
        assertEquals(HwAction.VOICE_TURN, m[Gesture.MEDIA_PLAY_PAUSE])   // tap, hold and both swipes
        assertEquals(HwAction.LOOK, m[Gesture.MEDIA_NEXT])               // double tap
        assertEquals(HwAction.REPEAT_LAST, m[Gesture.REAR_BUTTON])       // C101
        assertEquals(HwAction.BURST_PHOTO, m[Gesture.PHOTO_DOUBLE_PRESS])
        // Never a photo from a tap: the photo button takes its own.
        assertTrue(listOf(Gesture.MEDIA_PLAY_PAUSE, Gesture.MEDIA_NEXT, Gesture.REAR_BUTTON).none { m[it] == HwAction.TAKE_PHOTO })
        assertTrue("stop" in HwAction.REPEAT_LAST.label)
    }

    @Test fun settingsShowOnlyTheRealInputs() {
        assertEquals(listOf("Tap, hold or swipe", "Double tap", "Rear button", "Photo button, double press"), GlassesInputs.ROWS.map { it.title })
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE, Gesture.MEDIA_NEXT, Gesture.REAR_BUTTON, Gesture.PHOTO_DOUBLE_PRESS), GlassesInputs.ROWS.map { it.gesture })
        assertTrue(GlassesInputs.NOTE.contains("same play/pause signal"))
    }

    @Test fun migrationKeepsOwnChoicesOnly() {
        assertNull(GestureMap.migrate421(null))
        // A 4.2.0 table saved with every default: all move to 4.2.1's.
        val old = GestureMap.format(GestureMap.DEFAULTS_420)
        assertEquals(GestureMap.DEFAULTS, GestureMap.parse(GestureMap.migrate421(old)))
        // A changed gesture stays as chosen.
        val mine = GestureMap.DEFAULTS_420.toMutableMap().also { it[Gesture.MEDIA_NEXT] = HwAction.FLASHLIGHT; it[Gesture.REAR_BUTTON] = HwAction.VOLUME_UP }
        val after = GestureMap.parse(GestureMap.migrate421(GestureMap.format(mine)))
        assertEquals(HwAction.FLASHLIGHT, after[Gesture.MEDIA_NEXT])
        assertEquals(HwAction.VOLUME_UP, after[Gesture.REAR_BUTTON])
        assertEquals(HwAction.NOTHING, after[Gesture.MEDIA_DOUBLE])
        // Prefs runs it once.
        val sp = FakeSharedPreferences(mapOf("gesture_map" to old))
        val p = Prefs(sp)
        assertTrue(p.migrateGestures421())
        assertEquals(HwAction.LOOK, p.gestureMap[Gesture.MEDIA_NEXT])
        p.gestureMap = p.gestureMap.toMutableMap().also { it[Gesture.MEDIA_NEXT] = HwAction.TAKE_PHOTO }
        assertFalse(p.migrateGestures421())
        assertEquals(HwAction.TAKE_PHOTO, p.gestureMap[Gesture.MEDIA_NEXT])
    }

    @Test fun rearPressFiresOnlyTheRearAction() {
        // C101 first, then play/pause within a second: only the rear button.
        val f = RearButtonFilter()
        assertEquals(listOf(Gesture.REAR_BUTTON), f.rear(1_000))
        assertTrue(f.key(Gesture.MEDIA_PLAY_PAUSE, 1_400).isEmpty())
        assertTrue(f.poll(2_000).isEmpty())
        // Play/pause first, C101 inside the hold: the held tap is dropped.
        val g = RearButtonFilter()
        assertTrue(g.key(Gesture.MEDIA_PLAY_PAUSE, 5_000).isEmpty())
        assertTrue(g.waiting)
        assertEquals(listOf(Gesture.REAR_BUTTON), g.rear(5_200))
        assertTrue(g.poll(5_600).isEmpty())
        // A plain tap: fires after the hold.
        val t = RearButtonFilter()
        assertTrue(t.key(Gesture.MEDIA_PLAY_PAUSE, 0).isEmpty())
        assertTrue(t.poll(100).isEmpty())
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), t.poll(t.holdMs))
        // A tap well after a rear press counts again; "next" is never held.
        assertTrue(f.key(Gesture.MEDIA_PLAY_PAUSE, 3_000).isEmpty())
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), f.poll(3_000 + f.holdMs))
        assertEquals(listOf(Gesture.MEDIA_NEXT), f.key(Gesture.MEDIA_NEXT, 3_500))
        // With no rear action a tap runs at once (no wait), and a play/pause right after a C101 is still dropped.
        val n = RearButtonFilter(rearUsed = false)
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), n.key(Gesture.MEDIA_PLAY_PAUSE, 0))
        n.rear(10_000)
        assertTrue(n.key(Gesture.MEDIA_PLAY_PAUSE, 10_500).isEmpty())
    }

    @Test fun pinnedKeysStayHeld() {
        assertTrue(MediaKeys.shouldHold(TapsControl.MUSIC, glassesConnected = false, voiceChat = false, otherMusicPlaying = true, always = false, pinned = true))
        assertFalse(MediaKeys.shouldHold(TapsControl.MUSIC, glassesConnected = false, voiceChat = false, otherMusicPlaying = true, always = false))
    }

    @Test fun mediaKeyStepUsesTheGuidedKeys() {
        val earlier = listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 100, 124), Capture("key", "KEYCODE_MEDIA_NEXT", 9_000, 199))
        val r = FullTest.mediaKeyVerdict(emptyList(), earlier = earlier, holding = false)
        assertEquals(FullTest.Status.FAIL, r.status)
        assertTrue(r.text.contains("the guided steps caught 2"))
        assertTrue(r.text.contains("handed back"))
        // Keys in the step itself still pass, and nothing anywhere is still "nothing".
        assertEquals(FullTest.Status.PASS, FullTest.mediaKeyVerdict(listOf(Capture("key", "KEYCODE_MEDIA_PAUSE", 0, 120)), earlier = earlier).status)
        assertEquals(FullTest.Status.NONE, FullTest.mediaKeyVerdict(emptyList()).status)
    }

    @Test fun storageFrom5712() {
        val j = mapOf("total_memory" to 665338288L, "remain_memory" to 665338288L)
        val s = GlassesStorage.parse(j)!!
        assertEquals(635, s.totalMb)
        assertEquals("Glasses storage: 635 MB free of 635 MB", s.line)
        assertEquals("Glasses storage: 317 MB free of 635 MB", GlassesStorage.parse(mapOf("total_memory" to "665338288", "remain_memory" to 332669144))!!.line)
        assertNull(GlassesStorage.parse(mapOf("total_memory" to 10, "remain_memory" to 20)))
        assertNull(GlassesStorage.parse(mapOf("remain_memory" to 20)))
        assertNull(GlassesStorage.parse(null))
        assertEquals(635, GlassesStorage.parseText("{\"total_memory\":665338288,\"remain_memory\":\"665338288\"}")!!.freeMb)
    }

    @Test fun findIsUnsupportedOnTheE13C5() {
        assertEquals(setOf("5110", "5120"), ModelQuirks.unsupported("E13C-5"))
        assertEquals(setOf("5110", "5120"), ModelQuirks.unsupported(null))
        assertTrue(ModelQuirks.isE13C5("e13c5", null))
        assertTrue(ModelQuirks.unsupported("X9").isEmpty())
        // The safe list still sends them only in the opt-in test.
        assertFalse(SafeNodes.allowed("5110", SafeNodes.EXECUTE, optedIn = false))
        assertTrue(SafeNodes.allowed("5110", SafeNodes.EXECUTE, optedIn = true))
    }

    @Test fun signInAndMemoLines() {
        assertEquals("Sign-in read 2600 (raw, not understood yet): 00 08 00 12 00 3C 00 0C 00 0D 00",
            SignInReads.line("2600", "00 08 00 12 00 3C 00 0C 00 0D 00", null))
        assertEquals("Sign-in read 1017: no answer", SignInReads.line("1017", null, null))
        assertEquals("Sign-in read 1007: INVALID_URN", SignInReads.line("1007", "", "INVALID_URN"))
        assertEquals(listOf("1017", "2600"), SignInReads.NODES)
        assertTrue(SignInReads.NODES.all { SafeNodes.allowed(it, SafeNodes.READ) })
        val l = MemoState.line(1, 0L, 3_800)
        assertTrue(l.startsWith("5760 voice memo state 1 at "))
        assertTrue(l.endsWith(", 3.8 s after the mic stream started"))
        assertTrue(MemoState.line(null, 0L, null).endsWith("the app's mic stream was off"))
    }

    @Test fun keyNudge() {
        assertEquals("Add a free Gemini key in AI setup to use voice chat, the Gemini voice and the smart features.", KeyNudge.MESSAGE)
        assertTrue(KeyNudge.startDue(hasGeminiKey = false, shownThisRun = false, lastShownAt = 0, now = 1_000))
        assertFalse(KeyNudge.startDue(hasGeminiKey = true, shownThisRun = false, lastShownAt = 0, now = 1_000))
        assertFalse(KeyNudge.startDue(hasGeminiKey = false, shownThisRun = true, lastShownAt = 0, now = 1_000))
        assertFalse(KeyNudge.startDue(hasGeminiKey = false, shownThisRun = false, lastShownAt = 1_000, now = 2_000))
        assertTrue(KeyNudge.startDue(hasGeminiKey = false, shownThisRun = false, lastShownAt = 1_000, now = 1_000 + 21L * 3600 * 1000))
        assertEquals(KeyNudge.MESSAGE, KeyNudge.spoken(spokenThisRun = false, voice = false))
        assertEquals(KeyNudge.SHORT, KeyNudge.spoken(spokenThisRun = true, voice = true))
        assertNull(KeyNudge.spoken(spokenThisRun = true, voice = false))
        val steps = KeyNudge.stepsText()
        listOf("Google AI Studio", "Google account", "Get API key", "Create", "Copy", "paste", "Test key").forEach { assertTrue(it, steps.contains(it)) }
        assertTrue(steps.startsWith("1. "))
        listOf("photos", "live view", "flashlight", "burst sharpening", "parking", "reminders").forEach { assertTrue(it, KeyNudge.WORKS_WITHOUT.contains(it)) }
        assertTrue(KeyNudge.testLine("12 models", null).startsWith("Your Gemini key works"))
        assertEquals("The key didn't work: HTTP 400. Check that you copied the whole key.", KeyNudge.testLine(null, "Couldn't read the model list: HTTP 400"))
        // No key is built into the app.
        assertNull(Prefs(FakeSharedPreferences()).aiKey(AiProvider.GEMINI))
    }
}
