package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 4.2.2, the stability release: key ownership, the no-key defaults, the data rules, the guide and the phrases. */
class Stability422Test {

    private fun tempFile(name: String): File {
        val dir = File.createTempFile("p3mem", "dir")
        dir.delete(); dir.mkdirs()
        return File(dir, name)
    }

    // ---------------- media keys ----------------

    @Test fun keysOffScreenOnlyWhenTheTapWorksThere() {
        val app = TapsControl.APP
        // On screen: as before.
        assertTrue(MediaKeys.shouldHold(app, glassesConnected = true, voiceChat = false, otherMusicPlaying = false, always = false, foreground = true))
        // Off screen with a tap that needs the screen (talk): the music app gets the keys.
        assertFalse(MediaKeys.shouldHold(app, glassesConnected = true, voiceChat = false, otherMusicPlaying = false, always = false, foreground = false, worksInBackground = false))
        assertFalse(MediaKeys.shouldHold(app, glassesConnected = true, voiceChat = false, otherMusicPlaying = false, always = true, foreground = false, worksInBackground = false))
        // Off screen with a tap that takes a photo: kept, but never over another app's music.
        assertTrue(MediaKeys.shouldHold(app, glassesConnected = true, voiceChat = false, otherMusicPlaying = false, always = false, foreground = false, worksInBackground = true))
        assertFalse(MediaKeys.shouldHold(app, glassesConnected = true, voiceChat = false, otherMusicPlaying = true, always = false, foreground = false, worksInBackground = true))
        assertFalse(MediaKeys.shouldHold(app, glassesConnected = false, voiceChat = false, otherMusicPlaying = false, always = false, foreground = false, worksInBackground = true))
        // A pinned test holds them anyway; "My music app" never otherwise.
        assertTrue(MediaKeys.shouldHold(app, glassesConnected = false, voiceChat = false, otherMusicPlaying = true, always = false, pinned = true, foreground = false))
        assertFalse(MediaKeys.shouldHold(TapsControl.MUSIC, glassesConnected = true, voiceChat = true, otherMusicPlaying = false, always = true, foreground = true, worksInBackground = true))
    }

    @Test fun whichTapsWorkInTheBackground() {
        val defaults = GestureMap.parse(null)
        // The default tap talks: that needs the screen.
        assertFalse(KeyOwnership.tapWorksInBackground(defaults, hasKey = true))
        assertFalse(KeyOwnership.tapWorksInBackground(defaults, hasKey = false))
        val photo = defaults + (Gesture.MEDIA_PLAY_PAUSE to HwAction.TAKE_PHOTO)
        assertTrue(KeyOwnership.tapWorksInBackground(photo, hasKey = true))
        // "What am I looking at" without a key takes a photo, which works off screen; with a key it needs the screen.
        val look = defaults + (Gesture.MEDIA_PLAY_PAUSE to HwAction.LOOK)
        assertTrue(KeyOwnership.tapWorksInBackground(look, hasKey = false))
        assertFalse(KeyOwnership.tapWorksInBackground(look, hasKey = true))
        listOf(HwAction.FLASHLIGHT, HwAction.VOLUME_UP, HwAction.VOLUME_DOWN, HwAction.BURST_PHOTO).forEach { assertTrue(it.name, KeyOwnership.worksInBackground(it)) }
        listOf(HwAction.VOICE_TURN, HwAction.LIVE_VIEW, HwAction.VOICE_MEMO, HwAction.NOTHING).forEach { assertFalse(it.name, KeyOwnership.worksInBackground(it)) }
    }

    @Test fun onlyRealMusicCountsAsAnotherAppsMusic() {
        val music = 2 // CONTENT_TYPE_MUSIC
        assertTrue(MediaKeys.isMusic(MediaKeys.USAGE_MEDIA, music))
        assertTrue(MediaKeys.isMusic(MediaKeys.USAGE_GAME, 0))
        assertFalse(MediaKeys.isMusic(MediaKeys.USAGE_MEDIA, MediaKeys.CONTENT_TYPE_SPEECH))
        assertFalse(MediaKeys.isMusic(MediaKeys.USAGE_MEDIA, MediaKeys.CONTENT_TYPE_SONIFICATION))
        assertFalse(MediaKeys.isMusic(13, 0)) // USAGE_ASSISTANCE_SONIFICATION: the self-timer beep now
        assertFalse(MediaKeys.isMusic(5, music)) // USAGE_NOTIFICATION
        // The numbers match Android's.
        assertEquals(android.media.AudioAttributes.USAGE_MEDIA, MediaKeys.USAGE_MEDIA)
        assertEquals(android.media.AudioAttributes.USAGE_GAME, MediaKeys.USAGE_GAME)
        assertEquals(android.media.AudioAttributes.CONTENT_TYPE_SPEECH, MediaKeys.CONTENT_TYPE_SPEECH)
        assertEquals(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION, MediaKeys.CONTENT_TYPE_SONIFICATION)
    }

    // ---------------- no Gemini key ----------------

    @Test fun noKeyDefaultsStillDoSomething() {
        assertEquals(HwAction.TAKE_PHOTO, NoKey.action(HwAction.LOOK, hasKey = false))
        assertEquals(HwAction.LOOK, NoKey.action(HwAction.LOOK, hasKey = true))
        assertEquals(HwAction.VOICE_TURN, NoKey.action(HwAction.VOICE_TURN, hasKey = false))
        // The double tap's default (media "next") is LOOK: a photo without a key.
        assertEquals(HwAction.TAKE_PHOTO, NoKey.action(GestureMap.actionFor(GestureMap.parse(null), Gesture.MEDIA_NEXT), hasKey = false))
        assertEquals(NoKey.Tap.ASK, NoKey.tap(hasKey = true, recognizer = false, saidThisRun = true))
        assertEquals(NoKey.Tap.LISTEN_OFFLINE, NoKey.tap(hasKey = false, recognizer = true, saidThisRun = false))
        assertEquals(NoKey.Tap.SAY_ONCE, NoKey.tap(hasKey = false, recognizer = false, saidThisRun = false))
        assertEquals(NoKey.Tap.QUIET, NoKey.tap(hasKey = false, recognizer = false, saidThisRun = true))
        assertEquals("Add a Gemini key to talk to me.", NoKey.TALK)
        // The start-up prompt: once a run at most.
        assertFalse(KeyNudge.startDue(hasGeminiKey = false, shownThisRun = true, lastShownAt = 0, now = 1_000))
        assertNull(KeyNudge.spoken(spokenThisRun = true, voice = false))
    }

    @Test fun forgetAndRecallLeaveTheGlassesLastSeenPlaceAlone() {
        val st = MemoryStore(tempFile("memory.jsonl"))
        st.add(MemoryEntry("a", 1, MemoryKind.NOTE, "room 412"))
        st.putSingle(MemoryEntry("s1", 2, MemoryKind.GLASSES_SEEN, "the glasses disconnected"))
        st.putSingle(MemoryEntry("s2", 3, MemoryKind.GLASSES_SEEN, "the glasses disconnected"))
        // One last-seen entry, replaced at each drop.
        assertEquals(listOf("s2"), st.all().filter { it.kind == MemoryKind.GLASSES_SEEN }.map { it.id })
        // "Forget that": the newest entry the owner made, not the automatic one.
        assertEquals("a", MemoryRules.lastForgettable(st.all())?.id)
        assertTrue(MemoryRules.forgetQuestion(MemoryRules.lastForgettable(st.all())).contains("\"room 412\""))
        assertTrue(MemoryRules.forgetQuestion(MemoryRules.lastForgettable(st.all())).endsWith("Say yes or no."))
        assertNull(MemoryRules.lastForgettable(listOf(MemoryEntry("s", 1, MemoryKind.GLASSES_SEEN))))
        assertEquals(listOf("a"), MemoryRules.recallable(st.all()).map { it.id })
        // "Forget all" keeps it too.
        st.forgetAll()
        assertEquals(listOf("s2"), st.all().map { it.id })
    }

    @Test fun updatesGoToTheEntryAsItIsNow() {
        val st = MemoryStore(tempFile("memory.jsonl"))
        val e0 = st.add(MemoryEntry("p", 1, MemoryKind.PARKING, "parked here"))
        // The photo arrives first, then the address: neither undoes the other (4.2.1 updated a stale copy).
        st.modify(e0.id) { it.copy(photo = "content://photo/1") }
        st.modify(e0.id) { it.copy(place = "12 Main Street") }
        val e = st.all().single()
        assertEquals("content://photo/1", e.photo)
        assertEquals("12 Main Street", e.place)
        st.modify("gone") { it.copy(text = "x") }
        assertEquals(1, st.all().size)
    }

    @Test fun phraseRouting() {
        // 4.3.0: guides, the calendar and SOS were cut; these words go to the AI.
        assertNull(VoiceCommands.match("is that right"))
        assertNull(VoiceCommands.match("does this look right"))
        assertNull(VoiceCommands.match("SOS"))
        // "Forget that" waits for a spoken yes.
        assertEquals("mem.forget_last", VoiceCommands.match("forget it")?.id)
        assertTrue(VoiceCommands.rule("mem.forget_last")!!.needsConfirm)
        assertEquals("sys.yes", VoiceCommands.match("yes", CommandState(pendingConfirm = "mem.forget_last"))?.id)
    }

    // ---------------- the rest ----------------

    @Test fun fullTestPutsTheLanguageBack() {
        // Accepted write of another tag, read-back lost: still restored (4.2.1 left it changed).
        assertTrue(FullTest.mustRestoreLanguage(writeAccepted = true, target = "en", original = "zh", readBack = null))
        assertTrue(FullTest.mustRestoreLanguage(writeAccepted = false, target = "en", original = "zh", readBack = "en"))
        assertFalse(FullTest.mustRestoreLanguage(writeAccepted = true, target = "en", original = "en", readBack = "en"))
        assertFalse(FullTest.mustRestoreLanguage(writeAccepted = false, target = "en", original = "zh", readBack = null))
    }

    @Test fun clipRingKeepsItsLastKeyPicture() {
        data class U(val ms: Long, val entry: Boolean)
        // Only the first picture is a key picture, and the cap is reached long before the window: the key stays.
        val r = VideoClipRing<U>(30_000, { it.ms * 1_000_000 }, { it.entry }, maxItems = 100)
        for (i in 0 until 1_000) r.add(U(i * 10L, i == 0))
        assertEquals(100, r.size)
        val s = r.snapshot()
        assertTrue(s.first().entry)
        assertEquals(0L, s.first().ms)
        // Its length is that of the units after the key picture, not since the key picture.
        assertEquals(0, r.seconds())
        // A newer key picture inside the kept units takes over.
        for (i in 1_000 until 1_050) r.add(U(i * 10L, i == 1_000))
        assertEquals(10_000L, r.snapshot().first().ms)
        assertTrue(r.snapshot().size <= 100)
    }

    @Test fun everyInputCanBeChanged() {
        val shown = GlassesInputs.ROWS.mapNotNull { it.gesture } + GlassesInputs.MORE
        assertEquals(Gesture.values().toSet(), shown.toSet())
        assertEquals(shown.size, shown.toSet().size)
        assertTrue(Gesture.TAP in GlassesInputs.MORE)
        assertFalse(Gesture.MEDIA_NEXT in GlassesInputs.MORE)
    }

}
