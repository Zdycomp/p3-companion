package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // Seeing
        Row("clip that", "clip.save"),
        Row("save the last thirty seconds", "clip.save"),
        Row("save that", "glasses.live_snapshot", state = CommandState(liveViewOpen = true)),
        Row("look with me", "look.start"),
        Row("stop looking", "look.stop"),
        Row("find my glasses", "glasses.find"),
        Row("where are my glasses", "glasses.find"),
        Row("read the sign", "ai.read_text"),
        Row("blur faces on", "set.blur_faces", mapOf("onoff" to "true")),
        // Notifications, meetings, guides, documents
        // 4.2.2: only while a guide is open (otherwise the words go to the AI).
        // Briefing, calendar, sounds, logs, translation helper, the screen
        Row("log this", "log.add"),
        Row("log this in kitchen", "log.add", mapOf("log" to "kitchen")),
        Row("log leaking pipe under the sink", "log.add", mapOf("note" to "leaking pipe under the sink")),
        Row("start a new log called kitchen", "log.new", mapOf("log" to "kitchen")),
        Row("export the log", "log.export"),
        // The old meanings are kept.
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
        // 4.3.0: meetings, guides and page scans were cut; "stop recording" is the memo.
        assertEquals("rec.memo_stop", VoiceCommands.match("stop recording", CommandState(memoRecording = true))?.id)
        assertEquals("ai.read_text", VoiceCommands.match("read it", none)?.id)
        assertNull(VoiceCommands.match("next", none))
    }

    @Test fun longNotesAndRemindersAreStillCommands() {
        val long = "remember that the spare key is under the blue flower pot next to the back door of the garage"
        assertTrue(VoiceCommands.normalize(long).split(' ').size > VoiceCommands.MAX_WORDS)
        assertEquals("mem.save", VoiceCommands.match(long)?.id)
        // Long questions still go to the AI.
        assertNull(VoiceCommands.match("can you take a picture of the moon and tell me how far away it is from the earth tonight"))
    }

    // 4.3.0 (plan §2.5): the default request carries the 12 core functions; each experiment adds only its own.
    @Test fun featureFunctionsShareTheOneToolAndEachGivesKnownCommands() {
        assertEquals(12, FnCalls.FUNCTIONS.size)
        assertEquals(12, FnCalls.declarations(emptySet()).size)
        assertEquals(FeatureFns.names.toSet().size, FeatureFns.names.toSet().size)
        assertTrue(FeatureFns.names.none { it in FnCalls.names })
        val body = Json.parse(AiWire.geminiBody(FnCalls.toolsPrompt("English"), listOf(AiTurn(true, "hi")), null, tools = true)) as Map<*, *>
        val tools = body["tools"] as List<*>
        assertEquals(1, tools.size)
        val decls = ((tools[0] as Map<*, *>)["functionDeclarations"] as List<*>).map { (it as Map<*, *>)["name"] as String }
        assertEquals(FnCalls.names, decls)
        assertEquals(decls.size, decls.toSet().size)
        val all = FnCalls.declarations(Experiment.values().toSet()).map { it["name"] as String }
        assertEquals(all.size, all.toSet().size)
        assertEquals(FnCalls.names + FeatureFns.names.distinct(), all)
        // The streamed request carries the same single tool.
        val stream = Json.parse(AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY12345", "gemini-3.5-flash", "S", listOf(AiTurn(true, "hi")), tools = true).body) as Map<*, *>
        assertEquals(1, (stream["tools"] as List<*>).size)
        val minimal = mapOf(
            "memory" to mapOf("action" to "recall", "question" to "room number"), "parking" to mapOf("action" to "find"),
            "inspection_log" to mapOf("action" to "add", "note" to "crack"),
            "find_glasses" to emptyMap(), "location" to mapOf("action" to "navigate", "place" to "the library"), "save_clip" to emptyMap(),
        )
        minimal.forEach { (n, args) ->
            assertTrue(n, n in FeatureFns.names)
            val ms = FnCalls.toMatches(FnCall(n, args))
            assertTrue(n, !ms.isNullOrEmpty())
            ms!!.forEach { m -> assertTrue("$n → ${m.id}", VoiceCommands.rule(m.id) != null) }
        }
        // The dangerous ones are never offered to the model.
        assertTrue(FnCalls.toMatches(FnCall("memory", mapOf("action" to "forget_all"))) == null)
        assertTrue(FeatureFns.FUNCTIONS.none { Json.write(it).contains("forget_all") })
        assertTrue(FeatureFns.FUNCTIONS.none { (it["name"] as String).contains("sos") })
    }

    @Test fun featureCallsWithValues() {
        assertEquals(Match("mem.save", mapOf("photo" to "1", "note" to "my bike")), FnCalls.toMatch(FnCall("memory", mapOf("action" to "save", "with_photo" to true, "text" to "my bike"))))
        // 4.3.0: reminders, identify, the reply helper, find in view and task guides were cut: unknown calls give nothing.
        assertNull(FnCalls.toMatches(FnCall("reminder", mapOf("action" to "set", "text" to "x", "hour" to 9))))
        assertNull(FnCalls.toMatches(FnCall("find_in_view")))
        assertTrue(FnCalls.toolsPrompt("English", setOf(Experiment.MEMORY)).contains("call memory with action=recall"))
        assertFalse(FnCalls.toolsPrompt("English").contains("call memory"))
    }

    @Test fun recordingAMeetingAndForgettingEverythingNeedAYes() {
        assertTrue(VoiceCommands.rule("mem.forget_all")!!.needsConfirm)
        assertEquals("sys.yes", VoiceCommands.match("yes", CommandState(pendingConfirm = "mem.forget_all"))?.id)
    }

    @Test fun everyNewHelpLabelIsInTheHelpList() {
        val help = VoiceCommands.helpText()
        // 4.3.0: reminders, notifications, meetings, guides, documents, the briefing and SOS were cut.
        listOf("Memory", "Places", "Seeing", "Logs").forEach {
            assertTrue(it, help.contains("$it:"))
        }
        assertEquals(12, VoiceCommands.core.size)
    }
}
