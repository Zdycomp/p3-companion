package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2: the new voice commands (docs/VOICE-COMMANDS.md §4.2) and their Gemini functions (FeatureFns). */
class FeatureCommandsTest {

    private val none = CommandState()

    private data class Row(val text: String, val id: String?, val slots: Map<String, String> = emptyMap(), val state: CommandState = CommandState())

    private val table = listOf(
        // Memory
        Row("remember that my room is 412", "mem.save", mapOf("note" to "my room is 412")),
        Row("Remember my locker code is 3 4 5", "mem.save", mapOf("note" to "my locker code is 3 4 5")),
        Row("remember this", "mem.save", mapOf("photo" to "1")),
        Row("note that the meeting moved to Tuesday", "mem.save", mapOf("note" to "the meeting moved to Tuesday")),
        Row("where did I put my keys", "mem.ask", mapOf("q" to "my keys")),
        Row("ask my memory what my room number is", "mem.ask", mapOf("q" to "what my room number is")),
        Row("do you remember my locker code", "mem.ask", mapOf("q" to "my locker code")),
        Row("what do you remember", "mem.list"),
        Row("forget that", "mem.forget_last"),
        Row("forget the last one", "mem.forget_last"),
        Row("forget all memories", "mem.forget_all"),
        // Places
        Row("I parked here", "park.save", mapOf("kind" to "parking")),
        Row("remember where I parked", "park.save", mapOf("kind" to "parking")),
        Row("mark this spot", "park.save", mapOf("kind" to "place")),
        Row("where did I park", "park.find"),
        Row("find my car", "park.find"),
        Row("take me to my car", "park.directions"),
        Row("take me to the library", "nav.to", mapOf("place" to "the library")),
        Row("take me to settings", "nav.tab", mapOf("tab" to "SETTINGS")),
        Row("what's my location", "loc.where"),
        Row("where am I", "acc.where_am_i"),
        // Reminders and safety
        Row("remind me in 20 minutes to check the oven", "rem.set", mapOf("dur" to "1200", "what" to "check the oven")),
        Row("remind me to call Alex at 5", "rem.set", mapOf("what" to "call Alex", "h" to "5", "m" to "0", "ampm" to "0")),
        Row("remind me at 5:30 pm to take the pills", "rem.set", mapOf("what" to "take the pills", "h" to "17", "m" to "30", "ampm" to "1")),
        Row("remind me tomorrow at 9 am to water the plants", "rem.set", mapOf("what" to "water the plants", "h" to "9", "day" to "tomorrow")),
        Row("remind me to stretch in half an hour", "rem.set", mapOf("dur" to "1800", "what" to "stretch")),
        Row("what's coming up", "rem.upcoming"),
        Row("cancel the last reminder", "rem.cancel"),
        Row("check on me in 30 minutes", "checkin.set", mapOf("dur" to "1800")),
        Row("I'm OK", "checkin.ok"),
        Row("SOS", "sos.start"),
        // Seeing
        Row("clip that", "clip.save"),
        Row("save the last thirty seconds", "clip.save"),
        Row("save that", "glasses.live_snapshot", state = CommandState(liveViewOpen = true)),
        Row("look with me", "look.start"),
        Row("stop looking", "look.stop"),
        Row("find the door", "ai.find", mapOf("thing" to "the door".removePrefix("the "))),
        Row("look for the exit sign", "ai.find", mapOf("thing" to "exit sign")),
        Row("is there a bench nearby", "ai.find", mapOf("thing" to "bench")),
        Row("find my glasses", "glasses.find"),
        Row("where are my glasses", "glasses.find"),
        Row("read the label", "ai.label"),
        Row("when does this expire", "ai.label"),
        Row("read the sign", "ai.read_text"),
        Row("what bill is this", "ai.money"),
        Row("what color is this", "color.what"),
        Row("what colour is this", "color.what"),
        Row("is anyone in front of me", "people.ahead"),
        Row("describe this in detail", "ai.detailed"),
        Row("again", "feat.again"),
        Row("detailed descriptions on", "set.detailed", mapOf("onoff" to "true")),
        Row("blur faces on", "set.blur_faces", mapOf("onoff" to "true")),
        // Notifications, meetings, guides, documents
        Row("read my notifications", "notif.read"),
        Row("who messaged me", "notif.who"),
        Row("pause notifications", "notif.pause"),
        Row("resume notifications", "notif.resume"),
        Row("record this meeting", "meet.start"),
        Row("stop the meeting", "meet.stop"),
        Row("summarize the meeting", "meet.summary"),
        Row("walk me through making pizza dough", "guide.start", mapOf("task" to "making pizza dough")),
        Row("next step", "guide.next"),
        Row("go back a step", "guide.back"),
        Row("repeat the step", "guide.repeat"),
        Row("how many steps left", "guide.left"),
        // 4.2.2: only while a guide is open (otherwise the words go to the AI).
        Row("does this look right", "guide.check", state = CommandState(guideActive = true)),
        Row("stop the guide", "guide.stop"),
        Row("read this document", "doc.start"),
        Row("next page", "doc.page"),
        Row("done scanning", "doc.done"),
        Row("summarize the document", "doc.summary"),
        // Briefing, calendar, sounds, logs, translation helper, the screen
        Row("good morning", "brief.run"),
        Row("what's next", "cal.next"),
        Row("what's on today", "cal.today"),
        Row("listen for alarms", "sound.on"),
        Row("stop listening for alarms", "sound.off"),
        Row("log this", "log.add"),
        Row("log this in kitchen", "log.add", mapOf("log" to "kitchen")),
        Row("log leaking pipe under the sink", "log.add", mapOf("note" to "leaking pipe under the sink")),
        Row("start a new log called kitchen", "log.new", mapOf("log" to "kitchen")),
        Row("export the log", "log.export"),
        Row("what should I say", "tr.suggest"),
        Row("say the second one", "tr.say_choice", mapOf("n" to "2")),
        Row("open features", "nav.features"),
        // The old meanings are kept.
        Row("show the log", "nav.diagnostics"),
        Row("what can I say", "sys.help"),
        Row("take a picture", "glasses.photo"),
        Row("what am I looking at", "ai.look"),
        Row("start a voice memo", "rec.memo_start"),
        Row("what is the capital of France", null),
        Row("tell me a joke about pizza", null),
        Row("what time is it in Tokyo", null),
    )

    @Test fun featureTable() {
        val failures = table.mapNotNull { row ->
            val m = VoiceCommands.match(row.text, row.state)
            val ok = m?.id == row.id && row.slots.all { (k, v) -> m?.slots?.get(k) == v }
            if (ok) null else "\"${row.text}\": got ${m?.id} ${m?.slots}, wanted ${row.id} ${row.slots}"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun shortWordsDependOnWhatIsOpen() {
        assertEquals("meet.stop", VoiceCommands.match("stop recording", CommandState(meetingRecording = true))?.id)
        assertEquals("rec.memo_stop", VoiceCommands.match("stop recording", CommandState(meetingRecording = true, memoRecording = true))?.id)
        assertEquals("guide.next", VoiceCommands.match("next", CommandState(guideActive = true))?.id)
        assertEquals("guide.next", VoiceCommands.match("done", CommandState(guideActive = true))?.id)
        assertEquals("guide.back", VoiceCommands.match("go back", CommandState(guideActive = true))?.id)
        assertEquals("doc.page", VoiceCommands.match("next", CommandState(docScanning = true, guideActive = true))?.id)
        assertEquals("doc.done", VoiceCommands.match("done", CommandState(docScanning = true))?.id)
        assertEquals("doc.read", VoiceCommands.match("read it", CommandState(docReady = true))?.id)
        assertEquals("ai.read_text", VoiceCommands.match("read it", none)?.id)
        assertNull(VoiceCommands.match("next", none))
    }

    @Test fun longNotesAndRemindersAreStillCommands() {
        val long = "remember that the spare key is under the blue flower pot next to the back door of the garage"
        assertTrue(VoiceCommands.normalize(long).split(' ').size > VoiceCommands.MAX_WORDS)
        assertEquals("mem.save", VoiceCommands.match(long)?.id)
        val rem = "remind me in 10 minutes to take the laundry out of the machine and hang it up in the garden please"
        assertEquals("rem.set", VoiceCommands.match(rem)?.id)
        // Long questions still go to the AI.
        assertNull(VoiceCommands.match("can you take a picture of the moon and tell me how far away it is from the earth tonight"))
    }

    @Test fun reminderSlotsBecomeATime() {
        val now = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply { set(2026, 10, 28, 14, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val m = VoiceCommands.match("remind me at 5 to call Alex")!!
        // "at 5" at 14:00 is the next five o'clock: 17:00 today.
        assertEquals(now + 3 * 3600_000L, Reminders.at(m.slots, now, utc))
        val t = VoiceCommands.match("remind me tomorrow at 9 am to water the plants")!!
        assertEquals(now + 19 * 3600_000L, Reminders.at(t.slots, now, utc))
        assertEquals(null, VoiceCommands.match("remind me at 25 to do it")?.takeIf { it.id == "rem.set" })
    }

    @Test fun featureFunctionsShareTheOneToolAndEachGivesKnownCommands() {
        assertEquals(18, FeatureFns.FUNCTIONS.size)
        assertEquals(FeatureFns.names.size, FeatureFns.names.toSet().size)
        assertTrue(FeatureFns.names.none { it in FnCalls.names })
        val body = Json.parse(AiWire.geminiBody(FnCalls.toolsPrompt("English"), listOf(AiTurn(true, "hi")), null, tools = true)) as Map<*, *>
        val tools = body["tools"] as List<*>
        assertEquals(1, tools.size)
        val decls = ((tools[0] as Map<*, *>)["functionDeclarations"] as List<*>).map { (it as Map<*, *>)["name"] as String }
        assertEquals(15 + 18, decls.size)
        assertEquals(decls.size, decls.toSet().size)
        assertEquals(FnCalls.names + FeatureFns.names, decls)
        assertEquals(decls, AiWire.GEMINI_FUNCTIONS.map { it["name"] })
        // The streamed request carries the same single tool.
        val stream = Json.parse(AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY12345", "gemini-3.5-flash", "S", listOf(AiTurn(true, "hi")), tools = true).body) as Map<*, *>
        assertEquals(1, (stream["tools"] as List<*>).size)
        val minimal = mapOf(
            "memory" to mapOf("action" to "recall", "question" to "room number"), "parking" to mapOf("action" to "find"),
            "reminder" to mapOf("action" to "set", "text" to "oven", "in_minutes" to 20), "look_with_me" to mapOf("on" to true),
            "notifications" to mapOf("action" to "who"), "meeting" to mapOf("action" to "summary"), "task_guide" to mapOf("action" to "start", "task" to "tie a tie"),
            "find_in_view" to mapOf("thing" to "door"), "read_label" to emptyMap(), "document" to mapOf("action" to "ask", "question" to "who signed"),
            "briefing" to mapOf("part" to "all"), "sound_alerts" to mapOf("on" to false), "inspection_log" to mapOf("action" to "add", "note" to "crack"),
            "find_glasses" to emptyMap(), "location" to mapOf("action" to "navigate", "place" to "the library"), "identify" to mapOf("what" to "money"),
            "reply_helper" to mapOf("action" to "say", "choice" to 2), "save_clip" to emptyMap(),
        )
        assertEquals(FeatureFns.names.toSet(), minimal.keys)
        minimal.forEach { (n, args) ->
            val ms = FnCalls.toMatches(FnCall(n, args))
            assertTrue(n, !ms.isNullOrEmpty())
            ms!!.forEach { m -> assertTrue("$n → ${m.id}", VoiceCommands.rule(m.id) != null || m.id in FeatureFns.EXTRA_IDS) }
        }
        // The dangerous ones are never offered to the model.
        assertTrue(FnCalls.toMatches(FnCall("memory", mapOf("action" to "forget_all"))) == null)
        assertTrue(FeatureFns.FUNCTIONS.none { Json.write(it).contains("forget_all") })
        assertTrue(FeatureFns.FUNCTIONS.none { (it["name"] as String).contains("sos") })
    }

    @Test fun featureCallsWithValues() {
        assertEquals(Match("rem.set", mapOf("what" to "call mom", "h" to "17", "m" to "30", "ampm" to "1", "day" to "tomorrow")),
            FnCalls.toMatch(FnCall("reminder", mapOf("action" to "set", "text" to "call mom", "hour" to 17L, "minute" to 30L, "tomorrow" to true))))
        assertEquals(Match("checkin.set", mapOf("dur" to "1800")), FnCalls.toMatch(FnCall("reminder", mapOf("action" to "check_in", "in_minutes" to 30.0))))
        assertEquals(Match("mem.save", mapOf("photo" to "1", "note" to "my bike")), FnCalls.toMatch(FnCall("memory", mapOf("action" to "save", "with_photo" to true, "text" to "my bike"))))
        assertEquals(Match("color.what"), FnCalls.toMatch(FnCall("identify", mapOf("what" to "colour"))))
        assertEquals(Match("tr.say_choice", mapOf("n" to "2")), FnCalls.toMatch(FnCall("reply_helper", mapOf("action" to "say", "choice" to 7))))
        assertNull(FnCalls.toMatches(FnCall("reminder", mapOf("action" to "set", "text" to "x"))))
        assertNull(FnCalls.toMatches(FnCall("reminder", mapOf("action" to "set", "text" to "x", "hour" to 30))))
        assertNull(FnCalls.toMatches(FnCall("find_in_view")))
        val plan = FnCalls.plan(listOf(FnCall("task_guide", mapOf("action" to "start"))))
        assertEquals("Which task should I walk you through?", plan.askBack)
        assertEquals("What should I remind you of?", FnCalls.missingQuestion(FnCall("reminder", mapOf("action" to "set"))))
        assertTrue(FnCalls.toolsPrompt("English").contains("call memory with action=recall"))
    }

    @Test fun recordingAMeetingAndForgettingEverythingNeedAYes() {
        assertTrue(VoiceCommands.rule("meet.start")!!.needsConfirm)
        assertTrue(VoiceCommands.rule("mem.forget_all")!!.needsConfirm)
        assertEquals("sys.yes", VoiceCommands.match("yes", CommandState(pendingConfirm = "meet.start"))?.id)
    }

    @Test fun everyNewHelpLabelIsInTheHelpList() {
        val help = VoiceCommands.helpText()
        listOf("Memory", "Places", "Reminders", "Seeing", "Notifications", "Meetings", "Guides", "Documents", "Briefing", "Safety", "Logs").forEach {
            assertTrue(it, help.contains("$it:"))
        }
        assertEquals(12, VoiceCommands.core.size)
    }
}
