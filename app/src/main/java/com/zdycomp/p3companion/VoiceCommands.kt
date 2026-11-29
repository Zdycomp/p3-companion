package com.zdycomp.p3companion

import java.util.Locale

/*
 * Offline voice commands (docs/VOICE-COMMANDS.md). Every finished voice-chat sentence goes through
 * [VoiceCommands.match] before the AI; a hit is handled on the phone in a few milliseconds, a miss
 * (null) goes to the AI exactly as before. Pure Kotlin with no android.* imports, so the JVM tests
 * run exactly the code the app runs.
 */

/** What the matcher needs to know about the app right now. Same text + same state = same answer. */
data class CommandState(
    val memoRecording: Boolean = false,
    val videoRecording: Boolean = false,
    val liveViewOpen: Boolean = false,
    /** Command id waiting for a spoken yes or no, or null. */
    val pendingConfirm: String? = null,
    /** 4.2: a meeting is being recorded ("stop recording" ends it). */
    val meetingRecording: Boolean = false,
    /** 4.2: a step-by-step guide is open ("next", "back"). */
    val guideActive: Boolean = false,
    /** 4.2: pages are being scanned ("next", "done"). */
    val docScanning: Boolean = false,
    /** 4.2: a scanned document is ready ("read it"). */
    val docReady: Boolean = false,
)

/** A recognised command and its slots (numbers, languages, on/off…), all as strings. */
data class Match(val id: String, val slots: Map<String, String> = emptyMap())

/**
 * One command: its patterns (anchored to the whole normalized sentence), the phrase shown in the
 * help list, and whether it needs a spoken yes or the internet. [slots] turns a regex match into
 * slots, or returns null to reject it (an alarm for 25 o'clock).
 */
class Rule(
    val id: String,
    val tier: Int,
    val patterns: List<Regex>,
    val helpLabel: String,
    val group: String,
    val needsConfirm: Boolean = false,
    val needsNet: Boolean = false,
    /** 4.0: one of the simple core commands people are taught (docs/SIMPLE-COMMANDS.md §1). */
    val core: Boolean = false,
    /** 4.2.2: heard only while a step-by-step guide is open (otherwise the words go to the AI). */
    val onlyInGuide: Boolean = false,
    val slots: (MatchResult, String) -> Map<String, String>? = { _, _ -> emptyMap() },
)

object VoiceCommands {

    const val P0 = 0
    const val P2 = 2
    const val P3 = 3
    const val P4 = 4

    /** Longer sentences are questions for the AI; only P0 and "how do you say…" are tried. */
    const val MAX_WORDS = 14

    // ---------------- normalize ----------------

    private val CONTRACTIONS = listOf(
        "what's" to "what is", "i'm" to "i am", "don't" to "do not", "it's" to "it is", "that's" to "that is",
        "i'd" to "i would", "where's" to "where is", "how's" to "how is", "can't" to "cannot", "doesn't" to "does not",
        "let's" to "let us", "today's" to "today", "phone's" to "phone", "glasses'" to "glasses",
    )

    private val SMALL = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )
    private val UNITS = setOf("second", "seconds", "sec", "secs", "minute", "minutes", "min", "mins", "hour", "hours")

    private val LEADING = listOf(
        "hey glasses", "hey p3", "i would like to", "i want to", "go ahead and", "can you", "could you", "would you",
        "will you", "hey", "ok", "okay", "please", "just", "p3",
    )
    private val TRAILING = listOf("thank you", "for me", "right now", "please", "thanks", "now")

    private val CONTRACTION_RX = CONTRACTIONS.map { (a, b) -> Regex("\\b" + Regex.escape(a) + "(?![a-z])") to b }
    private val NOT_WORD = Regex("[^a-z0-9: ]")
    private val SPACES = Regex("\\s+")
    private val STOP_RECORDING = Regex("^(?:stop|end|finish) (?:the )?recording$")
    private val START_RECORDING = Regex("^(?:start|begin) recording$")
    private val SAVE_WORDS = Regex("^(?:save|snapshot|save it|save this|save that|take a snapshot)$")

    /** Lower case, contractions expanded, punctuation gone (":" kept for 6:30), number words as digits, politeness stripped. */
    fun normalize(raw: String): String {
        var s = raw.lowercase(Locale.ROOT).trim().replace('’', '\'').replace('‘', '\'')
        if (s.indexOf('\'') >= 0) for ((rx, b) in CONTRACTION_RX) s = rx.replace(s, b)
        s = SPACES.replace(NOT_WORD.replace(s, " "), " ").trim()
        s = numbers(s)
        var changed = true
        while (changed) {
            changed = false
            for (w in LEADING) if (s.startsWith("$w ") && s.length > w.length + 1) { s = s.substring(w.length + 1).trim(); changed = true }
            for (w in TRAILING) if (s.endsWith(" $w") && s.length > w.length + 1) { s = s.substring(0, s.length - w.length - 1).trim(); changed = true }
        }
        return SPACES.replace(s, " ").trim()
    }

    private fun numbers(text: String): String {
        var s = " $text "
        s = s.replace(" half an hour ", " 30 minutes ").replace(" half a minute ", " 30 seconds ")
            .replace(" a couple of ", " 2 ").replace(" o clock ", " ")
        val words = s.trim().split(' ').filter { it.isNotEmpty() }
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            val w = words[i]
            val next = words.getOrNull(i + 1)
            when {
                w in TENS -> {
                    val unit = next?.let { SMALL[it] }
                    if (unit != null && unit in 1..9) { out += (TENS.getValue(w) + unit).toString(); i += 2; continue }
                    out += TENS.getValue(w).toString()
                }
                w in SMALL -> out += SMALL.getValue(w).toString()
                (w == "a" || w == "an") && next != null && next in UNITS -> out += "1"
                else -> out += w
            }
            i++
        }
        return out.joinToString(" ")
    }

    // ---------------- slots ----------------

    private val LANG_ALIASES: List<Pair<String, String>> = run {
        val list = mutableListOf<Pair<String, String>>()
        Languages.all.forEach { l ->
            val n = l.name.lowercase(Locale.ROOT).replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ").trim()
            list += n to l.name
        }
        list += "mandarin chinese" to "Chinese (Mandarin)"
        list += "mandarin" to "Chinese (Mandarin)"
        list += "chinese" to "Chinese (Mandarin)"
        list += "tagalog" to "Filipino"
        list += "brazilian portuguese" to "Portuguese"
        list += "brazilian" to "Portuguese"
        list += "american english" to "English"
        list += "british english" to "English"
        list.distinctBy { it.first }.sortedByDescending { it.first.length }
    }
    private val LANG_NAME = LANG_ALIASES.toMap()
    private val LANG = LANG_ALIASES.joinToString("|") { Regex.escape(it.first) }

    /** The app's language name for a spoken one ("mandarin" → "Chinese (Mandarin)"), or null. */
    fun language(spoken: String?): String? = spoken?.let { LANG_NAME[it.trim().lowercase(Locale.ROOT)] }

    private const val SECS = "(?: ?(?:s|sec|secs|second|seconds))?"
    private const val UNIT = "(?:h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds)"
    private const val DUR = "(?<dur>\\d+ ?$UNIT(?:(?: and)? \\d+ ?$UNIT)*)"
    private const val TIME = "(?<h>\\d{1,2})(?::(?<m>\\d{2})| (?<m2>\\d{2}))?(?: ?(?<ap>am|pm|a m|p m|in the morning|in the evening|in the afternoon|at night|tonight))?"
    private const val PHOTO = "(?:photo|picture|pic|pick|shot)"
    private const val TABS = "import|imports|downloads|transfer|gallery|photos|pictures|album|glasses|device|camera|assistant|ai|chat|settings|options|preferences"

    /** "1 hour 30 minutes" → 5400. */
    fun seconds(dur: String): Int {
        var total = 0L
        Regex("(\\d+) ?([a-z]+)").findAll(dur).forEach { m ->
            val n = m.groupValues[1].toLong()
            val u = m.groupValues[2]
            total += when {
                u.startsWith("h") -> n * 3600
                u.startsWith("m") -> n * 60
                else -> n
            }
        }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun g(m: MatchResult, name: String): String? = runCatching { m.groups[name]?.value }.getOrNull()

    private fun tabOf(word: String): String = when (word) {
        "import", "imports", "downloads", "transfer" -> "IMPORT"
        "gallery", "photos", "pictures", "album" -> "GALLERY"
        "glasses", "device", "camera" -> "GLASSES"
        "assistant", "ai", "chat" -> "ASSISTANT"
        else -> "SETTINGS"
    }

    private fun onOff(word: String?): String = when (word) {
        "on", "enable", "start" -> "true"
        "off", "disable", "stop" -> "false"
        else -> "toggle"
    }

    /** Takes the phrase in the recognizer's own spelling when it can be found in the raw text. */
    private fun rawSpelling(raw: String, phrase: String): String {
        val words = phrase.split(' ').filter { it.isNotEmpty() }.map { Regex.escape(it) }
        val m = Regex(words.joinToString("[^A-Za-z0-9]+"), RegexOption.IGNORE_CASE).find(raw)
        return m?.value ?: phrase
    }

    private fun r(vararg p: String) = p.map { Regex("^$it$") }

    private val VOLUME_UP = Regex("^(?:volume up|louder|turn it up|turn up the volume|turn the volume up|increase (?:the )?volume|raise (?:the )?volume|speak up|more volume)$")

    // ---------------- 4.2 feature rules (docs/FEATURE-RESEARCH.md §b, docs/VOICE-COMMANDS.md §4.2) ----------------

    /** Clock-time slots like util.alarm's: "h" in 24-hour time, "m", "ampm" = "1" when said. Null for 25 o'clock. */
    private fun timeSlots(m: MatchResult): Map<String, String>? {
        var h = g(m, "h")?.toIntOrNull() ?: return null
        val min = (g(m, "m") ?: g(m, "m2"))?.toIntOrNull() ?: 0
        val ap = g(m, "ap")
        if (h > 23 || min > 59) return null
        val pm = ap != null && (ap.startsWith("p") || ap.contains("evening") || ap.contains("afternoon") || ap.contains("night"))
        val am = ap != null && !pm
        if ((am || pm) && (h == 0 || h > 12)) return null
        if (pm && h < 12) h += 12
        if (am && h == 12) h = 0
        return mapOf("h" to h.toString(), "m" to min.toString(), "ampm" to if (ap != null) "1" else "0")
    }

    private fun remindSlots(m: MatchResult, raw: String): Map<String, String>? {
        val what = g(m, "what")?.trim()?.removePrefix("to ")?.trim().orEmpty()
        if (what.isEmpty()) return null
        val base = HashMap<String, String>()
        base["what"] = rawSpelling(raw, what)
        g(m, "day")?.let { base["day"] = it }
        val dur = g(m, "dur")
        if (dur != null) { val s = seconds(dur); if (s <= 0) return null; base["dur"] = s.coerceAtMost(7 * 24 * 3600).toString(); return base }
        base.putAll(timeSlots(m) ?: return null)
        return base
    }

    /** "this", "that", "it" alone: a photo memory rather than a spoken note. */
    private val THIS_ONLY = setOf("this", "that", "it", "this place", "this spot", "this 1", "what i see", "what i am looking at")

    private val featureEarly: List<Rule> = listOf(
        // Places: parking and bookmarks (#2), before the memory and find rules.
        Rule("park.directions", P2, r(
            "(?:take|walk|lead|bring) me (?:back )?to (?:my |the )?car", "(?:navigate|directions|walking directions) (?:back )?to (?:my |the )?car",
        ), "take me to my car", "Places"),
        Rule("park.find", P2, r(
            "where did i park(?: my car| the car)?", "where (?:is|did i leave) (?:my|the) car", "find (?:my|the) car", "how far (?:away )?is (?:my|the) car",
            "where is (?:my |the )?(?:parking spot|spot i marked|marked spot|place i marked)",
        ), "where did I park", "Places"),
        Rule("park.save", P2, r(
            "i (?:just )?parked(?: here| the car| my car)?(?: here)?", "(?:remember|save|mark) where i parked", "(?:save|mark|remember) (?:my |the )?(?:parking|parking spot|car)(?: here| location)?",
            "(?<spot>mark|save|pin) (?:this|my|the) (?:spot|place|location)",
        ), "I parked here", "Places") { m, _ -> mapOf("kind" to if (g(m, "spot") != null) "place" else "parking") },
        // Find my glasses (#17), before "find …".
        Rule("glasses.find", P2, r(
            "(?:find|ring|locate) (?:my |the )?glasses", "where (?:are|did i (?:leave|put)) (?:my |the )?glasses", "(?:i )?(?:lost|cannot find) (?:my |the )?glasses",
        ), "find my glasses", "Glasses"),

        // Memory (#1)
        Rule("mem.forget_all", P2, r(
            "forget (?:all (?:my |the |your )?memories|everything(?: you remember)?)", "(?:delete|erase|clear|wipe) (?:all )?(?:my |the |your )?memories",
        ), "forget all memories", "Memory", needsConfirm = true),
        // 4.2.2: asks for a spoken yes first, naming what it would forget.
        Rule("mem.forget_last", P2, r("forget (?:that|it|the last (?:1|memory|note))", "(?:delete|remove) (?:the |my )?last memory"),
            "forget that", "Memory", needsConfirm = true),
        Rule("mem.list", P2, r(
            "what do you remember", "(?:list|show|open|read)(?: me)? (?:all )?(?:my |the |your )?memories", "memories",
        ), "show my memories", "Memory"),
        Rule("mem.ask", P2, r(
            "(?:ask|search|check) (?:my |the )?memor(?:y|ies)(?: for| about)? (?<q>.+)", "do you remember (?<q>.+)",
            "what did i (?:tell you|say|ask you to remember) about (?<q>.+)", "where did i (?:put|leave|keep|store) (?<q>.+)",
            "what do you remember about (?<q>.+)", "when did i (?<q>.+)",
        ), "ask my memory where my keys are", "Memory") { m, raw -> mapOf("q" to rawSpelling(raw, g(m, "q")?.trim()?.ifEmpty { null } ?: return@Rule null)) },
        Rule("mem.save", P2, r(
            "remember (?:that )?(?<note>.+)", "(?:make a |take a )?note that (?<note>.+)", "keep in mind (?:that )?(?<note>.+)",
        ), "remember that my room is 412", "Memory") { m, raw ->
            val note = g(m, "note")?.trim().orEmpty()
            if (note.isEmpty()) null else if (note in THIS_ONLY) mapOf("photo" to "1") else mapOf("note" to rawSpelling(raw, note))
        },

        // Reminders and check-ins (#3, #18)
        Rule("rem.set", P2, r(
            "remind me in $DUR (?:to )?(?<what>.+)", "remind me (?<what>.+?) in $DUR",
            "remind me (?<day>tomorrow) at $TIME (?:to )?(?<what>.+)", "remind me (?<what>.+?) (?<day>tomorrow) at $TIME",
            "remind me at $TIME (?:to )?(?<what>.+)", "remind me (?<what>.+?) at $TIME",
            "(?:set|add) (?:a )?reminder (?:in|for) $DUR (?:to )?(?<what>.+)",
        ), "remind me in 20 minutes to check the oven", "Reminders") { m, raw -> remindSlots(m, raw) },
        Rule("rem.upcoming", P3, r(
            "what is coming up", "what are my reminders", "(?:any|list|read|show)(?: me)? (?:my )?reminders", "what reminders do i have", "reminders",
        ), "what's coming up", "Reminders"),
        Rule("rem.cancel", P2, r("(?:cancel|delete|remove) (?:the |my )?(?:last |latest |next )?reminder"), "cancel the last reminder", "Reminders"),
        Rule("checkin.set", P2, r(
            "check (?:on|in on) me in $DUR", "check in (?:with me )?in $DUR", "(?:start|set) (?:a )?check ?in(?: timer)? (?:for|in) $DUR",
        ), "check on me in 30 minutes", "Safety") { m, _ ->
            val s = seconds(g(m, "dur") ?: return@Rule null)
            if (s <= 0) null else mapOf("dur" to s.coerceAtMost(24 * 3600).toString())
        },
        Rule("checkin.ok", P2, r("i am (?:ok|okay|fine|alright|all right|good)", "(?:all good|i am safe)"), "I'm OK", "Safety"),
        // 4.2.2: only "SOS" or "send SOS" ("I need help" or "emergency" in a sentence started it by mistake).
        Rule("sos.start", P2, r("sos", "(?:send|start) (?:an |the |my )?sos"),
            "SOS", "Safety"),

        // "Save that" clip (#13): the last 30 s of live view ("save that" alone stays the snapshot in live view).
        Rule("clip.save", P2, r(
            "clip (?:that|it|this)", "save (?:a |the |that )?(?:video )?clip", "save the last (?:30 seconds|half minute|minute)(?: of (?:the )?video)?",
            "(?:make|take) a clip(?: of that)?",
        ), "clip that", "Camera"),

        // Look with me (#4)
        Rule("look.start", P2, r(
            "(?:start )?look(?:ing)? with me", "see what i see", "watch with me", "(?:start|turn on) look with me", "look with me on",
        ), "look with me", "Seeing"),
        Rule("look.stop", P2, r("stop looking(?: with me)?", "(?:stop|end|turn off) look(?:ing)? with me", "look with me off"), "stop looking", "Seeing"),

        // Notifications (#5)
        Rule("notif.read", P2, r(
            "read (?:my |the )?(?:notifications|messages|new messages)", "(?:any|do i have any) (?:new )?(?:messages|notifications)",
        ), "read my notifications", "Notifications"),
        Rule("notif.who", P2, r("who (?:messaged|texted|wrote to|emailed) me", "who (?:has )?(?:messaged|texted) me"), "who messaged me", "Notifications"),
        Rule("notif.pause", P2, r(
            "(?:pause|mute|stop reading|silence) (?:my |the )?notifications", "notifications (?:off|paused)", "do not disturb",
        ), "pause notifications", "Notifications"),
        Rule("notif.resume", P2, r(
            "(?:resume|unmute|start reading) (?:my |the )?notifications", "notifications on", "read notifications again",
        ), "resume notifications", "Notifications"),

        // Meeting recorder (#6): asks for a spoken yes that everyone agreed (consent).
        Rule("meet.stop", P2, r(
            "(?:stop|end|finish) (?:the |this )?meeting(?: recording)?", "stop recording (?:the |this )?(?:meeting|conversation)",
        ), "stop the meeting recording", "Meetings"),
        Rule("meet.summary", P2, r(
            "(?:summari[sz]e|sum up) (?:the |this |that |my |last )?meeting", "(?:read|what is) (?:the )?meeting summary", "what were the action items",
            "what was decided(?: in the meeting)?",
        ), "summarize the meeting", "Meetings"),
        Rule("meet.start", P2, r(
            "record (?:this|the|our|a) (?:meeting|conversation|lecture|class|discussion)", "(?:start|begin) (?:a |the )?meeting(?: recording| recorder)?",
            "(?:start|begin) recording (?:the |this |our )?(?:meeting|conversation|lecture)", "meeting recorder(?: on)?",
        ), "record this meeting", "Meetings", needsConfirm = true),

        // Task guide (#7)
        Rule("guide.stop", P2, r("(?:stop|end|cancel|quit|exit) (?:the )?(?:guide|guiding|walkthrough|steps)"), "stop the guide", "Guides"),
        Rule("guide.next", P2, r("next step", "(?:go to the )?next step", "step done", "(?:i am )?done with (?:this|that) step"), "next step", "Guides"),
        Rule("guide.back", P2, r("previous step", "go back a step", "(?:the )?step before", "back a step"), "previous step", "Guides"),
        Rule("guide.repeat", P2, r("repeat (?:the |that |this )?step", "what (?:is|was) the (?:current )?step", "what step am i on"), "repeat the step", "Guides"),
        Rule("guide.left", P2, r("how many (?:more )?steps(?: are)?(?: left)?", "how many (?:are )?left"), "how many steps left", "Guides"),
        Rule("guide.check", P4, r("does (?:this|that|it) look right", "is (?:this|that|it) right", "did i do (?:this|that|it) right", "check my work"),
            "does this look right", "Guides", needsNet = true, onlyInGuide = true),
        // 4.2.2: a guide isn't opened again by itself after the app closes; this opens it.
        Rule("guide.resume", P2, r("(?:resume|continue|reopen|open) (?:the |my )?(?:last )?(?:guide|walkthrough|steps)", "go back to (?:the |my )?guide"),
            "resume the guide", "Guides"),
        Rule("guide.start", P4, r(
            "(?:walk|guide|talk|take) me through (?<task>.+)", "(?:show me |tell me )?how to (?<task>.+) step by step", "step by step (?:guide )?(?:to |for |on )?(?<task>.+)",
            "help me (?<task>(?:make|cook|bake|fix|replace|install|build|change|clean|assemble) .+)",
        ), "walk me through making pizza dough", "Guides", needsNet = true) { m, raw -> mapOf("task" to rawSpelling(raw, g(m, "task")?.trim()?.ifEmpty { null } ?: return@Rule null)) },

        // Documents (#10)
        Rule("doc.done", P2, r("(?:done|finished) (?:scanning|with the pages|reading pages)", "finish (?:the )?(?:document|scan|scanning)", "(?:that is|that was) the last page"),
            "done scanning", "Documents"),
        Rule("doc.page", P2, r("next page", "(?:add|take|scan|snap) (?:the |another |the next |a )?page"), "next page", "Documents"),
        Rule("doc.summary", P4, r("(?:summari[sz]e|sum up) (?:the |this |that )?(?:document|pages|letter)", "what is (?:the |this )?document about"),
            "summarize the document", "Documents", needsNet = true),
        Rule("doc.start", P2, r(
            "read (?:this|the|a) (?:document|letter|book|booklet|contract|form)", "scan (?:the |these |some |a few |my )?pages", "(?:start |begin )?(?:a )?document (?:scan|reader|mode)",
        ), "read this document", "Documents"),

        // Briefing and calendar (#11, #20)
        Rule("brief.run", P3, r("good morning", "(?:daily |morning |my )?briefing", "brief me", "what does my day look like", "how does my day look"),
            "good morning", "Briefing"),
        Rule("cal.next", P3, r(
            "what is next", "what is (?:my )?next (?:meeting|event|appointment|thing)", "(?:my )?next (?:meeting|appointment|event)",
            "when is my next (?:meeting|appointment|event)",
        ), "what's next", "Briefing"),
        Rule("cal.today", P3, r(
            "what is on today", "what is on (?:my )?(?:calendar|schedule)(?: today)?", "what is my schedule(?: today| for today)?", "(?:my )?schedule(?: today)?",
            "what do i have today",
        ), "what's on today", "Briefing"),

        // Where am I (#21): "where am I" itself stays the screen answer (and adds the street when location is allowed).
        Rule("loc.where", P3, r(
            "what is my (?:location|address)", "where am i located", "what street am i on", "what is the address here", "(?:my )?(?:current )?location",
            "where exactly am i", "what (?:town|city|neighbou?rhood) am i in",
        ), "what's my location", "Places"),

        // Seeing (#8, #9, #22, #23)
        Rule("ai.label", P4, r(
            "read (?:the |this )?label", "what is in (?:this|it)", "when does (?:this|it) expire", "(?:read|what are) the ingredients",
            "(?:what is|read) the (?:expiry|expiration|best before|use by) date", "(?:any|what are the) allergens(?: in (?:this|it))?",
        ), "read the label", "Ask about what you see", needsNet = true),
        Rule("ai.money", P4, r(
            "what (?:bill|note|banknote|coin|money|currency) is (?:this|that|it)", "what (?:bills|coins|notes) are (?:these|those)",
            "how much money is (?:this|that|here)", "count (?:this|the|my) money",
        ), "what bill is this", "Ask about what you see", needsNet = true),
        Rule("color.what", P2, r("what colou?r is (?:this|that|it)", "what is (?:this|that) colou?r", "which colou?r is (?:this|that|it)", "colou?r check"),
            "what color is this", "Ask about what you see"),
        Rule("color.pattern", P4, r("describe the (?:pattern|colou?rs)", "what (?:is the )?pattern is (?:this|that)"), "describe the pattern", "Ask about what you see", needsNet = true),
        Rule("people.ahead", P2, r(
            "(?:is )?(?:there )?anyone (?:in front of me|ahead|there|here)", "how many people (?:are )?(?:here|in front of me|ahead|around)",
            "(?:are there )?(?:any )?people (?:ahead|in front of me)",
        ), "is anyone in front of me", "Ask about what you see"),
        Rule("ai.detailed", P4, r("describe (?:this|it|that|everything) in detail", "detailed description", "look around", "describe everything"),
            "describe this in detail", "Ask about what you see", needsNet = true),
        Rule("ai.find", P4, r(
            "(?:find|look for) (?:the |my |a |an |any )?(?<thing>.+)", "where is (?:the |my |a )?(?<thing>.+?) (?:in view|here|around here|in front of me|nearby)",
            "is there (?:a |an |any )?(?<thing>.+?) (?:here|in front of me|nearby|around|in view)",
        ), "find the door", "Ask about what you see", needsNet = true) { m, raw ->
            val thing = g(m, "thing")?.trim().orEmpty()
            if (thing.isEmpty() || thing in setOf("it", "this", "that", "me", "glasses", "car", "the car", "my car", "my glasses")) null else mapOf("thing" to rawSpelling(raw, thing))
        },
        Rule("feat.again", P2, r("again", "(?:try|look|check|do it|find it) again", "1 more time"), "again", "Ask about what you see"),

        // Translation reply helper (#24)
        Rule("tr.suggest", P4, r("what should i say(?: back| to (?:them|him|her)| next)?", "help me (?:reply|answer|respond)", "suggest (?:a )?(?:reply|answer|response)"),
            "what should I say", "Translation", needsNet = true),
        Rule("tr.say_choice", P2, r("say (?:the )?(?<n>first|second|1|2|1st|2nd)(?: 1| reply| answer)?"), "say the first one", "Translation") { m, _ ->
            mapOf("n" to if (g(m, "n") in setOf("second", "2", "2nd")) "2" else "1")
        },

        // Sound alerts (#15)
        Rule("sound.on", P2, r(
            "listen for (?:alarms|sounds|smoke alarms|sirens)", "(?:start|turn on|switch on) (?:the )?sound alerts", "sound alerts on", "alarm listening on",
        ), "listen for alarms", "Safety"),
        Rule("sound.off", P2, r(
            "stop listening for (?:alarms|sounds|sirens)", "(?:stop|turn off|switch off) (?:the )?sound alerts", "sound alerts off", "alarm listening off",
        ), "stop listening for alarms", "Safety"),

        // Inspection log (#16)
        Rule("log.export", P2, r("(?:export|send) (?:the |my |this )?(?:inspection |job )?log(?: report)?", "(?:make|create) (?:the |a )?(?:log )?report"),
            "export the log", "Logs"),
        Rule("log.count", P3, r("how many (?:items )?(?:are )?in (?:the |my )?log", "log status"), "how many items are in the log", "Logs"),
        Rule("log.new", P2, r("(?:start|new|open|begin) (?:a )?(?:new )?log (?:called |named |for )?(?<log>[a-z0-9 ]{1,30})"), "start a new log called kitchen", "Logs") { m, _ ->
            mapOf("log" to (g(m, "log")?.trim()?.ifEmpty { null } ?: return@Rule null))
        },
        Rule("log.add", P2, r(
            "log this(?: (?:in|to|under|for) (?:the )?(?<log>[a-z0-9 ]{1,30}?)(?: log)?)?", "(?:add|log) (?:a )?note(?: saying)? (?<note>.+)",
            "log (?<note2>(?!this\\b|a note\\b|note\\b|status\\b).+)", "inspection photo",
        ), "log this", "Logs") { m, raw ->
            buildMap {
                g(m, "log")?.trim()?.takeIf { it.isNotEmpty() }?.let { put("log", it) }
                (g(m, "note") ?: g(m, "note2"))?.trim()?.takeIf { it.isNotEmpty() }?.let { put("note", rawSpelling(raw, it)) }
            }
        },

        // Privacy (#25) and the features screen
        Rule("set.blur_faces", P2, r("(?:turn |switch )?(?<o>on|off) face blur(?:ring)?", "blur faces (?<o2>on|off)", "(?<o3>stop) blurring faces", "(?<o4>start) blurring faces"),
            "blur faces on", "Settings") { m, _ ->
            mapOf("onoff" to when { g(m, "o3") != null -> "false"; g(m, "o4") != null -> "true"; else -> onOff(g(m, "o") ?: g(m, "o2")) })
        },
        Rule("set.detailed", P2, r("(?:turn |switch )?detailed descriptions (?<o>on|off)", "(?:turn|switch) (?<o2>on|off) detailed descriptions"),
            "detailed descriptions on", "Settings") { m, _ -> mapOf("onoff" to onOff(g(m, "o") ?: g(m, "o2"))) },
        Rule("nav.features", P2, r("(?:open|show|go to)(?: me)?(?: the)? features(?: screen| page)?", "features", "what features (?:are there|do you have)"),
            "open features", "Navigation"),
    )

    /** After nav.tab, so "take me to settings" still opens Settings. */
    private val featureLate: List<Rule> = listOf(
        Rule("nav.to", P2, r(
            "(?:take|walk|lead|bring) me to (?<place>.+)", "(?:navigate|walking directions|directions|walk) to (?<place>.+)", "how do i (?:get|walk) to (?<place>.+)",
        ), "take me to the library", "Places") { m, raw ->
            val place = g(m, "place")?.trim().orEmpty()
            if (place.isEmpty() || place in setOf("my car", "the car", "car")) null else mapOf("place" to rawSpelling(raw, place))
        },
    )

    /** Free-text rules that are tried even on long sentences (a long reminder or note is still one). */
    private val LONG_OK = setOf("tr.say_in", "mem.save", "mem.ask", "rem.set", "guide.start", "log.add", "nav.to")

    // ---------------- the rules (order matters inside a tier) ----------------

    val rules: List<Rule> = listOf(
        // P0 control
        Rule("ai.stop", P0, r("(?:stop|cancel|never mind|nevermind|be quiet|shut up|quiet|stop talking|enough|silence|hush|stop it)"),
            "stop", "Assistant", core = true),
        Rule("sys.help", P0, r("help", "what can i say", "what can you do", "(?:list|show|tell me)(?: me)?(?: the| all| your)?(?: voice)? commands",
            "voice commands", "what are (?:the|your)(?: voice)? commands", "what commands (?:are there|can i use|do you know)"),
            "what can I say", "Help", core = true),
        Rule("ai.repeat", P0, r("(?:say|repeat) (?:that|it) again", "repeat(?: that| it)?", "what did you(?: just)? say", "come again", "pardon(?: me)?"),
            "say that again", "Assistant"),

        // 4.1: hands-free voice chat, burst photos and the live burst (before the plain photo and snapshot rules).
        Rule("ai.voice_chat_start", P2, r(
            "(?:start|begin|open|turn on|switch on) (?:a |the )?(?:hands ?free )?voice chat(?: mode)?", "(?:hands ?free )?voice chat(?: on| mode)?",
            "hands ?free(?: mode| chat)?(?: on)?", "(?:start|begin) (?:a |the )?hands ?free (?:mode|chat)",
        ), "start voice chat", "Assistant"),
        Rule("ai.voice_chat_stop", P2, r(
            "(?:stop|end|close|turn off|switch off|quit|exit|leave) (?:the )?(?:hands ?free )?voice chat(?: mode)?", "voice chat off",
            "(?:stop|end|turn off) (?:the )?hands ?free(?: mode| chat)?", "hands ?free off",
        ), "stop voice chat", "Assistant"),
        Rule("glasses.burst_photo", P2, r(
            "(?:take|snap|shoot|grab|capture) (?:a |an |the |me a )?burst(?: $PHOTO| mode)?", "burst(?: $PHOTO| mode)?",
            "(?:take|snap|shoot) (?:a |the )?(?:sharpest|super ?sharp|extra sharp|high detail|detailed) $PHOTO",
            "(?:sharpest|super ?sharp|extra sharp) $PHOTO",
        ), "burst photo", "Camera"),
        Rule("glasses.sharp_snapshot", P2, r(
            "(?:take|save|grab|make) (?:a |the )?(?:sharp|sharper|super ?sharp) (?:snapshot|frame|screenshot)", "(?:sharp|sharper|super ?sharp) (?:snapshot|frame|screenshot)",
            "sharpen (?:the )?live ?view", "(?:sharp|sharper) live ?view (?:snapshot|picture|frame)",
        ), "sharp snapshot", "Camera"),

        // 4.2 features (before the general rules they would otherwise fall into).
        *featureEarly.toTypedArray(),

        // P2 camera and glasses (timer before plain photo)
        Rule("glasses.photo_timer", P2, r(
            "(?:take|snap|capture|shoot) (?:a |an |the |me a )?$PHOTO in (?<n>\\d{1,2})$SECS",
            "$PHOTO in (?<n>\\d{1,2})$SECS",
            "self ?timer $PHOTO(?: for| of| in)? (?<n>\\d{1,2})$SECS",
            "(?:take a )?$PHOTO (?:with|on) (?:a )?(?<n>\\d{1,2})$SECS (?:timer|delay)",
        ), "take a picture in 5 seconds", "Camera") { m, _ ->
            val n = g(m, "n")?.toIntOrNull() ?: return@Rule null
            mapOf("n" to n.coerceIn(1, 30).toString())
        },
        Rule("glasses.photo", P2, r(
            "(?:take|snap|capture|shoot|grab) (?:a |an |the |me a |another )?$PHOTO(?: with (?:the |my )?glasses)?",
            "capture", "(?:say )?cheese", "photo", "picture", "snap (?:1|one|it|that)",
        ), "take a picture", "Camera", core = true),
        Rule("glasses.video_start", P2, r(
            "(?:start|begin) recording (?:a |the )?video(?: on (?:the |my )?glasses)?",
            "(?:start|begin) (?:a |the )?video(?: recording)?(?: on (?:the |my )?glasses)?",
            "record (?:a )?video(?: on (?:the |my )?glasses)?", "film (?:this|a video)",
        ), "start recording video", "Camera", core = true),
        Rule("glasses.video_stop", P2, r(
            "(?:stop|end|finish) (?:the )?(?:video|video recording|recording (?:the )?video|filming)",
        ), "stop video", "Camera", core = true),
        Rule("glasses.live_open", P2, r(
            "(?:open|start|show|turn on|go to) (?:the )?live ?view", "live ?view", "show me what (?:the |my )?glasses (?:see|can see)",
        ), "open live view", "Camera", core = true),
        Rule("glasses.live_close", P2, r("(?:close|exit|stop|end|turn off|leave|quit) (?:the )?live ?view"), "close live view", "Camera", core = true),
        Rule("glasses.live_snapshot", P2, r(
            "(?:save|take|grab) (?:a |the )?(?:snapshot|frame|screenshot|screen shot)", "screenshot (?:the )?live ?view", "grab (?:a )?frame",
        ), "save a snapshot", "Camera"),
        Rule("glasses.connect", P2, r(
            "(?:connect|reconnect)(?: to)?(?: the| my)?(?: glasses)?", "connect (?:the |my )?glasses again",
        ), "connect the glasses", "Glasses"),

        // P2 recording
        Rule("rec.memo_start", P2, r(
            "(?:start|begin|record|take|make) (?:a )?(?:voice )?(?:memo|note|voice note|voice recording|audio recording)",
            "record (?:some )?audio", "start (?:an )?audio recording",
        ), "start a voice memo", "Recording"),
        Rule("rec.memo_stop", P2, r(
            "(?:stop|end|finish|save) (?:the |my )?(?:voice )?(?:memo|note|voice note|audio recording|audio)",
        ), "stop the memo", "Recording"),

        // P2 gallery and import
        Rule("gallery.last_photo", P2, r(
            "(?:show|open|display|view) (?:me )?(?:my |the )?(?:last|latest|newest|most recent) $PHOTO", "show me that $PHOTO",
        ), "show the last photo", "Gallery"),
        Rule("gallery.delete_last", P2, r(
            "(?:delete|remove|trash|erase) (?:my |the |that )?(?:last |latest |newest )?(?:photo|picture|pic)",
        ), "delete the last photo", "Gallery", needsConfirm = true),
        Rule("import.start", P2, r(
            "import(?: my| the| all)?(?: photos| pictures| files| media| videos| everything)?(?: from (?:the |my )?glasses)?",
            "(?:copy|sync|transfer|download)(?: my| the| all)? (?:photos|pictures|files|media|videos|everything)(?: from (?:the |my )?glasses)?",
            "(?:copy|sync|transfer|download) (?:from )?(?:the |my )?glasses", "start (?:the |an )?import",
        ), "import from the glasses", "Gallery"),

        // P2 assistant
        Rule("ai.clear", P2, r(
            "(?:clear|reset|erase|delete|wipe) (?:the |this |our |my )?(?:chat|conversation|history|chat history)",
            "start over", "new (?:chat|conversation)", "forget (?:this|the|our) conversation",
        ), "clear the chat", "Assistant", needsConfirm = true),

        // P2 translation
        Rule("tr.set_pair", P2, r(
            "(?:translate|translation) from (?<from>$LANG) (?:to|into) (?<to>$LANG)",
            "translate (?<from>$LANG) (?:to|into) (?<to>$LANG)",
            "set (?:the )?translation(?: language)? (?:to|into) (?<to>$LANG)",
            "set (?:the )?translation from (?<from>$LANG) (?:to|into) (?<to>$LANG)",
            "translate (?:to|into) (?<to>$LANG)",
        ), "translate from Spanish to English", "Translation") { m, _ ->
            buildMap {
                language(g(m, "from"))?.let { put("from", it) }
                put("to", language(g(m, "to")) ?: return@Rule null)
            }
        },
        Rule("tr.swap", P2, r("(?:swap|switch|reverse|flip) (?:the )?(?:languages|translation|translation languages|language)"),
            "swap languages", "Translation"),
        Rule("tr.reply_language", P2, r(
            "(?:answer|reply|respond|talk to me|speak to me|speak) in (?<lang>$LANG)",
            "(?:set|change) (?:the |your )?(?:reply |answer )?language to (?<lang>$LANG)",
        ), "answer in Spanish", "Translation") { m, _ -> mapOf("lang" to (language(g(m, "lang")) ?: return@Rule null)) },
        Rule("tr.start", P2, r(
            "translate", "translation(?: mode)?", "(?:start|open|begin) (?:the )?translat(?:or|ion)(?: mode)?", "interpreter(?: mode)?",
        ), "translate", "Translation", core = true),
        // 3.6: Conversation translate, a continuous loop that logs every phrase.
        Rule("tr.conversation", P2, r(
            "(?:start |keep )?translating", "(?:start |keep )?translating (?:the |this |our |a )?conversation",
            "(?:start |open |begin )?(?:the |a )?(?:conversation|continuous) (?:translation|translator|translate)(?: mode)?",
            "translate (?:the |this |our |a |my )?(?:conversation|whole conversation|discussion|chat with them)",
            "(?:start |open )?conversation mode", "interpret (?:the |this |our )?conversation", "translate everything(?: they say)?",
            "translate as (?:they|people|you) (?:talk|speak)",
        ), "translate conversation", "Translation"),
        Rule("tr.conversation_stop", P2, r(
            "(?:stop|end|finish|pause) (?:the )?(?:conversation )?translat(?:ing|ion|or)", "(?:stop|end|finish) (?:the )?conversation(?: mode)?",
        ), "stop translating", "Translation"),

        // P2 phone utilities
        Rule("util.timer", P2, r(
            "(?:set |start )?(?:a |the )?timer (?:for )?$DUR", "(?:set |start )?(?:a )?$DUR timer", "(?:start )?(?:a )?countdown (?:for )?$DUR",
        ), "set a timer for 5 minutes", "Phone") { m, _ ->
            val s = seconds(g(m, "dur") ?: return@Rule null)
            if (s <= 0) null else mapOf("dur" to s.coerceIn(1, 24 * 3600).toString())
        },
        Rule("util.alarm", P2, r(
            "(?:set |make )?(?:an |a |the )?alarm (?:for |at )?$TIME", "wake me(?: up)? (?:at )?$TIME",
        ), "set an alarm for 7 am", "Phone") { m, _ ->
            var h = g(m, "h")?.toIntOrNull() ?: return@Rule null
            val min = (g(m, "m") ?: g(m, "m2"))?.toIntOrNull() ?: 0
            val ap = g(m, "ap")
            if (h > 23 || min > 59) return@Rule null
            val pm = ap != null && (ap.startsWith("p") || ap.contains("evening") || ap.contains("afternoon") || ap.contains("night"))
            val am = ap != null && !pm
            if ((am || pm) && (h == 0 || h > 12)) return@Rule null
            if (pm && h < 12) h += 12
            if (am && h == 12) h = 0
            mapOf("h" to h.toString(), "m" to min.toString(), "ampm" to if (ap != null) "1" else "0")
        },
        // 4.0: the phone's flashlight, nothing else: no flashlight phrase ever fires the glasses' camera or a photo flash.
        Rule("util.torch", P2, r(
            "(?:turn |switch )?(?:the )?(?:flashlight|torch|flash light)(?: (?<o>on|off))?",
            "(?:turn|switch) (?<o2>on|off) (?:the )?(?:flashlight|torch|flash light)",
            "(?<o3>enable|disable) (?:the )?(?:flashlight|torch|flash light)",
            "(?:turn |switch )?(?:the )?lights? (?<o4>on|off)", "(?:turn|switch) (?<o5>on|off) (?:the )?lights?",
            "(?:turn |switch )?(?:the )?flash (?<o6>on|off)", "(?:turn|switch) (?<o7>on|off) (?:the )?flash",
            "toggle (?:the )?(?:flashlight|torch|flash light|flash|light)", "(?:flashlight|torch) toggle",
        ), "flashlight on", "Phone", core = true) { m, _ ->
            mapOf("onoff" to onOff(listOf("o", "o2", "o3", "o4", "o5", "o6", "o7").firstNotNullOfOrNull { g(m, it) }))
        },
        Rule("util.volume", P2, r(
            "(?:volume up|louder|turn it up|turn up the volume|turn the volume up|increase (?:the )?volume|raise (?:the )?volume|speak up|more volume)",
            "(?:volume down|quieter|softer|turn it down|turn down the volume|turn the volume down|lower (?:the )?volume|decrease (?:the )?volume|less volume)",
        ), "volume up", "Phone", core = true) { m, _ -> mapOf("dir" to if (VOLUME_UP.matches(m.value)) "up" else "down") },

        // P2 navigation
        Rule("nav.diagnostics", P2, r(
            "(?:open|show|go to|show me)(?: the)? (?:diagnostics|log|logs|connection log|debug info)", "diagnostics", "debug info",
        ), "open diagnostics", "Navigation"),
        Rule("nav.tab", P2, r(
            "(?:go to|open|show|show me|switch to|take me to)(?: the| my)? (?<tab>$TABS)(?: tab| screen| page)?",
        ), "go to settings", "Navigation") { m, _ -> mapOf("tab" to tabOf(g(m, "tab") ?: return@Rule null)) },
        *featureLate.toTypedArray(),

        // P2 settings
        Rule("set.speak_answers", P2, r(
            "(?:stop|do not|quit) (?:reading|read|speaking|speak|saying) (?:the |your )?answers(?: aloud| out loud)?",
            "(?:speak|read) (?:the )?answers (?:aloud |out loud )?(?<o>on|off)",
            "(?<t>text only)(?: answers)?",
            "(?:read|speak|say) (?:the |your )?answers(?: aloud| out loud)?",
            "(?:start )?(?:reading|speaking) (?:the |your )?answers(?: aloud| out loud)?",
        ), "stop reading answers aloud", "Settings") { m, _ ->
            val v = m.value
            val off = g(m, "o") == "off" || g(m, "t") != null || v.startsWith("stop") || v.startsWith("do not") || v.startsWith("quit")
            mapOf("onoff" to if (off) "false" else "true")
        },
        Rule("set.tap_to_talk", P2, r(
            "(?:turn |switch )?(?<o>on|off) tap to talk", "(?:turn |switch )?tap to talk (?<o2>on|off)", "(?<o3>enable|disable) tap to talk",
        ), "tap to talk off", "Settings") { m, _ -> mapOf("onoff" to onOff(g(m, "o") ?: g(m, "o2") ?: g(m, "o3"))) },
        Rule("set.speech_rate", P2, r(
            "(?:talk|speak|read)(?: a bit| a little)? (?<up>faster)", "(?<up2>speed up)", "(?<up3>faster)",
            "(?:talk|speak|read)(?: a bit| a little)? slower", "slow down", "slower",
            "(?<n>normal|regular|default) (?:speed|speaking speed|voice speed|speech rate)", "(?:talk|speak) (?<n2>normally)",
        ), "talk faster", "Settings") { m, _ ->
            mapOf("dir" to when {
                g(m, "up") != null || g(m, "up2") != null || g(m, "up3") != null -> "up"
                g(m, "n") != null || g(m, "n2") != null -> "normal"
                else -> "down"
            })
        },
        Rule("set.self_timer", P2, r(
            "(?:set )?(?:the )?self ?timer (?:to |for |at )?(?<n>\\d{1,2})$SECS",
            "(?:turn |switch )?(?:the )?self ?timer (?<off>off)", "(?:turn|switch) (?<off2>off) (?:the )?self ?timer",
            "(?<off3>disable|no) (?:the )?self ?timer",
        ), "set self timer to 5 seconds", "Settings") { m, _ ->
            val n = g(m, "n")?.toIntOrNull()
            mapOf("n" to (n ?: 0).toString())
        },
        Rule("acc.text_size", P2, r(
            "(?<u>bigger|larger) text", "make (?:the )?text (?<u2>bigger|larger)", "(?<u3>increase|enlarge) (?:the )?text(?: size)?",
            "text (?<u4>bigger|larger)",
            "smaller text", "make (?:the )?text smaller", "(?:decrease|shrink) (?:the )?text(?: size)?", "text smaller",
            "(?<n>normal|default|regular) text(?: size)?", "(?<n2>reset) (?:the )?text size",
        ), "bigger text", "Accessibility") { m, _ ->
            mapOf("dir" to when {
                listOf("u", "u2", "u3", "u4").any { g(m, it) != null } -> "up"
                g(m, "n") != null || g(m, "n2") != null -> "normal"
                else -> "down"
            })
        },
        Rule("acc.high_contrast", P2, r(
            "(?:turn |switch )?high contrast (?<o>on|off)", "(?:turn|switch) (?<o2>on|off) (?:the )?high contrast", "(?<o3>enable|disable) high contrast",
        ), "high contrast on", "Accessibility") { m, _ -> mapOf("onoff" to onOff(g(m, "o") ?: g(m, "o2") ?: g(m, "o3"))) },

        // P3 question-shaped local answers
        Rule("util.time", P3, r("what time is it", "what is the time", "time", "tell me the time", "(?:do you know )?what time it is", "the time"),
            "what time is it", "Phone"),
        Rule("util.date", P3, r(
            "what is (?:the )?date(?: today)?", "what is the date today", "what day is (?:it|today)", "what is today(?: date)?", "date", "today date",
        ), "what is the date", "Phone"),
        Rule("glasses.battery", P3, r(
            "(?:the |my )?glasses battery(?: level)?", "battery (?:level )?(?:on|of|for|in) (?:the |my )?glasses",
            "how much battery (?:do|does) (?:the |my )?glasses have(?: left)?", "how (?:is|are) (?:the |my )?glasses(?: battery| doing on battery)",
            "what is (?:the |my )?glasses battery(?: level| at)?", "how charged are (?:the |my )?glasses",
        ), "glasses battery", "Glasses", core = true),
        Rule("util.phone_battery", P3, r(
            "battery", "(?:the |my )?phone battery(?: level)?", "how much battery do i have(?: left)?", "how much battery (?:does|is left on) (?:the |my )?phone(?: have)?(?: left)?",
            "battery (?:level )?(?:on|of) (?:the |my )?phone", "what is my battery(?: at| level)?", "battery level",
            "how is (?:the |my )battery",
        ), "battery", "Phone", core = true),
        Rule("glasses.status", P3, r(
            "are (?:the |my )?glasses connected", "(?:glasses|connection) status", "is (?:the )?(?:glasses|connection) (?:connected|working|on)",
            "status", "are (?:the |my )?glasses (?:on|working)",
        ), "are the glasses connected", "Glasses"),
        Rule("glasses.counts", P3, r(
            "how many (?:photos|pictures|videos|files|things) (?:are )?(?:on|in) (?:the |my )?glasses", "what is on (?:the |my )?glasses",
            "(?:the )?glasses storage", "what is (?:stored )?on (?:the |my )?glasses",
        ), "how many photos are on the glasses", "Glasses"),
        Rule("rec.status", P3, r(
            "how long have i been recording", "am i recording", "(?:recording|memo) status", "is (?:it|anything|something) recording",
        ), "am I recording", "Recording"),
        Rule("gallery.count", P3, r(
            "how many (?:photos|pictures|videos)(?: and videos)? (?:do i have|are saved|have i taken|are in (?:the |my )?gallery)",
        ), "how many photos do I have", "Gallery"),
        Rule("acc.where_am_i", P3, r("where am i", "what screen is this", "what is on (?:the )?screen", "which (?:screen|tab|page) is this"),
            "where am I", "Accessibility"),

        // P4 AI-backed
        Rule("ai.look", P4, r(
            "what am i looking at", "what do you see", "look at this", "describe (?:this|that|what i see|what i am looking at|the scene|my surroundings)",
            "what is (?:this|that|in front of me)",
        ), "what am I looking at", "Ask about what you see", needsNet = true, core = true),
        Rule("ai.read_text", P4, r(
            "read (?:this|that|it|the sign|the text|the menu|this sign|this page|this out loud|it to me|this to me)",
            "what does (?:this|that|the sign|it) say", "read the text",
        ), "read this", "Ask about what you see", needsNet = true, core = true),
        Rule("ai.identify", P4, r(
            "what (?:plant|animal|bird|flower|tree|insect|bug|dog|cat|breed|mushroom|car) is (?:this|that|it)",
            "identify (?:this|that|it)(?: plant| animal| bird| flower)?",
            "what kind of (?:plant|animal|bird|flower|tree|dog|cat|car) is (?:this|that)",
        ), "what plant is this", "Ask about what you see", needsNet = true),
        Rule("ai.translate_view", P4, r(
            "translate (?:this|that|the sign|this sign|the menu|this menu|what i am looking at|what i see|the text|this text|this page)(?: (?:to|into) (?<lang>$LANG))?",
        ), "translate this sign", "Ask about what you see", needsNet = true, core = true) { m, _ ->
            buildMap { language(g(m, "lang"))?.let { put("lang", it) } }
        },
        Rule("gallery.describe_last", P4, r(
            "(?:describe|explain) (?:my |the )?(?:last|latest) $PHOTO", "what is in (?:my |the )?(?:last|latest) $PHOTO",
            "tell me about (?:that|my last|the last) $PHOTO",
        ), "describe my last photo", "Gallery", needsNet = true),
        // SupRevolt (3.2): a glasses photo sent to your own scan server. In translation mode these words
        // are translated like any other sentence (only "stop" is heard there).
        Rule("suprevolt.scan", P4, r(
            "scan (?:this|that|it)", "run a scan", "(?:sup|super) ?revolt scan(?: this| that)?",
            "scan (?:this|that|it) with (?:sup|super) ?revolt", "(?:sup|super) ?revolt this",
        ), "scan this", "SupRevolt", needsNet = true, core = true),
        Rule("tr.say_in", P4, r(
            "how (?:do|would|can) (?:you|i) say (?<phrase>.+?) in (?<lang>$LANG)", "say (?<phrase>.+?) in (?<lang>$LANG)",
            "translate (?<phrase>.+?) (?:to|into) (?<lang>$LANG)", "what is (?<phrase>.+?) in (?<lang>$LANG)",
        ), "how do you say good morning in Japanese", "Translation", needsNet = true) { m, raw ->
            val phrase = g(m, "phrase")?.trim().orEmpty()
            if (phrase.isEmpty() || language(phrase) != null || phrase.startsWith("from ")) return@Rule null
            mapOf("phrase" to rawSpelling(raw, phrase), "lang" to (language(g(m, "lang")) ?: return@Rule null))
        },
    )

    private val byId = rules.associateBy { it.id }

    fun rule(id: String): Rule? = byId[id]

    /** Every command id the app knows (without the internal yes and no). */
    val ids: List<String> get() = rules.map { it.id }

    private val YES = Regex("^(?:yes|yeah|yep|yup|sure|confirm|do it|go ahead|ok|okay|affirmative|yes do it|correct|right)$")
    private val NO = Regex("^(?:no|nope|cancel|stop|do not|never mind|nevermind|no thanks|do not do it|abort)$")
    private val EARLY_STOP = setOf("stop", "cancel", "be quiet", "shut up", "stop talking")
    private val DOC_NEXT = setOf("next", "page", "next 1", "another page", "another 1")
    private val DOC_DONE = setOf("done", "finished", "that is all", "that is it", "all done", "i am done")
    private val GUIDE_NEXT = setOf("next", "done", "continue", "go on", "got it", "ok next", "okay next", "and then", "then what", "what next",
        // 4.2.2: "what's next" during a guide is the next step, not the calendar.
        "what is next", "what comes next", "what do i do next", "what now")
    private val GUIDE_BACK = setOf("back", "go back", "previous")
    private val DOC_READ = setOf("read it", "read it to me", "read the document", "read it again", "read the pages", "read the whole thing")

    /** A partial result that is exactly a stop word may end the turn at once (P0 only). */
    fun isEarlyStop(partial: String): Boolean = normalize(partial) in EARLY_STOP

    /** True for a stop word: the only command heard during translation. */
    fun isStop(text: String): Boolean = rules[0].patterns.any { it.matches(normalize(text)) }

    /** 3.6: what ends Conversation translate while it listens: a stop word or "stop translating". */
    fun isConversationStop(text: String): Boolean =
        isStop(text) || rule("tr.conversation_stop")!!.patterns.any { it.matches(normalize(text)) }

    /**
     * The command in [raw], or null for the AI. P0 control first, then state-resolved words, then
     * device actions, local questions and AI-backed commands, first match wins.
     */
    fun match(raw: String, state: CommandState = CommandState()): Match? {
        val t = normalize(raw)
        if (t.isEmpty()) return null
        if (state.pendingConfirm != null) {
            if (YES.matches(t)) return Match("sys.yes")
            if (NO.matches(t)) return Match("sys.no")
        }
        val long = t.split(' ').size > MAX_WORDS
        for (rule in rules) if (rule.tier == P0) tryRule(rule, t, raw)?.let { return it }

        // P1: the same words mean different things depending on what's running.
        if (!long) {
            if (STOP_RECORDING.matches(t)) {
                if (state.meetingRecording && !state.memoRecording) return Match("meet.stop")
                return Match(if (state.memoRecording) "rec.memo_stop" else if (state.videoRecording) "glasses.video_stop" else "rec.memo_stop")
            }
            // 4.2: short words while a guide or a page scan is open.
            if (state.docScanning) { if (t in DOC_NEXT) return Match("doc.page"); if (t in DOC_DONE) return Match("doc.done") }
            if (state.guideActive) { if (t in GUIDE_NEXT) return Match("guide.next"); if (t in GUIDE_BACK) return Match("guide.back") }
            if (state.docReady && t in DOC_READ) return Match("doc.read")
            if (START_RECORDING.matches(t)) return Match("rec.memo_start")
            if (state.liveViewOpen && SAVE_WORDS.matches(t)) return Match("glasses.live_snapshot")
        }
        for (rule in rules) {
            if (rule.tier == P0) continue
            if (long && rule.id !in LONG_OK) continue
            if (rule.onlyInGuide && !state.guideActive) continue
            tryRule(rule, t, raw)?.let { return it }
        }
        return null
    }

    private fun tryRule(rule: Rule, t: String, raw: String): Match? {
        for (p in rule.patterns) {
            val m = p.matchEntire(t) ?: continue
            val slots = rule.slots(m, raw) ?: continue
            return Match(rule.id, slots)
        }
        return null
    }

    /** Rules whose own patterns match [raw], ignoring priority (for the ambiguity guard in tests). */
    fun rulesMatching(raw: String): List<String> {
        val t = normalize(raw)
        return rules.filter { rule -> rule.patterns.any { p -> p.matchEntire(t)?.let { rule.slots(it, raw) != null } == true } }.map { it.id }
    }

    /** Six things to try, spoken by "what can I say". */
    val sampler = listOf("take a picture", "what am I looking at", "read this", "translate", "flashlight on", "stop")

    /** 4.0: the 12 simple commands people are taught (docs/SIMPLE-COMMANDS.md §1); everything else can be said in your own words. */
    val core: List<String> = listOf(
        "take a picture", "start or stop video", "what am I looking at", "read this", "translate", "flashlight on or off",
        "volume up or down", "battery", "live view", "stop", "help", "scan this",
    )

    /** 4.0: what "what can I say" speaks. */
    const val HELP_SPEECH = "Try: take a picture, what am I looking at, read this, translate, flashlight on, or say stop. Or just ask me in your own words."

    /** 4.0: the short list for the screen: the 12 core commands, then the others under "Also works". */
    fun coreHelpText(): String = buildString {
        append("Say any of these:\n")
        core.forEach { append("• ").append(it).append('\n') }
        append("\nOr just ask in your own words (with a Gemini key, the AI works the app for you).\n\nAlso works:\n")
        append(rules.filter { !it.core }.joinToString(", ") { "\"${it.helpLabel}\"" })
    }.trim()

    /** The full list for the screen, grouped. */
    fun helpText(): String = buildString {
        rules.groupBy { it.group }.forEach { (group, list) ->
            append(group).append(": ")
            append(list.joinToString(", ") { "\"${it.helpLabel}\"" })
            append('\n')
        }
    }.trim()
}
