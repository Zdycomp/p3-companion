package com.zdycomp.p3companion

/*
 * 4.2: Gemini function declarations for the features, sent in the same tool after the core ones (FnCalls), and how
 * a call becomes the same Match the offline matcher makes. 4.3.0: only the Advanced › Experiments features, each sent
 * only while its experiment is on ([forExperiments]); the cut features' functions are gone (33 → 12 by default).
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

    /** Each opt-in function and the experiment that sends it. */
    val OPT_IN: List<Pair<Experiment, Map<String, Any?>>> = listOf(
        Experiment.MEMORY to fn("memory", "The user's own memory store on the phone. save = remember what they said (text), or what they see (with_photo). " +
            "recall = answer a question about something they asked you to remember earlier (room numbers, where they put things). " +
            "list = say how many there are. forget_last = delete the newest entry.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("save", "recall", "list", "forget_last")),
                "text" to str("For save: the thing to remember, in the user's words."),
                "with_photo" to bool("For save: also take a glasses photo of what they see."),
                "question" to str("For recall: the user's question."),
            ), listOf("action"))),
        Experiment.PLACES to fn("parking", "Where the user parked or marked a spot: save the phone's location now, find it again (distance and direction), or walking directions back.",
            obj(linkedMapOf("action" to str(enum = listOf("save", "find", "directions"))), listOf("action"))),
        Experiment.PLACES to fn("location", "where = say the street address where the user is; navigate = open walking directions to 'place' in the maps app.",
            obj(linkedMapOf("action" to str(enum = listOf("where", "navigate")), "place" to str("For navigate.")), listOf("action"))),
        Experiment.INSPECTION_LOG to fn("inspection_log", "A job-site or home inspection log: add = photo plus note (and place) into the log; new = start a log named 'log'; export = share the report; count.",
            obj(linkedMapOf(
                "action" to str(enum = listOf("add", "new", "export", "count")),
                "log" to str("Log name, for new (and optionally add)."),
                "note" to str("For add: the note."),
            ), listOf("action"))),
        Experiment.SAVE_CLIP to fn("save_clip", "Save the last 30 seconds of the live view as a video in the gallery (live view must be open).", obj(linkedMapOf())),
        Experiment.FIND_TONE to fn("find_glasses", "Help find the glasses: play a loud tone through them when connected, or say where and when they were last seen.", obj(linkedMapOf())),
        Experiment.FLASHLIGHT to fn("set_flashlight", "Turn the phone's flashlight on or off. Leave 'on' out to toggle.", obj(linkedMapOf("on" to bool()))),
        Experiment.VOICE_MEMO to fn("record", "Start or stop an audio voice memo on the phone.", obj(linkedMapOf("on" to bool("true = start, false = stop.")), listOf("on"))),
    )

    /** Every opt-in declaration (for tests and the names list). */
    val FUNCTIONS: List<Map<String, Any?>> get() = OPT_IN.map { it.second }

    val names: List<String> get() = FUNCTIONS.map { it["name"] as String }

    /** The opt-in declarations for the experiments that are on, in order, each name once. */
    fun forExperiments(on: Set<Experiment>): List<Map<String, Any?>> = OPT_IN.filter { it.first in on }.map { it.second }.distinctBy { it["name"] }

    /** Extra lines for the voice-chat tools prompt, only when memory is offered. */
    fun promptLines(on: Set<Experiment>): String =
        if (Experiment.MEMORY in on) "- If the user asks about something they told you to remember earlier, call memory with action=recall.\n" else ""

    private fun s(c: FnCall, k: String): String? = (c.args[k] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    private fun b(c: FnCall, k: String): Boolean? = when (val v = c.args[k]) {
        is Boolean -> v
        is String -> when (v.trim().lowercase()) { "true", "on", "yes" -> true; "false", "off", "no" -> false; else -> null }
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
        "save_clip" -> one("clip.save")
        "look_with_me" -> b(c, "on")?.let { one(if (it) "look.start" else "look.stop") }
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
        "set_flashlight" -> {
            if (c.args.containsKey("on") && c.args["on"] != null && b(c, "on") == null) null
            else one("util.torch", mapOf("onoff" to when (b(c, "on")) { true -> "true"; false -> "false"; null -> "toggle" }))
        }
        // 4.3.0: only audio memos; recording video on the glasses was cut.
        "record" -> if ((s(c, "kind") ?: "audio") != "audio") null else b(c, "on")?.let { one(if (it) "rec.memo_start" else "rec.memo_stop") }
        else -> null
    }

    fun missingQuestion(c: FnCall): String? = when (c.name) {
        "memory" -> if (s(c, "action") == "recall") "What should I look up?" else "What should I remember?"
        "inspection_log" -> "What should the log be called?"
        "location" -> "Where to?"
        "record" -> "Start or stop the voice memo?"
        else -> null
    }
}
