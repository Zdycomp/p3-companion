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

    @Test fun noKeyLimitsAreSaidAtTheStart() {
        assertTrue(FeatureWire.docStartLine(hasGeminiKey = false).contains("Without a Gemini key"))
        assertFalse(FeatureWire.docStartLine(hasGeminiKey = true).contains("Gemini"))
        assertTrue(FeatureWire.docStartLine(hasGeminiKey = true).contains("rear button"))
        assertTrue(FeatureWire.meetingStartLine(hasGeminiKey = false).contains("play or share"))
        assertFalse(FeatureWire.meetingStartLine(hasGeminiKey = true).contains("Gemini"))
    }

    // ---------------- data safety ----------------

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

    @Test fun cancelTheLastReminderPicksTheOneSetLast() {
        val now = 1_000_000_000L
        val list = listOf(
            Reminder(1001, now + 3_600_000, "call Alex"),
            Reminder(1002, now + 600_000, "check the oven"),
            Reminder(1003, now + 7_200_000, "check-in", ReminderKind.CHECKIN),
            Reminder(1004, now + 120_000, "done one", done = true),
        )
        assertEquals(1002, Reminders.lastCreated(list, now)?.id)
        assertNull(Reminders.lastCreated(listOf(Reminder(1, now + 1_000, "check-in", ReminderKind.CHECKIN)), now))
        assertNull(Reminders.lastCreated(emptyList(), now))
    }

    // ---------------- guide and gestures ----------------

    @Test fun guideExpiresWhenIdle() {
        val t = 10_000_000L
        assertFalse(GuidePolicy.expired(t, t + 29 * 60_000))
        assertTrue(GuidePolicy.expired(t, t + 30 * 60_000))
        assertTrue(GuidePolicy.expired(t, t - 2 * 60_000)) // the clock went back
        val g = TaskGuide("Tie a tie", listOf(TaskGuide.Step("Drape it"), TaskGuide.Step("Cross it")))
        assertTrue(GuidePolicy.resumable(g))
        assertFalse(GuidePolicy.resumable(g.copy(index = 2)))
        assertFalse(GuidePolicy.resumable(null))
    }

    @Test fun featureTapsOnTheseGlasses() {
        fun d(a: HwAction, g: Gesture, sos: Boolean = false, tone: Boolean = false, doc: Boolean = false, guide: Boolean = false) =
            FeatureGestures.decide(a, g, sos, tone, doc, guide)
        // A double tap is media "next" on the E13C-5: it repeats the step.
        assertEquals(FeatureGestures.Use.GUIDE_REPEAT, d(HwAction.LOOK, Gesture.MEDIA_NEXT, guide = true))
        assertEquals(FeatureGestures.Use.GUIDE_NEXT, d(HwAction.VOICE_TURN, Gesture.MEDIA_PLAY_PAUSE, guide = true))
        assertEquals(FeatureGestures.Use.NONE, d(HwAction.LOOK, Gesture.MEDIA_NEXT))
        // The rear button or a hold ends a page scan; a tap adds a page.
        assertEquals(FeatureGestures.Use.DOC_DONE, d(HwAction.REPEAT_LAST, Gesture.REAR_BUTTON, doc = true))
        assertEquals(FeatureGestures.Use.DOC_DONE, d(HwAction.NOTHING, Gesture.MEDIA_LONG, doc = true))
        assertEquals(FeatureGestures.Use.DOC_PAGE, d(HwAction.VOICE_TURN, Gesture.MEDIA_PLAY_PAUSE, doc = true, guide = true))
        // An SOS countdown and the find tone come first.
        assertEquals(FeatureGestures.Use.CANCEL_SOS, d(HwAction.VOICE_TURN, Gesture.MEDIA_PLAY_PAUSE, sos = true, tone = true, doc = true))
        assertEquals(FeatureGestures.Use.STOP_FIND_TONE, d(HwAction.LOOK, Gesture.MEDIA_NEXT, tone = true))
        assertEquals(FeatureGestures.Use.NONE, d(HwAction.REPEAT_LAST, Gesture.REAR_BUTTON))
    }

    @Test fun phraseRouting() {
        val guide = CommandState(guideActive = true)
        assertEquals("guide.next", VoiceCommands.match("what's next", guide)?.id)
        assertEquals("cal.next", VoiceCommands.match("what's next")?.id)
        assertEquals("guide.check", VoiceCommands.match("is that right", guide)?.id)
        assertNull(VoiceCommands.match("is that right"))
        assertNull(VoiceCommands.match("does this look right"))
        // SOS only on "SOS" or "send SOS".
        assertEquals("sos.start", VoiceCommands.match("SOS")?.id)
        assertEquals("sos.start", VoiceCommands.match("send SOS")?.id)
        assertTrue(VoiceCommands.match("I need help")?.id != "sos.start")
        assertTrue(VoiceCommands.match("emergency")?.id != "sos.start")
        assertTrue(VoiceCommands.match("I need help with my homework")?.id != "sos.start")
        // "Forget that" waits for a spoken yes.
        assertEquals("mem.forget_last", VoiceCommands.match("forget it")?.id)
        assertTrue(VoiceCommands.rule("mem.forget_last")!!.needsConfirm)
        assertEquals("sys.yes", VoiceCommands.match("yes", CommandState(pendingConfirm = "mem.forget_last"))?.id)
        // A guide comes back only by voice.
        assertEquals("guide.resume", VoiceCommands.match("resume the guide")?.id)
        assertEquals("guide.resume", VoiceCommands.match("continue the guide")?.id)
        assertEquals("guide.next", VoiceCommands.match("continue", guide)?.id)
    }

    // ---------------- the rest ----------------

    @Test fun internalActionsNeedTheAppsOwnToken() {
        val internal = setOf("com.zdycomp.p3companion.action.SOS", "com.zdycomp.p3companion.action.MEETING_STOP")
        assertFalse(IntentGuard.allowed("com.zdycomp.p3companion.action.SOS", internal, null, "t0k"))
        assertFalse(IntentGuard.allowed("com.zdycomp.p3companion.action.SOS", internal, "guess", "t0k"))
        assertFalse(IntentGuard.allowed("com.zdycomp.p3companion.action.MEETING_STOP", internal, "", ""))
        assertTrue(IntentGuard.allowed("com.zdycomp.p3companion.action.SOS", internal, "t0k", "t0k"))
        assertTrue(IntentGuard.allowed("com.zdycomp.p3companion.action.PHOTO", internal, null, "t0k"))
    }

    @Test fun sosFromTheBackgroundSaysWhatHappened() {
        assertEquals("Your SOS text is ready. Press Send.", Sos.openedLine(onScreen = true, notified = false))
        assertTrue(Sos.openedLine(onScreen = false, notified = true).contains("notification"))
        assertTrue(Sos.openedLine(onScreen = false, notified = false).contains("notifications are off"))
    }

    @Test fun fullTestPutsTheLanguageBack() {
        // Accepted write of another tag, read-back lost: still restored (4.2.1 left it changed).
        assertTrue(FullTest.mustRestoreLanguage(writeAccepted = true, target = "en", original = "zh", readBack = null))
        assertTrue(FullTest.mustRestoreLanguage(writeAccepted = false, target = "en", original = "zh", readBack = "en"))
        assertFalse(FullTest.mustRestoreLanguage(writeAccepted = true, target = "en", original = "en", readBack = "en"))
        assertFalse(FullTest.mustRestoreLanguage(writeAccepted = false, target = "en", original = "zh", readBack = null))
    }

    @Test fun pageCheckAcceptsGoodPages() {
        assertNull(FeatureWire.framingHint("The whole page is visible and in focus."))
        assertNull(FeatureWire.framingHint("Yes"))
        assertNull(FeatureWire.framingHint("The entire page is visible; nothing is cut off."))
        assertNull(FeatureWire.framingHint("In focus, fully visible."))
        assertEquals("The page looks blurry. Hold still and try again.", FeatureWire.framingHint("Blurry"))
        assertEquals("The page looks blurry. Hold still and try again.", FeatureWire.framingHint("The text is out of focus."))
        assertEquals("The right edge is cut off. Move back a little.", FeatureWire.framingHint("right"))
        assertEquals("The bottom edge is cut off. Move back a little.", FeatureWire.framingHint("The bottom is cut off."))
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

    @Test fun signInReadsOncePerDevice() {
        assertTrue(SignInReads.due(emptySet(), "AA:BB"))
        assertFalse(SignInReads.due(setOf("AA:BB"), "AA:BB"))
        assertTrue(SignInReads.due(setOf("AA:BB"), "CC:DD"))
    }

    @Test fun everyInputCanBeChanged() {
        val shown = GlassesInputs.ROWS.mapNotNull { it.gesture } + GlassesInputs.MORE
        assertEquals(Gesture.values().toSet(), shown.toSet())
        assertEquals(shown.size, shown.toSet().size)
        assertTrue(Gesture.TAP in GlassesInputs.MORE)
        assertFalse(Gesture.MEDIA_NEXT in GlassesInputs.MORE)
    }

    @Test fun meetingPartsAreServedAndNothingElse() {
        assertTrue(ClipProvider.meetingOk(listOf("meetings", "meet-20261129-101500", "chunk-001.aac")))
        assertFalse(ClipProvider.meetingOk(listOf("meetings", "..", "chunk-001.aac")))
        assertFalse(ClipProvider.meetingOk(listOf("meetings", "meet-20261129-101500", "summary.txt")))
        assertFalse(ClipProvider.meetingOk(listOf("meet-20261129-101500", "chunk-001.aac")))
        assertFalse(ClipProvider.meetingOk(listOf("shared_prefs", "meet-20261129-101500", "chunk-001.aac")))
    }
}
