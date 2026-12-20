package com.zdycomp.p3companion

import com.zdycomp.p3companion.DeviceCheck.Verdict.FAIL
import com.zdycomp.p3companion.DeviceCheck.Verdict.PASS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.5.0: the Device check's measured verdicts (FEATURE-AUDIT top 10 and F69). */
class DeviceCheck450Test {

    @Test fun p1NeedsARealDrop() {
        val noDrop = DeviceCheck.reconnect(2_000, dropped = false)
        assertEquals(FAIL, noDrop.verdict)
        assertTrue(noDrop.note!!.contains("never dropped"))
        val ok = DeviceCheck.reconnect(3_000, dropped = true, dropToReadyMs = 41_500)
        assertEquals(PASS, ok.verdict)
        assertTrue(ok.note!!.contains("down 41.5 s"))
        assertEquals(FAIL, DeviceCheck.reconnect(12_000, dropped = true).verdict)
        // Fine-tuning › Logging › Reconnect passes within.
        assertEquals(PASS, DeviceCheck.reconnect(12_000, dropped = true, limitMs = 15_000).verdict)
        assertEquals(FAIL, DeviceCheck.reconnect(null, dropped = true).verdict)
        assertTrue(DeviceCheck.dropSeen(listOf("12:00:00  Link lost: read failed; last byte received 1.0 s ago")))
        assertTrue(DeviceCheck.dropSeen(listOf("Waiting for the glasses to come back (link lost)")))
        assertFalse(DeviceCheck.dropSeen(listOf("Connected.")))
    }

    @Test fun p2GlassesTryShowsGeminiWords() {
        val lines = listOf("Voice: Gemini wrote down 1.8 s of the glasses' audio (Ogg; Ogg 6 KB, WAV 57 KB) in 900 ms: what time is it")
        assertEquals("Gemini wrote down \"what time is it\" in 900 ms", DeviceCheck.sttOutcome(lines))
        val fell = listOf("Voice: Gemini gave no words in 6 s; the phone's speech recognizer listens on the phone's mic for this turn")
        assertTrue(DeviceCheck.sttOutcome(fell)!!.startsWith("no words from the glasses: Gemini gave no words"))
        assertNull(DeviceCheck.sttOutcome(listOf("nothing")))
        // The call-audio try exists only when Fine-tuning › Voice › Glasses' mic chose it.
        assertEquals(listOf(MicRoute.GLASSES_SCO, MicRoute.PHONE),
            VoicePlan.micOrder(true, true, true, Prefs.MicChoice.AUTO, false, MicRoute.GLASSES_SCO, callAudio = true))
        assertEquals(listOf(MicRoute.PHONE), VoicePlan.micOrder(true, true, true, Prefs.MicChoice.AUTO, false, MicRoute.GLASSES_SCO))
        assertEquals(listOf(MicRoute.GLASSES_SCO, MicRoute.GLASSES_SPP, MicRoute.PHONE),
            VoicePlan.micOrder(true, true, true, Prefs.MicChoice.AUTO, false, callAudio = true))
    }

    @Test fun p3OnePressOneTurn() {
        val one = listOf("Gesture: Glasses voice button → Talk", "Voice: mics to try: glasses mic (data link) → phone mic; x")
        assertEquals(PASS, DeviceCheck.voiceButton(one)!!.verdict)
        val two = one + "Voice: mics to try: phone mic; x"
        assertEquals(FAIL, DeviceCheck.voiceButton(two)!!.verdict)
        assertFalse(DeviceCheck.STEPS.first { it.id == "P3" }.title.contains("photo button"))
    }

    @Test fun p4StopsAtOnceAndRepeats() {
        assertNull(DeviceCheck.rearRepeat(listOf("Rear button: stopped the answer")))
        val ok = listOf("Gesture: Rear button → Repeat or stop", "Rear button: stopped the answer", "Rear button: repeated the answer")
        assertEquals(PASS, DeviceCheck.rearRepeat(ok)!!.verdict)
        assertEquals(FAIL, DeviceCheck.rearRepeat(listOf("Rear button: stopped the answer (still speaking)"))!!.verdict)
        val turn = listOf("Gesture: Rear button → Talk", "Voice: mics to try: phone mic; x")
        assertEquals(FAIL, DeviceCheck.rearRepeat(turn)!!.verdict)
        assertEquals(FAIL, DeviceCheck.rearRepeat(listOf("Rear button: stopped the answer"), final = true)!!.verdict)
        assertNull(DeviceCheck.rearRepeat(emptyList(), final = true))
        assertTrue(DeviceCheck.LONG_PASSAGE.length > 300)
    }

    @Test fun p5BargeInMustHearTheWords() {
        val barge = "Voice chat: reply interrupted by your voice (barge-in)"
        assertNull(DeviceCheck.bargeIn(listOf("nothing")))
        assertNull(DeviceCheck.bargeIn(listOf(barge)))
        assertEquals(FAIL, DeviceCheck.bargeIn(listOf(barge), final = true)!!.verdict)
        val heard = listOf(barge, "Voice: Gemini wrote down 1.2 s of the glasses' audio (Ogg) in 700 ms: stop what time is it")
        val r = DeviceCheck.bargeIn(heard)!!
        assertEquals(PASS, r.verdict)
        assertTrue(r.note!!.contains("stop what time is it"))
        // Without a Gemini key P5 is skipped as a missing setup.
        val p5 = DeviceCheck.STEPS.first { it.id == "P5" }
        val why = DeviceCheck.skipReason(p5, connected = true, geminiVoiceReady = true, claudeKey = true, geminiKey = false)!!
        assertTrue(DeviceCheck.setupSkip(p5, why))
    }

    @Test fun h1HoldToTalkJoinsParts() {
        assertEquals(PASS, DeviceCheck.holdToTalk(listOf("Voice: hold to talk: 2 part(s) joined across pauses"))!!.verdict)
        assertNull(DeviceCheck.holdToTalk(listOf("Voice: hold to talk: 1 part(s) joined across pauses")))
        assertEquals(FAIL, DeviceCheck.holdToTalk(listOf("Voice: hold to talk: 1 part(s) joined across pauses"), final = true)!!.verdict)
    }

    private val glassesPhoto = "AI: Google Gemini (gemini-3.8-flash) answered in 2100 ms (a photo question; photo: glasses; faces blurred: 0)"
    private val livePhoto = "AI: Google Gemini (gemini-3.8-flash) answered in 1500 ms (a photo question; photo: live frame; faces blurred: 0)"

    @Test fun p6GlassesPhotoAndLiveFrame() {
        assertNull(DeviceCheck.photoLook(listOf(glassesPhoto)))
        val r = DeviceCheck.photoLook(listOf(glassesPhoto, livePhoto))!!
        assertEquals(PASS, r.verdict)
        assertTrue(r.note!!.contains("2100 ms") && r.note!!.contains("1500 ms"))
        assertTrue(DeviceCheck.photoLook(listOf(glassesPhoto), final = true)!!.note!!.contains("live picture"))
        val failed = "AI: Google Gemini (gemini-3.8-flash) failed: HTTP 500 in 300 ms (a photo question; photo: glasses; faces blurred: 0)"
        assertEquals(FAIL, DeviceCheck.photoLook(listOf(failed))!!.verdict)
    }

    @Test fun p7PhotoTranslationWeb() {
        val photo = "AI: Anthropic Claude (claude-haiku-5-5) answered in 1800 ms (a photo question; photo: gallery; faces blurred: 0)"
        val tr = "AI: Anthropic Claude (claude-haiku-5-5) answered in 700 ms (a translation into Spanish)"
        val web = "AI: Google Gemini (gemini-3.8-flash) answered in 1900 ms, with Google Search"
        assertEquals(PASS, DeviceCheck.photoAsk(listOf(photo, tr, web), webReady = true)!!.verdict)
        assertNull(DeviceCheck.photoAsk(listOf(photo, tr), webReady = true))
        assertEquals(FAIL, DeviceCheck.photoAsk(listOf(photo, tr), webReady = true, final = true)!!.verdict)
        val plain = "AI: Anthropic Claude (claude-haiku-5-5) answered in 900 ms"
        assertEquals(PASS, DeviceCheck.photoAsk(listOf(photo, tr, plain), webReady = false)!!.verdict)
    }

    @Test fun p8TimerAndLiveBack() {
        val lines = listOf("12:00:00  Saved photo, 120 KB", "12:00:10  Self-timer: 5 s (voice)", "12:00:16  Saved photo, 118 KB")
        val ok = DeviceCheck.photos(lines, liveBackMs = 2_400)!!
        assertEquals(PASS, ok.verdict)
        assertTrue(ok.note!!.contains("6 s after the 5 s timer"))
        val early = listOf("12:00:00  Saved photo, 120 KB", "12:00:10  Self-timer: 5 s (voice)", "12:00:11  Saved photo, 118 KB")
        assertEquals(FAIL, DeviceCheck.photos(early, 2_000)!!.verdict)
        assertEquals(FAIL, DeviceCheck.photos(lines, 9_000)!!.verdict)
        assertNull(DeviceCheck.photos(lines, -1))
        assertTrue(DeviceCheck.photos(lines, -1, final = true)!!.note!!.contains("never came back"))
        assertTrue(DeviceCheck.photos(lines, null, final = true)!!.note!!.contains("live view"))
        assertEquals(1_000, DeviceCheck.secondsOf("00:16:40  x"))
    }

    @Test fun p10TimeToFirstAndExtras() {
        val rate = DeviceCheck.liveFps(27.0, "with sharpen on", 20.0)
        assertNull(DeviceCheck.liveStep(rate, 1_200, emptyList(), burstOn = false))
        // 4.6.0: P10 waits for a Sharp shot and checks its time (a plain snapshot doesn't count).
        assertNull(DeviceCheck.liveStep(rate, 1_200, listOf("Live view: snapshot saved (P3_1.jpg)"), burstOn = false))
        val snap = listOf("Sharp shot saved: 640×480 from 12 × 320×240 in 1840 ms, 92 KB, P3_SHOT_1-sharp12.jpg (originals kept).")
        assertEquals(1_840L, DeviceCheck.sharpShotMs(snap))
        val r = DeviceCheck.liveStep(rate, 1_200, snap, burstOn = false)!!
        assertEquals(PASS, r.verdict)
        assertTrue(r.note!!.contains("first picture after 1.2 s"))
        assertTrue(r.note!!.contains("Sharp shot in 1.8 s"))
        val slow = listOf("Sharp shot saved: 640×480 from 16 × 320×240 in 4200 ms, 92 KB, x.jpg")
        assertEquals(FAIL, DeviceCheck.liveStep(rate, 1_200, slow, burstOn = false)!!.verdict)
        assertEquals(FAIL, DeviceCheck.liveStep(rate, 1_200, snap, burstOn = true, final = true)!!.verdict)
        assertEquals(PASS, DeviceCheck.liveStep(rate, 1_200, snap + "Burst photo saved: 1280×960", burstOn = true)!!.verdict)
        // A slow rate fails at once, with the first-picture time.
        assertEquals(FAIL, DeviceCheck.liveStep(DeviceCheck.liveFps(12.0, "", 20.0), 800, emptyList(), false)!!.verdict)
        assertEquals(FAIL, DeviceCheck.liveFps(18.0, "", 20.0).verdict)
        assertEquals(PASS, DeviceCheck.liveFps(18.0, "", 15.0).verdict)
    }

    @Test fun p12P13P14Commands() {
        val cmds = listOf("Voice: command util.torch said: \"Flashlight on.\"", "Voice: command util.timer said: \"Timer set for 1 minute.\"")
        assertNull(DeviceCheck.phoneCommands(cmds))
        assertEquals(FAIL, DeviceCheck.phoneCommands(cmds, final = true)!!.verdict)
        assertEquals(PASS, DeviceCheck.phoneCommands(cmds + "Voice: command util.volume said: \"Volume up.\"")!!.verdict)

        val mem = listOf("Voice: command mem.save said: \"Saved.\"", "Voice: command mem.ask said: \"Your room is 412.\"",
            "Voice: command park.save said: \"Saved where you parked.\"", "Voice: command park.find said: \"Your car is 20 meters north.\"")
        assertEquals(PASS, DeviceCheck.memoryPlaces(mem)!!.verdict)
        assertEquals(FAIL, DeviceCheck.memoryPlaces(listOf("Voice: command mem.ask said: \"I don't know.\""))!!.verdict)
        assertNull(DeviceCheck.memoryPlaces(mem.take(2)))

        val log = listOf("Voice: command log.add said: \"Logged.\"", "Saved photo, 100 KB", "Blur: 1 face(s) blurred before sending")
        assertEquals(PASS, DeviceCheck.logAndBlur(log)!!.verdict)
        val noFace = listOf(log[0], log[1], "Blur: 0 face(s) blurred before sending")
        assertNull(DeviceCheck.logAndBlur(noFace))
        assertTrue(DeviceCheck.logAndBlur(noFace, final = true)!!.note!!.contains("no face"))
    }

    @Test fun p15ToneAndP16LockAlert() {
        val r = DeviceCheck.tone(listOf(DeviceCheck.LOG_TONE + " for a minute, playing at media volume 7 of 15"))!!
        assertEquals(PASS, r.verdict)
        assertTrue(r.note!!.contains("media volume 7 of 15"))
        assertEquals(FAIL, DeviceCheck.tone(listOf("Find my glasses: the tone couldn't start (no tone generator)"))!!.verdict)
        assertNull(DeviceCheck.tone(emptyList()))

        val all = listOf("Low battery alert: posted (test)", "App lock: asked", "App lock: unlocked")
        assertEquals(PASS, DeviceCheck.lockAlert(all)!!.verdict)
        assertEquals(FAIL, DeviceCheck.lockAlert(listOf("Low battery alert: couldn't be posted (notifications are off for the app) (test)"))!!.verdict)
        assertNull(DeviceCheck.lockAlert(all.take(2)))
        assertEquals(FAIL, DeviceCheck.lockAlert(all.take(2), final = true)!!.verdict)
    }

    @Test fun reportSaysWhatWasMarkedByHandAndCarriesTheCode() {
        val hand = DeviceCheck.Result("P9", PASS, "looks fine")
        assertTrue(DeviceCheck.line(hand).endsWith("(marked by hand)"))
        assertFalse(DeviceCheck.line(DeviceCheck.Result("P9", DeviceCheck.Verdict.SKIPPED, "skipped by you")).contains("by hand"))
        assertTrue(DeviceCheck.line(DeviceCheck.Result("P9", PASS, "ok", auto = true)).endsWith("(measured)"))
        val r = DeviceCheck.report(listOf("Tuning: all defaults"), listOf(hand), emptyList(), emptyList(), emptyList())
        // 4.6.0: no share code any more.
        assertFalse(r.contains("Fine-tuning code"))
        // Every measured step has a "looked for" line now, not "its evidence".
        for (s in DeviceCheck.STEPS.filter { it.auto in setOf(DeviceCheck.Auto.HOLD, DeviceCheck.Auto.PHOTO_LOOK, DeviceCheck.Auto.PHOTO_ASK,
                DeviceCheck.Auto.PHONE_CMDS, DeviceCheck.Auto.MEMORY_PLACES, DeviceCheck.Auto.LOG_BLUR, DeviceCheck.Auto.LOCK_ALERT) })
            assertFalse(DeviceCheck.lookedFor(s.auto) == "its evidence")
        // 4.5.0: the background tap receiver is on by default and has its Buttons row.
        assertTrue(TuningValues.DEFAULT.on(Knob.B7))
        assertTrue(Knob.B7.user)
        // Fine-tuning › Logging › How long a measured step waits.
        assertEquals(90_000L, DeviceCheck.waitMs(DeviceCheck.Auto.PHOTO_LOOK, 90_000))
        assertEquals(150_000L, DeviceCheck.waitMs(DeviceCheck.Auto.RECONNECT, 90_000))
    }
}
