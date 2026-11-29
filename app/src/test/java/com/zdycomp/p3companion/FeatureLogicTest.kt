package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.GregorianCalendar
import java.util.TimeZone

/** 4.2: reminders (#3, #18), guides (#7), documents (#10), web answers (#12), colours (#22), briefing (#11, #20), SOS, faces (#23, #25), replies (#24). */
class FeatureLogicTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val now = GregorianCalendar(utc).apply { set(2026, 10, 28, 14, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis

    // ---- reminders ----

    @Test fun reminderTimes() {
        assertEquals(now + 1_200_000, Reminders.at(mapOf("dur" to "1200"), now, utc))
        assertNull(Reminders.at(mapOf("dur" to "0"), now, utc))
        assertEquals(now + 3 * 3600_000L, Reminders.at(mapOf("h" to "17", "m" to "0", "ampm" to "1"), now, utc))
        // 9 am already passed today: tomorrow.
        assertEquals(now + 19 * 3600_000L, Reminders.at(mapOf("h" to "9", "m" to "0", "ampm" to "1"), now, utc))
        // "at 5" with no am/pm at 14:00: 17:00 today; "at 2" at 14:00: 02:00 tomorrow? No: 14:00 has passed, so 2 am tomorrow is the next.
        assertEquals(now + 3 * 3600_000L, Reminders.at(mapOf("h" to "5", "m" to "0", "ampm" to "0"), now, utc))
        assertEquals(now + 12 * 3600_000L, Reminders.at(mapOf("h" to "2", "m" to "0", "ampm" to "0"), now, utc))
        assertEquals(now + (24 + 3) * 3600_000L, Reminders.at(mapOf("h" to "17", "m" to "0", "ampm" to "1", "day" to "tomorrow"), now, utc))
        assertNull(Reminders.at(mapOf("h" to "24"), now, utc))
        assertNull(Reminders.at(emptyMap(), now, utc))
    }

    @Test fun reminderWords() {
        val r = Reminder(1, now + 20 * 60_000, "check the oven")
        assertEquals("I'll remind you in 20 minutes to check the oven.", Reminders.setLine(r, now, utc))
        assertEquals("Reminder: check the oven.", Reminders.fireLine(r))
        assertEquals("I'll check on you in 30 minutes.", Reminders.setLine(Reminder(2, now + 1_800_000, "", ReminderKind.CHECKIN), now, utc))
        assertTrue(Reminders.fireLine(Reminder(2, 0, "", ReminderKind.CHECKIN)).startsWith("Are you OK?"))
        assertEquals("at 5:00 PM", Reminders.whenText(now + 3 * 3600_000L, now, utc))
        assertEquals("at 17:00", Reminders.whenText(now + 3 * 3600_000L, now, utc, h24 = true))
        assertEquals("tomorrow at 9:00 AM", Reminders.whenText(now + 19 * 3600_000L, now, utc))
        assertEquals("No reminders coming up.", Reminders.upcomingLine(emptyList(), now, utc))
        val list = listOf(Reminder(1, now + 600_000, "a"), Reminder(2, now - 3_600_000, "old"), Reminder(3, now + 300_000, "b"),
            Reminder(4, now + 900_000, "c", done = true), Reminder(5, now + 1_200_000, "d"), Reminder(6, now + 3_000_000, "e"))
        assertEquals("In 5 minutes: b. In 10 minutes: a. In 20 minutes: d.", Reminders.upcomingLine(list, now, utc))
    }

    @Test fun reminderStoreAndCheckIns() {
        val s = ReminderStore(File(Files.createTempDirectory("rem").toFile(), "r.jsonl"))
        val now = System.currentTimeMillis() // done reminders are kept for a day of real time
        val a = s.add(now + 60_000, "call Alex")
        val b = s.add(now + 120_000, "check-in", ReminderKind.CHECKIN)
        assertEquals(a.id + 1, b.id)
        assertEquals("call Alex", s.get(a.id)?.text)
        s.markDone(a.id)
        assertTrue(s.get(a.id)!!.done)
        assertEquals(listOf(b.id), s.answerCheckIns().map { it.id })
        assertTrue(s.get(b.id)!!.done)
        assertTrue(s.answerCheckIns().isEmpty())
        s.delete(b.id)
        assertNull(s.get(b.id))
        assertEquals(Reminder(9, 5, "x", ReminderKind.CHECKIN_FOLLOWUP, true), Reminder.fromJson(Reminder(9, 5, "x", ReminderKind.CHECKIN_FOLLOWUP, true).toJson()))
    }

    // ---- guide ----

    @Test fun guideParsesJsonAndNumberedLines() {
        val raw = "Here you go:\n```json\n{\"title\": \"Pizza dough\", \"steps\": [{\"text\": \"Mix flour and salt\", \"timer_seconds\": 0}, " +
            "{\"text\": \"Knead\", \"timer_seconds\": 600}, \"Rest the dough\"]}\n```"
        val g = TaskGuide.parse(raw)!!
        assertEquals("Pizza dough", g.title)
        assertEquals(3, g.steps.size)
        assertEquals("Step 1 of 3: Mix flour and salt.", g.spoken())
        assertEquals("2 steps left after this one.", g.leftLine())
        val g2 = g.next()
        assertEquals("Step 2 of 3: Knead. I'll start a 10 minutes timer.", g2.spoken())
        assertEquals(g, g2.back())
        assertEquals(g, g.back())
        val end = g2.next().next()
        assertTrue(end.finished)
        assertEquals("That was the last step. All done.", end.spoken())
        assertEquals(g2, TaskGuide.fromJson(g2.toJson()))
        val lines = TaskGuide.parse("1. Turn off the water\n2) Remove the handle\n- Pull the cartridge", "Faucet")!!
        assertEquals(listOf("Turn off the water", "Remove the handle", "Pull the cartridge"), lines.steps.map { it.text })
        assertNull(TaskGuide.parse("I can't help with that."))
        assertEquals("1 hour", TaskGuide.spokenSecs(3600))
        assertEquals("45 seconds", TaskGuide.spokenSecs(45))
    }

    // ---- documents ----

    @Test fun framingHints() {
        assertNull(FeatureWire.framingHint("Yes, the whole page is visible and sharp."))
        assertEquals("The left edge is cut off. Move back a little.", FeatureWire.framingHint("No, the left edge is cut off."))
        assertEquals("The top and bottom edges are cut off. Move back a little.", FeatureWire.framingHint("No: top and bottom are cut off"))
        assertEquals("The page looks blurry. Hold still and try again.", FeatureWire.framingHint("No, it's out of focus"))
    }

    @Test fun requestBodies() {
        val img = Json.parse(FeatureWire.imagesBody("S", "Transcribe", listOf(byteArrayOf(1), byteArrayOf(2)))) as Map<*, *>
        val parts = (((img["contents"] as List<*>)[0] as Map<*, *>)["parts"] as List<*>)
        assertEquals(3, parts.size)
        assertEquals("image/jpeg", ((parts[0] as Map<*, *>)["inline_data"] as Map<*, *>)["mime_type"])
        assertEquals("Transcribe", (parts[2] as Map<*, *>)["text"])
        val audio = Json.parse(FeatureWire.audioBody(FeatureWire.MEETING_TRANSCRIBE, byteArrayOf(9, 9), "audio/aac")) as Map<*, *>
        assertTrue(Json.write(audio).contains("audio/aac"))
        val search = Json.parse(FeatureWire.searchBody("S", listOf(AiTurn(true, "is the pharmacy open")))) as Map<*, *>
        assertEquals(listOf(mapOf("google_search" to emptyMap<String, Any?>())), search["tools"])
        assertFalse(Json.write(search).contains("functionDeclarations"))
        // The voice-chat stream: search replaces the functions; a look-with-me frame rides on the question.
        val s = AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY12345", "gemini-3.5-flash", "S", listOf(AiTurn(true, "q")), tools = true, search = true)
        assertTrue(s.body.contains("google_search") && !s.body.contains("functionDeclarations"))
        val f = AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY12345", "gemini-3.5-flash", "S", listOf(AiTurn(true, "q")), tools = true, image = byteArrayOf(1, 2, 3))
        assertTrue(f.body.contains("inline_data") && f.body.contains("functionDeclarations"))
    }

    // ---- web answers ----

    @Test fun currentFactQuestionsGetSearch() {
        listOf("is the pharmacy open now", "what's the weather tomorrow", "score of the game tonight", "who won the election", "latest news",
            "is Target open on Sunday").forEach { assertTrue(it, WebAnswers.looksCurrent(it)) }
        listOf("what is the capital of France", "tell me a joke about pizza", "how do I boil an egg", "what is this plant").forEach { assertFalse(it, WebAnswers.looksCurrent(it)) }
        val chunk = Json.parse("""{"candidates":[{"content":{"parts":[{"text":"Yes"}]},"groundingMetadata":{"groundingChunks":[
            {"web":{"uri":"https://cvs.com/store/1","title":"CVS Pharmacy"}},{"web":{"uri":"https://www.yelp.com/x"}},{"web":{"uri":"https://cvs.com/2","title":"CVS Pharmacy"}}]}}]}""") as Map<*, *>
        assertEquals(listOf("CVS Pharmacy", "www.yelp.com"), WebAnswers.sources(chunk))
        assertEquals("Sources: CVS Pharmacy, www.yelp.com", WebAnswers.sourcesLine(WebAnswers.sources(chunk)))
        assertNull(WebAnswers.sourcesLine(emptyList()))
    }

    // ---- colours ----

    @Test fun colourNames() {
        fun n(r: Int, g: Int, b: Int) = ColorNames.name(Tonal.argb(r, g, b))
        assertEquals("red", n(220, 20, 30))
        assertEquals("dark red", n(110, 10, 15))
        assertEquals("orange", n(255, 150, 0))
        assertEquals("yellow", n(250, 230, 20))
        assertEquals("green", n(30, 160, 40))
        assertEquals("blue", n(30, 60, 220))
        assertEquals("dark blue", n(10, 20, 100))
        assertEquals("purple", n(120, 30, 140))
        assertEquals("pink", n(255, 182, 193))
        assertEquals("brown", n(120, 70, 30))
        assertEquals("white", n(250, 250, 250))
        assertEquals("black", n(5, 5, 5))
        assertEquals("grey", n(128, 128, 128))
        assertEquals("teal", n(0, 128, 128))
        // The centre 20% decides, whatever is around it.
        val w = 50; val h = 50
        val px = IntArray(w * h) { Tonal.argb(250, 250, 250) }
        for (y in 20 until 30) for (x in 20 until 30) px[y * w + x] = Tonal.argb(30, 60, 220)
        assertEquals("It looks blue.", ColorNames.spoken(ColorNames.centre(px, w, h)))
    }

    // ---- calendar and briefing ----

    @Test fun calendarAndBriefing() {
        val ev = listOf(
            Briefing.Event("Dentist", now + 40 * 60_000, now + 100 * 60_000, location = "Main St"),
            Briefing.Event("Lunch", now - 3_600_000, now - 1_800_000),
            Briefing.Event("Holiday", now - 3_600_000, now + 8 * 3_600_000, allDay = true),
        )
        assertEquals("Next: Dentist at 2:40 PM, in 40 minutes, at Main St.", Briefing.next(ev, now, utc))
        assertEquals("Now: Call, until 2:30 PM.", Briefing.next(listOf(Briefing.Event("Call", now - 60_000, now + 1_800_000)), now, utc))
        assertEquals("Today: Holiday, all day.", Briefing.next(listOf(ev[2]), now, utc))
        assertEquals("Nothing else on your calendar today.", Briefing.next(emptyList(), now, utc))
        assertEquals("Today: Holiday all day; Dentist at 2:40 PM.", Briefing.today(ev, now, utc))
        assertEquals("Good afternoon. It's 2:00 PM on Saturday 28 November.", Briefing.greeting(now, utc))
        assertEquals("T. Sunny. Glasses at 64 percent, phone at 81. N. 2 new messages from your VIPs. R.",
            Briefing.compose("T.", 64, 81, "N.", 2, "R.", "Sunny."))
        assertEquals("T. Phone at 81 percent.", Briefing.compose("T.", null, 81, null, null, null, " "))
    }

    // ---- SOS ----

    @Test fun sosTextAndNumbers() {
        assertEquals("SOS: I need help. My location: https://maps.google.com/?q=41.779800,-71.437300 (within 12 m). Sent from my glasses at 14:00.",
            Sos.message(41.7798, -71.4373, 12.4f, now, utc))
        assertEquals("SOS: I need help. My phone couldn't get a location. Sent from my glasses at 14:00.", Sos.message(null, null, null, now, utc))
        assertEquals(listOf("+14015550100", "4015550199"), Sos.numbers("+1 401 555 0100, 401-555-0199; 12, +1 401 555 0100"))
        assertTrue(Sos.countdownLine(1).startsWith("SOS in 5 seconds to your contact."))
    }

    // ---- faces ----

    @Test fun facesAreCountedAndBlurredNeverNamed() {
        assertTrue(FacePolicy.aboutPerson("who is this"))
        assertTrue(FacePolicy.aboutPerson("what is she wearing"))
        assertFalse(FacePolicy.aboutPerson("what does this sign say"))
        assertEquals("I don't see anyone ahead.", FacePolicy.spokenPeople(emptyList()))
        assertEquals("One person straight ahead.", FacePolicy.spokenPeople(listOf(0.5)))
        assertEquals("Two people on the left.", FacePolicy.spokenPeople(listOf(0.1, 0.2)))
        assertEquals("Three people: one straight ahead, two on the right.", FacePolicy.spokenPeople(listOf(0.5, 0.8, 0.9)))
        val w = 40; val h = 40
        val px = IntArray(w * h) { i -> if ((i % w + i / w) % 2 == 0) Tonal.argb(255, 255, 255) else Tonal.argb(0, 0, 0) }
        FacePolicy.pixelate(px, w, h, 20, 20, 8, block = 4)
        // Inside the circle the checkerboard is gone (one average per block); outside it stays.
        assertEquals(px[20 * w + 20], px[20 * w + 21])
        assertTrue(px[0] != px[1])
    }

    // ---- replies ----

    @Test fun replySuggestions() {
        val s = FeatureWire.parseSuggestions("""```json
            [{"reply":"¿Cuánto cuesta?","say":"KWAN-toh KWES-tah","meaning":"How much is it?"},{"reply":"Gracias","say":"GRAH-syahs","meaning":"Thank you"},{"reply":"x"}]```""")
        assertEquals(2, s.size)
        assertEquals("¿Cuánto cuesta?", s[0].reply)
        assertTrue(FeatureWire.spokenSuggestions(s).startsWith("First: How much is it?, said KWAN-toh KWES-tah. Second: Thank you"))
        assertTrue(FeatureWire.parseSuggestions("no json").isEmpty())
        val (system, user) = FeatureWire.replyHelper((1..12).map { "line $it" }, "Spanish")
        assertTrue(system.contains("Suggest two short replies the user could say in Spanish"))
        assertFalse(user.contains("line 4\n"))
        assertTrue(user.endsWith("line 12"))
        assertEquals("Yes, aisle 4.", FeatureWire.shortPart("\n\nYes, aisle 4.\nFull text here"))
    }

    @Test fun promptsFollowTheSpecs() {
        assertTrue(FeatureWire.find("exit sign", "English").startsWith("Is there a exit sign in this photo? If yes, give its position as a clock direction from the centre (12 = straight ahead)"))
        assertTrue(FeatureWire.label("English").contains("Do not add medical advice. Say which parts were unreadable."))
        assertTrue(FeatureWire.money("English").startsWith("Identify the banknote(s) and coins: currency and value of each, and the total. Say if unsure."))
        assertTrue(FeatureWire.detailed("Spanish").contains("Use clock directions.") && FeatureWire.detailed("Spanish").contains("Spanish"))
        assertEquals("Is the whole page visible and sharp? Answer with one word: yes, blurry, or the edge that is cut off (top, bottom, left or right).", FeatureWire.FRAME_CHECK)
        assertTrue(FeatureWire.guidePrompt("tie a tie").first.startsWith("Split this task into short spoken steps, one action each; mark steps that need a timer with its length."))
        assertTrue(FeatureWire.MEETING_SUMMARY.startsWith("Summarise this transcript: key points, decisions, action items with owners and dates if said."))
        assertTrue(FeatureWire.LOOK_RULE.startsWith("You can see what the user sees in the attached frame, taken just now."))
        assertEquals(120_000L, FeatureWire.LOOK_IDLE_MS)
    }

    @Test fun newSettingsDefaultsAndBackup() {
        val p = Prefs(FakeSharedPreferences())
        assertTrue(p.webAnswers); assertTrue(p.announceRecording); assertTrue(p.parkingPhoto)
        assertFalse(p.blurFaces); assertFalse(p.detailedDescriptions); assertFalse(p.notifReader); assertFalse(p.briefWeather)
        assertEquals("General", p.currentLog)
        p.currentLog = "site/2"
        assertEquals("Site2", p.currentLog)
        p.notifVipApps = setOf("com.whatsapp", "com.google.android.apps.messaging")
        assertEquals(setOf("com.whatsapp", "com.google.android.apps.messaging"), p.notifVipApps)
        p.notifSeenApps = mapOf("com.whatsapp" to "WhatsApp", "a.b" to "Odd|Name=1")
        assertEquals("WhatsApp", p.notifSeenApps["com.whatsapp"])
        assertEquals("Odd Name 1", p.notifSeenApps["a.b"])
        p.sosContacts = "+1 401 555 0100"
        p.notifVipPeople = "Alex"
        p.blurFaces = true
        val text = SettingsBackup.export(p.snapshot(), "4.2.0")
        assertFalse(text.contains("sos_contacts")); assertFalse(text.contains("555")); assertFalse(text.contains("Alex")); assertFalse(text.contains("whatsapp"))
        assertTrue(text.contains("\"blur_faces\":true"))
        assertTrue(SettingsBackup.isSecret("sos_contacts"))
    }
}
