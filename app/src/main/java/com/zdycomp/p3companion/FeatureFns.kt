package com.zdycomp.p3companion

/*
 * 4.2: Gemini function declarations for the new features, sent as a second tool next to the 15 of
 * docs/SIMPLE-COMMANDS.md §2.2 (FnCalls), and how a call becomes the same Match the offline matcher makes.
 * The model only names a function; CommandRunner and FeatureRunner do the work, with the same spoken yes
 * (deleting all memories and recording a meeting are never offered to the model: they stay spoken commands).
 * Pure Kotlin, JVM-tested.
 */
object FeatureFns {

    private fun obj(props: Map<String, Any?>, required: List<String> = emptyList()): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "object", "properties" to props).apply { if (required.isNotEmpty()) put("required", required) }

    private fun str(desc: String? = null, enum: List<String>? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "string").apply { desc?.let { put("description", it) }; enum?.let { put("enum", it) } }

    private fun int(min: Int, max: Int, desc: String? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "integer", "minimum" to min, "maximum" to max).apply { desc?.let { put("description", it) } }

    private fun bool(desc: String? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "boolean").apply { desc?.let { put("description", it) } }

    private fun fn(name: String, desc: String, params: Map<String, Any?>) =
        linkedMapOf<String, Any?>("name" to name, "description" to desc, "parameters" to params)

    val FUNCTIONS: List<Map<String, Any?>> = listOf(
        fn("memory", "The user's own memory store on the phone. save = remember what they said (text), or what they see (with_photo). " +
            "recall = answer a question about something they asked you to remember earlier (room numbers, where they put things). " +
            "list = open the list. forget_last = delete the newest entry.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("save", "recall", "list", "forget_last")),
                "text" to str("For save: the thing to remember, in the user's words."),
                "with_photo" to bool("For save: also take a glasses photo of what they see."),
                "question" to str("For recall: the user's question."),
            ), listOf("action"))),
        fn("parking", "Where the user parked or marked a spot: save the phone's location now, find it again (distance and direction), or walking directions back.",
            obj(linkedMapOf("action" to str(enum = listOf("save", "find", "directions"))), listOf("action"))),
        fn("reminder", "Spoken reminders through the glasses. set needs text and either in_minutes or hour+minute (24-hour). list = what's coming up. " +
            "check_in = ask the user if they are OK after in_minutes. cancel_last = cancel the newest reminder.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("set", "list", "check_in", "cancel_last")),
                "text" to str("What to remind them of."),
                "in_minutes" to int(1, 10_080),
                "hour" to int(0, 23), "minute" to int(0, 59),
                "tomorrow" to bool(),
            ), listOf("action"))),
        fn("save_clip", "Save the last 30 seconds of the live view as a video in the gallery (live view must be open).", obj(linkedMapOf())),
        fn("look_with_me", "Start or stop a 'look with me' session: each voice question then carries the newest live picture from the glasses.",
            obj(linkedMapOf("on" to bool()), listOf("on"))),
        fn("notifications", "The phone's notifications from the user's VIP apps and people (read only; never reply). read = read the new ones, who = who messaged, pause or resume reading them aloud.",
            obj(linkedMapOf("action" to str(enum = listOf("read", "who", "pause", "resume"))), listOf("action"))),
        fn("meeting", "The meeting recorder. stop = stop and summarise the recording; summary = speak the last meeting's summary. (Starting a recording is only done when the user says 'record this meeting'.)",
            obj(linkedMapOf("action" to str(enum = listOf("stop", "summary"))), listOf("action"))),
        fn("task_guide", "A spoken step-by-step guide. start needs the task. next, back, repeat, left (how many steps left), check (photo: does this look right), stop.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("start", "next", "back", "repeat", "left", "check", "stop")),
                "task" to str("For start: the task, e.g. 'replacing a faucet cartridge'."),
            ), listOf("action"))),
        fn("find_in_view", "Take a glasses photo and say where a thing is, as a clock direction (12 = straight ahead).",
            obj(linkedMapOf("thing" to str("What to look for, e.g. 'the exit sign'.")), listOf("thing"))),
        fn("read_label", "Take a sharp photo of a product label and read name, ingredients, allergens, expiry and directions.", obj(linkedMapOf())),
        fn("document", "The multi-page document reader. start = begin scanning pages; page = add the next page; done = finish and transcribe; read = read it aloud; summary; ask = answer 'question' from it.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("start", "page", "done", "read", "summary", "ask")),
                "question" to str("For ask."),
            ), listOf("action"))),
        fn("briefing", "A short spoken briefing: all = the daily briefing; next_event = the next calendar event; today = today's calendar.",
            obj(linkedMapOf("part" to str(enum = listOf("all", "next_event", "today"))), listOf("part"))),
        fn("sound_alerts", "Listen for smoke and CO alarm patterns, sirens and repeated beeps with the phone's mic, and alert the user (not a certified safety device).",
            obj(linkedMapOf("on" to bool()), listOf("on"))),
        fn("inspection_log", "A job-site or home inspection log: add = photo plus note (and place) into the log; new = start a log named 'log'; export = share the report; count.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("add", "new", "export", "count")),
                "log" to str("Log name, for new (and optionally add)."),
                "note" to str("For add: the note."),
            ), listOf("action"))),
        fn("find_glasses", "Help find the glasses: play a loud tone through them when connected, or say where and when they were last seen.", obj(linkedMapOf())),
        fn("location", "where = say the street address where the user is; navigate = open walking directions to 'place' in the maps app.",
            obj(linkedMapOf("action" to str(enum = listOf("where", "navigate")), "place" to str("For navigate.")), listOf("action"))),
        fn("identify", "Identify something in view: money (bills and coins), colour (offline), pattern, people (count people ahead, offline, never who they are), detailed (a detailed description).",
            obj(linkedMapOf("what" to str(enum = listOf("money", "colour", "pattern", "people", "detailed"))), listOf("what"))),
        fn("reply_helper", "During conversation translation: suggest two short replies in the target language, or say one of them aloud (choice 1 or 2).",
            obj(linkedMapOf("action" to str(enum = listOf("suggest", "say")), "choice" to int(1, 2)), listOf("action"))),
    )

    val names: List<String> get() = FUNCTIONS.map { it["name"] as String }

    /** Extra lines for the voice-chat tools prompt. */
    const val PROMPT_LINES = "- If the user asks about something they told you to remember earlier, call memory with action=recall.\n" +
        "- For questions about what they see, prefer find_in_view, read_label or identify when one fits, else take_photo.\n"

    private fun s(c: FnCall, k: String): String? = (c.args[k] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    private fun b(c: FnCall, k: String): Boolean? = when (val v = c.args[k]) {
        is Boolean -> v
        is String -> when (v.trim().lowercase()) { "true", "on", "yes" -> true; "false", "off", "no" -> false; else -> null }
        else -> null
    }
    private fun n(c: FnCall, k: String): Long? = when (val v = c.args[k]) {
        is Long -> v
        is Int -> v.toLong()
        is Double -> if (v == Math.floor(v) && !v.isInfinite()) v.toLong() else null
        is String -> v.trim().toLongOrNull()
        else -> null
    }

    private fun one(id: String, slots: Map<String, String> = emptyMap()) = listOf(Match(id, slots))

    /** The command(s) a feature call means, or null when a value is missing or unknown (the app asks back). */
    fun toMatches(c: FnCall): List<Match>? = when (c.name) {
        "memory" -> when (s(c, "action")) {
            "save" -> when {
                b(c, "with_photo") == true -> one("mem.save", buildMap { put("photo", "1"); s(c, "text")?.let { put("note", it) } })
                s(c, "text") != null -> one("mem.save", mapOf("note" to s(c, "text")!!))
                else -> null
            }
            "recall" -> s(c, "question")?.let { one("mem.ask", mapOf("q" to it)) }
            "list" -> one("mem.list")
            "forget_last" -> one("mem.forget_last")
            else -> null
        }
        "parking" -> when (s(c, "action")) {
            "save" -> one("park.save", mapOf("kind" to "parking"))
            "find" -> one("park.find")
            "directions" -> one("park.directions")
            else -> null
        }
        "reminder" -> when (s(c, "action")) {
            "set" -> {
                val text = s(c, "text")
                val mins = n(c, "in_minutes")
                val h = n(c, "hour"); val m = n(c, "minute")
                when {
                    text == null -> null
                    mins != null -> if (mins in 1..10_080) one("rem.set", mapOf("what" to text, "dur" to (mins * 60).toString())) else null
                    h != null && h in 0..23 && (m ?: 0) in 0..59 -> one("rem.set", buildMap {
                        put("what", text); put("h", h.toString()); put("m", (m ?: 0).toString()); put("ampm", "1")
                        if (b(c, "tomorrow") == true) put("day", "tomorrow")
                    })
                    else -> null
                }
            }
            "list" -> one("rem.upcoming")
            "check_in" -> n(c, "in_minutes")?.takeIf { it in 1..1_440 }?.let { one("checkin.set", mapOf("dur" to (it * 60).toString())) }
            "cancel_last" -> one("rem.cancel")
            else -> null
        }
        "save_clip" -> one("clip.save")
        "look_with_me" -> b(c, "on")?.let { one(if (it) "look.start" else "look.stop") }
        "notifications" -> when (s(c, "action")) {
            "read" -> one("notif.read"); "who" -> one("notif.who"); "pause" -> one("notif.pause"); "resume" -> one("notif.resume")
            else -> null
        }
        "meeting" -> when (s(c, "action")) { "stop" -> one("meet.stop"); "summary" -> one("meet.summary"); else -> null }
        "task_guide" -> when (s(c, "action")) {
            "start" -> s(c, "task")?.let { one("guide.start", mapOf("task" to it)) }
            "next" -> one("guide.next"); "back" -> one("guide.back"); "repeat" -> one("guide.repeat"); "left" -> one("guide.left")
            "check" -> one("guide.check"); "stop" -> one("guide.stop")
            else -> null
        }
        "find_in_view" -> s(c, "thing")?.let { one("ai.find", mapOf("thing" to it)) }
        "read_label" -> one("ai.label")
        "document" -> when (s(c, "action")) {
            "start" -> one("doc.start"); "page" -> one("doc.page"); "done" -> one("doc.done"); "read" -> one("doc.read"); "summary" -> one("doc.summary")
            "ask" -> s(c, "question")?.let { one("doc.ask", mapOf("q" to it)) }
            else -> null
        }
        "briefing" -> when (s(c, "part") ?: "all") { "all" -> one("brief.run"); "next_event" -> one("cal.next"); "today" -> one("cal.today"); else -> null }
        "sound_alerts" -> b(c, "on")?.let { one(if (it) "sound.on" else "sound.off") }
        "inspection_log" -> when (s(c, "action")) {
            "add" -> one("log.add", buildMap { s(c, "log")?.let { put("log", it) }; s(c, "note")?.let { put("note", it) } })
            "new" -> s(c, "log")?.let { one("log.new", mapOf("log" to it)) }
            "export" -> one("log.export"); "count" -> one("log.count")
            else -> null
        }
        "find_glasses" -> one("glasses.find")
        "location" -> when (s(c, "action")) {
            "where" -> one("loc.where")
            "navigate" -> s(c, "place")?.let { one("nav.to", mapOf("place" to it)) }
            else -> null
        }
        "identify" -> when (s(c, "what")) {
            "money" -> one("ai.money"); "colour", "color" -> one("color.what"); "pattern" -> one("color.pattern")
            "people" -> one("people.ahead"); "detailed" -> one("ai.detailed")
            else -> null
        }
        "reply_helper" -> when (s(c, "action")) {
            "suggest" -> one("tr.suggest")
            "say" -> one("tr.say_choice", mapOf("n" to ((n(c, "choice") ?: 1).coerceIn(1, 2)).toString()))
            else -> null
        }
        else -> null
    }

    /** Command ids that only a feature call or a state word makes (no rule of their own). */
    val EXTRA_IDS = setOf("doc.read", "doc.ask")

    fun missingQuestion(c: FnCall): String? = when (c.name) {
        "memory" -> if (s(c, "action") == "recall") "What should I look up?" else "What should I remember?"
        "reminder" -> if (s(c, "text") == null) "What should I remind you of?" else "When should I remind you?"
        "task_guide" -> "Which task should I walk you through?"
        "find_in_view" -> "What should I look for?"
        "document" -> "What would you like to know about the document?"
        "inspection_log" -> "What should the log be called?"
        "location" -> "Where to?"
        else -> null
    }
}
