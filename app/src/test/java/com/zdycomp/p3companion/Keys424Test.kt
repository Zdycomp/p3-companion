package com.zdycomp.p3companion

import android.media.AudioAttributes
import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.2.4: the keys are claimed with a short clip (no loop by default), the app's audio keeps off the Bluetooth link
 * while it's busy, taps aren't counted twice, the no-key path, and the Quick check's verdicts.
 */
class Keys424Test {

    // ---------------- the app's own audio for the keys ----------------

    @Test fun noLoopByDefault() {
        // Owned (on screen) with the setting off: one claim clip when due, never a loop.
        assertEquals(MediaKeys.AudioPlan(loop = false, clip = true),
            MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, keepLink = false, busy = null, claimNeeded = true))
        assertEquals(MediaKeys.AudioPlan(loop = false, clip = false),
            MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, keepLink = false, busy = null, claimNeeded = false))
        // The background hand-off: a clip when due, no loop even with the setting on.
        assertEquals(MediaKeys.AudioPlan(loop = false, clip = true),
            MediaKeys.audioPlan(MediaKeys.KeyMode.HOLD, keepLink = true, busy = null, claimNeeded = true))
        // Handed back: nothing plays, whatever is due.
        assertEquals(MediaKeys.AudioPlan(loop = false, clip = false),
            MediaKeys.audioPlan(MediaKeys.KeyMode.RELEASE, keepLink = true, busy = null, claimNeeded = true, keysLost = true))
    }

    @Test fun loopOnlyWithTheSettingAndNeverWhileBusy() {
        assertEquals(MediaKeys.AudioPlan(loop = true, clip = false),
            MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, keepLink = true, busy = null, claimNeeded = true))
        MediaKeys.Busy.values().forEach { b ->
            val plan = MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, keepLink = true, busy = b, claimNeeded = true)
            assertFalse("loop during $b", plan.loop)
            assertFalse("clip during $b", plan.clip)
        }
    }

    @Test fun aClipWaitsWhileBusyExceptLiveViewAfterTheKeysWereLost() {
        // Voice, call audio, the glasses' mic, speech, a photo, a recording: the clip always waits.
        MediaKeys.Busy.values().filter { it != MediaKeys.Busy.LIVE_VIEW }.forEach { b ->
            assertFalse("clip during $b", MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, false, b, claimNeeded = true, keysLost = true).clip)
        }
        // Live view: waits, unless another app's music took the keys (then no tap would arrive in live view at all).
        assertFalse(MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, false, MediaKeys.Busy.LIVE_VIEW, claimNeeded = true, keysLost = false).clip)
        assertTrue(MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, false, MediaKeys.Busy.LIVE_VIEW, claimNeeded = true, keysLost = true).clip)
        assertFalse(MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, true, MediaKeys.Busy.LIVE_VIEW, claimNeeded = true, keysLost = true).loop)
    }

    @Test fun theQuickCheckLinkLoopsWhateverElseRuns() {
        assertEquals(MediaKeys.AudioPlan(loop = true, clip = false),
            MediaKeys.audioPlan(MediaKeys.KeyMode.OWN, keepLink = false, busy = MediaKeys.Busy.LIVE_VIEW, claimNeeded = false, testLink = true))
    }

    @Test fun whatUsesTheLink() {
        assertNull(MediaKeys.audioBusy(false, false, false, false, false, false, false, false))
        assertEquals(MediaKeys.Busy.LIVE_VIEW, MediaKeys.audioBusy(true, false, false, false, false, false, false, false))
        // Anything else that runs with live view comes first (so live view's clip exception never covers it).
        assertEquals(MediaKeys.Busy.VOICE_TURN, MediaKeys.audioBusy(true, false, false, false, false, true, false, false))
        assertEquals(MediaKeys.Busy.CALL_AUDIO, MediaKeys.audioBusy(true, true, true, true, true, true, true, true))
        assertEquals(MediaKeys.Busy.PHOTO, MediaKeys.audioBusy(false, true, false, false, false, false, false, false))
        assertEquals(MediaKeys.Busy.GLASSES_MIC, MediaKeys.audioBusy(false, false, false, true, false, false, false, false))
        assertEquals(MediaKeys.Busy.SPEAKING, MediaKeys.audioBusy(false, false, false, false, false, false, true, false))
        assertEquals(MediaKeys.Busy.RECORDING, MediaKeys.audioBusy(false, false, false, false, false, false, false, true))
        assertEquals(MediaKeys.Busy.VOICE_CHAT, MediaKeys.audioBusy(false, false, false, false, true, true, true, false))
    }

    @Test fun theClaimClipIsShortAndCountsAsTheAppsOwnMusic() {
        assertTrue(MediaKeys.CLAIM_MS in 200..600)
        assertEquals(MediaKeys.CLAIM_MS * 8, MediaKeys.silentPcm(MediaKeys.CLAIM_MS, rate = 8_000).size)
        // The clip is a music stream (so Android counts the app as a player); the app's own one is taken out.
        assertTrue(MediaKeys.isMusic(AudioAttributes.USAGE_MEDIA, AudioAttributes.CONTENT_TYPE_MUSIC))
        assertFalse(MediaKeys.otherMusic(1, ownLoop = true))
    }

    @Test fun playingStateIsSetOnlyWhenItChanged() {
        assertFalse(MediaKeys.needsPlayingState(PlaybackState.STATE_PLAYING, active = true))
        assertTrue(MediaKeys.needsPlayingState(PlaybackState.STATE_PLAYING, active = false))
        assertTrue(MediaKeys.needsPlayingState(PlaybackState.STATE_PAUSED, active = true))
        assertTrue(MediaKeys.needsPlayingState(null, active = true))
    }

    @Test fun keepAudioLinkIsOffByDefaultAndBackedUp() {
        val p = Prefs(FakeSharedPreferences())
        assertFalse(p.keepAudioLink)
        p.keepAudioLink = true
        assertTrue(p.keepAudioLink)
        assertTrue(Prefs(FakeSharedPreferences(mapOf("keys_audio_link" to true))).keepAudioLink)
    }

    // ---------------- taps ----------------

    @Test fun playAndPauseTogetherAreOneTap() {
        // A headset that sends play and pause for one press: one tap, after the rear button's wait.
        val f = RearButtonFilter()
        assertTrue(f.key(Gesture.MEDIA_PLAY_PAUSE, 1_000).isEmpty())
        assertTrue(f.key(Gesture.MEDIA_PLAY_PAUSE, 1_120).isEmpty())
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), f.poll(1_000 + f.holdMs))
        assertTrue(f.poll(1_120 + f.holdMs + 50).isEmpty())
        // Two presses apart are two taps.
        assertTrue(f.key(Gesture.MEDIA_PLAY_PAUSE, 5_000).isEmpty())
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), f.key(Gesture.MEDIA_PLAY_PAUSE, 5_000 + f.mergeMs))
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), f.poll(5_000 + f.mergeMs + f.holdMs))
        // With no rear action (no wait) the second one is still merged.
        val n = RearButtonFilter(rearUsed = false)
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), n.key(Gesture.MEDIA_PLAY_PAUSE, 0))
        assertTrue(n.key(Gesture.MEDIA_PLAY_PAUSE, 150).isEmpty())
        assertEquals(listOf(Gesture.MEDIA_PLAY_PAUSE), n.key(Gesture.MEDIA_PLAY_PAUSE, 900))
        // "Next" (the double tap) is never merged or held.
        assertEquals(listOf(Gesture.MEDIA_NEXT), n.key(Gesture.MEDIA_NEXT, 950))
    }

    // ---------------- without a Gemini key ----------------

    @Test fun voiceChatKeyListensOfflineWithoutAKey() {
        assertEquals(HwAction.VOICE_TURN, NoKey.action(HwAction.VOICE_CHAT_TOGGLE, hasKey = false))
        assertEquals(HwAction.VOICE_CHAT_TOGGLE, NoKey.action(HwAction.VOICE_CHAT_TOGGLE, hasKey = true))
        // The default voice key is voice chat: without a key it starts an offline listen like a tap.
        assertEquals(HwAction.VOICE_TURN, NoKey.action(GestureMap.actionFor(GestureMap.parse(null), Gesture.VOICE_KEY), hasKey = false))
        // Unchanged: look → photo, a tap stays a tap, other actions stay.
        assertEquals(HwAction.TAKE_PHOTO, NoKey.action(HwAction.LOOK, hasKey = false))
        assertEquals(HwAction.VOICE_TURN, NoKey.action(HwAction.VOICE_TURN, hasKey = false))
        assertEquals(HwAction.FLASHLIGHT, NoKey.action(HwAction.FLASHLIGHT, hasKey = false))
        // Still not a background action (the screen is needed to listen).
        assertFalse(KeyOwnership.worksInBackground(NoKey.action(HwAction.VOICE_CHAT_TOGGLE, hasKey = false)))
    }

    @Test fun offlineCommandsAreAlwaysOnWithoutAKey() {
        assertTrue(NoKey.commandsOn(setting = false, hasKey = false))
        assertTrue(NoKey.commandsOn(setting = true, hasKey = true))
        assertFalse(NoKey.commandsOn(setting = false, hasKey = true))
    }

    @Test fun spokenMissSaysWhichMicListened() {
        assertEquals("I didn't hear a command on the glasses mic (call audio). Try: take a picture.",
            NoKey.missLine(null, MicRoute.GLASSES_SCO.label))
        assertEquals("That's not a command I know on the phone mic. Try: take a picture.", NoKey.missLine("hello there", MicRoute.PHONE.label))
        assertEquals("I didn't hear a command. Try: take a picture.", NoKey.missLine("  ", null))
        assertEquals("Listening for a voice command on the phone mic", NoKey.listeningLine(MicRoute.PHONE.label))
        // The prompt the Quick check uses is a real offline command.
        assertEquals(QuickCheck.EXPECTED_COMMAND, VoiceCommands.match("take a picture")?.id)
    }

    @Test fun offlineCommandsTryTheGlassesMicFirst() {
        val phone = listOf(MicRoute.PHONE)
        // No key, the glasses are the headset, call audio never tried: glasses first, the phone after.
        assertEquals(listOf(MicRoute.GLASSES_SCO, MicRoute.PHONE), NoKey.offlineRoutes(phone, hasKey = false, useGlasses = true, headset = true, scoScore = 0))
        // Already scored (proven, or failed twice), a key, no headset, or glasses audio off: unchanged.
        assertEquals(phone, NoKey.offlineRoutes(phone, false, true, true, scoScore = -2))
        assertEquals(phone, NoKey.offlineRoutes(phone, true, true, true, 0))
        assertEquals(phone, NoKey.offlineRoutes(phone, false, true, headset = false, scoScore = 0))
        assertEquals(phone, NoKey.offlineRoutes(phone, false, useGlasses = false, headset = true, scoScore = 0))
        val both = listOf(MicRoute.GLASSES_SCO, MicRoute.PHONE)
        assertEquals(both, NoKey.offlineRoutes(both, false, true, true, 1))
        // A miss scores -1 (tried once more), a second -2 (left out): at most two tries, as after Test voice.
        assertEquals(-1, VoiceChoice.scoreAfter(0, worked = false))
        assertEquals(VoiceChoice.SKIP_AT, VoiceChoice.scoreAfter(-1, worked = false))
    }

    // ---------------- Quick check ----------------

    private fun run(label: String, pics: Long, audio: Boolean = false) = QuickCheck.LiveRun(label, pics, 15_000, 1, 15_000 * 44, audio)

    @Test fun liveViewComparison() {
        val without = run("Without app audio", 450) // 30 fps
        assertEquals(30.0, without.fps, 0.01)
        assertEquals(352.0, without.kbps, 0.5)
        val costly = QuickCheck.liveVerdict(without, run("With the audio link open", 300, audio = true))
        assertTrue(costly, costly.startsWith("WARN") && costly.contains("33% fewer") && costly.contains("keep \"Keep audio link open for taps\" off"))
        val fine = QuickCheck.liveVerdict(without, run("With the audio link open", 430, audio = true))
        assertTrue(fine, fine.startsWith("PASS") && fine.contains("no clear cost"))
        assertTrue(QuickCheck.liveVerdict(without, run("With the audio link open", 100, audio = false)).startsWith("INFO"))
        assertTrue(QuickCheck.liveVerdict(run("Without app audio", 0), null).startsWith("FAIL"))
        assertTrue(QuickCheck.liveVerdict(null, null).startsWith("FAIL"))
        assertTrue(QuickCheck.liveVerdict(run("Without app audio", 150), run("With the audio link open", 150, true)).contains("Below 15 fps"))
        assertTrue(QuickCheck.liveLine(run("With the audio link open", 300, audio = false)).endsWith("(the audio link didn't open)"))
        assertTrue(QuickCheck.liveLine(without).startsWith("Without app audio: 30.0 fps (450 pictures in 15 s), 1 dropped"))
    }

    @Test fun voiceRoundTrip() {
        assertTrue(QuickCheck.voiceVerdict(CommandProbe("take a picture", "glasses.photo", "glasses mic (call audio)", true, null))
            .let { it.startsWith("PASS") && it.contains("the glasses' mic") })
        assertTrue(QuickCheck.voiceVerdict(CommandProbe("take a picture", "glasses.photo", "phone mic", false, null)).contains("not the glasses' mic"))
        assertTrue(QuickCheck.voiceVerdict(CommandProbe("good morning", "brief.run", "phone mic", false, null)).startsWith("WARN"))
        assertTrue(QuickCheck.voiceVerdict(CommandProbe("blah", null, "phone mic", false, null)).startsWith("WARN"))
        assertEquals("FAIL  Voice: nothing was heard on the phone mic", QuickCheck.voiceVerdict(CommandProbe(null, null, "phone mic", false, "nothing was heard")))
        assertTrue(QuickCheck.voiceVerdict(null).startsWith("FAIL"))
    }

    @Test fun tapsVerdictAndAdvice() {
        val all = listOf(QuickCheck.Tap(1, listOf("KEYCODE_MEDIA_PLAY"), listOf("Tap"), 600),
            QuickCheck.Tap(2, listOf("KEYCODE_MEDIA_PLAY"), listOf("Tap"), 800), QuickCheck.Tap(3, listOf("KEYCODE_MEDIA_PAUSE"), emptyList(), 700))
        val pass = QuickCheck.tapVerdict(all, audioLinkSetting = false)
        assertEquals("PASS  Taps: 3 of 3 arrived as media keys (KEYCODE_MEDIA_PLAY ×2, KEYCODE_MEDIA_PAUSE), about 700 ms after each prompt", pass)
        val none = List(3) { QuickCheck.Tap(it + 1, emptyList(), emptyList(), null) }
        assertTrue(QuickCheck.tapVerdict(none, false).let { it.startsWith("FAIL") && it.contains("Keep audio link open for taps") })
        assertFalse(QuickCheck.tapVerdict(none, true).contains("Keep audio link open for taps"))
        assertTrue(QuickCheck.tapVerdict(all.take(2) + none.last(), false).startsWith("WARN  Taps: 2 of 3"))
        assertTrue(QuickCheck.tapVerdict(emptyList(), false).startsWith("SKIP"))
        assertTrue(QuickCheck.tapVerdict(all.map { it.copy(keys = it.keys + it.keys) }, false).contains("more than one key per tap"))

        val w = run("Without app audio", 450); val slow = run("With the audio link open", 300, true)
        assertEquals("Every tap arrived without the audio link: keep \"Keep audio link open for taps\" off.", QuickCheck.advice(w, slow, all, true, false))
        assertTrue(QuickCheck.advice(w, slow, all, true, true)!!.contains("try \"Keep audio link open for taps\" off"))
        assertTrue(QuickCheck.advice(w, slow, none, true, false)!!.contains("turn on"))
        assertNull(QuickCheck.advice(w, slow, emptyList(), false, false))
    }

    @Test fun summaryIsOneScreen() {
        val s = QuickCheck.summary(run("Without app audio", 450), run("With the audio link open", 440, true), null,
            CommandProbe("take a picture", "glasses.photo", "phone mic", false, null),
            List(3) { QuickCheck.Tap(it + 1, listOf("KEYCODE_MEDIA_PLAY"), listOf("Tap"), 500) }, null, audioLinkSetting = false)
        assertEquals("Quick check", s.first())
        assertEquals(listOf("PASS", "PASS", "PASS", "INFO"), s.drop(1).map { it.take(4) })
        val skipped = QuickCheck.summary(null, null, "the glasses aren't connected", null, emptyList(), "the glasses aren't connected", false)
        assertEquals(listOf("SKIP", "FAIL", "SKIP"), skipped.drop(1).map { it.take(4) })
    }
}
