package com.zdycomp.p3companion

import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * 4.2: prompts, request bodies and small text helpers for the new features (docs/FEATURE-RESEARCH.md §b).
 * Pure Kotlin (no android.*), so the JVM tests run exactly what the app sends and says.
 */
object FeatureWire {

    private fun lang(replyLanguage: String) = Languages.byName(replyLanguage).name

    private fun spoken(replyLanguage: String) =
        " Answer for the ear: one to three short sentences of plain text, no lists, markdown or emoji, in ${lang(replyLanguage)}."

    // ---------------- seeing (#8, #9, #22, #23) ----------------

    fun find(thing: String, replyLanguage: String): String =
        "Is there a ${thing.trim()} in this photo? If yes, give its position as a clock direction from the centre " +
            "(12 = straight ahead), how far it looks, and one landmark next to it. If no, say not seen." + spoken(replyLanguage)

    fun label(replyLanguage: String): String =
        "Read this product label. Give: product name, ingredients, allergens, expiry or best-before date, and directions " +
            "or dosage exactly as printed. Do not add medical advice. Say which parts were unreadable. " +
            "First line: a short spoken summary (name, allergens, expiry). Then the full text, in ${lang(replyLanguage)}."

    fun money(replyLanguage: String): String =
        "Identify the banknote(s) and coins: currency and value of each, and the total. Say if unsure." + spoken(replyLanguage)

    fun detailed(replyLanguage: String): String =
        "Describe this for someone who can't see it: layout from left to right, doors and steps, people and what they're " +
            "doing, text, hazards near the floor. Use clock directions. Answer in ${lang(replyLanguage)}, plain text, under 90 words."

    fun pattern(replyLanguage: String): String = "Describe the colours and the pattern of the thing in the middle of this photo." + spoken(replyLanguage)

    /** The label answer's first line is the spoken short version; the rest is shown. */
    fun shortPart(answer: String): String = answer.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(400) ?: answer.trim()

    // ---------------- look with me (#4) ----------------

    const val LOOK_RULE = "You can see what the user sees in the attached frame, taken just now. Answer briefly for the ear. " +
        "If the frame is too blurry to answer, say so and ask them to hold still."

    /** A look-with-me session ends after this long without a question (FEATURE-RESEARCH #4). */
    const val LOOK_IDLE_MS = 2 * 60_000L

    // ---------------- documents (#10) ----------------

    const val FRAME_CHECK = "Is the whole page visible and sharp? Answer with one word: yes, blurry, or the edge that is cut off (top, bottom, left or right)."
    const val TRANSCRIBE_PAGES = "Transcribe these pages in order, keeping headings and lists. Plain text only."

    /** Null when the page is fine, else the spoken framing hint ("The left edge is cut off."). */
    fun framingHint(reply: String): String? {
        val r = reply.trim().lowercase(Locale.ROOT)
        if (r.startsWith("yes")) return null
        // 4.2.2: "in focus" and "the whole page is visible" are good news; only a real problem is a hint.
        val blurry = "blur" in r || "out of focus" in r || "not in focus" in r || "not sharp" in r || "unfocused" in r || "isn't sharp" in r
        val nothingCut = Regex("\\b(?:nothing|no edges?|none)\\b[^.]*\\bcut off\\b").containsMatchIn(r) || "not cut off" in r
        val edge = listOf("top", "bottom", "left", "right").filter { Regex("\\b$it\\b").containsMatchIn(r) }
        // The one-word answer the prompt asks for ("left", "top and right") names the edges alone.
        val onlyEdges = edge.isNotEmpty() && r.split(Regex("[^a-z]+")).filter { it.isNotEmpty() && it !in setOf("and", "the", "edge", "edges", "side") }
            .all { it in setOf("top", "bottom", "left", "right") }
        val cut = !nothingCut && (onlyEdges || "cut" in r || "missing" in r || "not visible" in r || "outside" in r || r.startsWith("no"))
        val good = Regex("\\b(?:whole|entire|full|all of the) page is (?:visible|in view)\\b").containsMatchIn(r) || "fully visible" in r
        return when {
            blurry -> "The page looks blurry. Hold still and try again."
            edge.isNotEmpty() && cut -> "The ${edge.joinToString(" and ")} edge" + (if (edge.size > 1) "s are" else " is") + " cut off. Move back a little."
            good || nothingCut -> null
            r.startsWith("no") -> "The page isn't all in view. Move back a little."
            else -> null
        }
    }

    /** 4.2.2: what the document reader says at the start (the no-key limit is said now, not after the last page). */
    fun docStartLine(hasGeminiKey: Boolean): String =
        "Document reader. Hold the first page in front of you and tap the glasses, or say next page. " +
            "Press the rear button or say done when you've finished." +
            if (hasGeminiKey) "" else " Without a Gemini key the pages are saved as photos, but I can't read them to you."

    /** 4.2.2: what the meeting recorder says at the start. */
    fun meetingStartLine(hasGeminiKey: Boolean): String =
        "Recording started. Everyone here should know this meeting is being recorded." +
            if (hasGeminiKey) "" else " Without a Gemini key it's kept as audio you can play or share, with no transcript or summary."

    fun docQuestion(text: String, question: String, replyLanguage: String): Pair<String, String> =
        ("Answer only from this document. Answer for the ear in ${lang(replyLanguage)}: short, plain text.\n" + AiWire.languageRule(lang(replyLanguage))) to
            "Document:\n${text.take(60_000)}\n\nQuestion: ${question.trim()}"

    fun docSummary(text: String, replyLanguage: String): Pair<String, String> =
        ("Summarise this document in three short spoken sentences in ${lang(replyLanguage)}.\n" + AiWire.languageRule(lang(replyLanguage))) to text.take(60_000)

    // ---------------- task guide (#7) ----------------

    fun guidePrompt(task: String): Pair<String, String> =
        ("Split this task into short spoken steps, one action each; mark steps that need a timer with its length. " +
            "Answer with JSON only: {\"title\": short title, \"steps\": [{\"text\": one step, \"timer_seconds\": 0 or the timer}]}. At most 25 steps.") to task.trim()

    fun checkStep(step: String, replyLanguage: String): String =
        "I'm following these steps. The current step is: \"$step\". Does this look right? Say what to fix if anything." + spoken(replyLanguage)

    // ---------------- meetings (#6) ----------------

    const val MEETING_TRANSCRIBE = "Transcribe this audio. Label speakers as Speaker 1, Speaker 2… when the voice changes. Plain text only."
    const val MEETING_SUMMARY = "Summarise this transcript: key points, decisions, action items with owners and dates if said. Plain text with short headings."

    // ---------------- translation reply helper (#24) ----------------

    fun replyHelper(lines: List<String>, target: String): Pair<String, String> =
        ("Suggest two short replies the user could say in $target, each with a simple pronunciation guide in English letters and its meaning. " +
            "Answer with JSON only: [{\"reply\": in $target, \"say\": pronunciation, \"meaning\": in English}].") to
            "The conversation so far, newest last:\n" + lines.takeLast(8).joinToString("\n")

    data class Suggestion(val reply: String, val say: String, val meaning: String)

    fun parseSuggestions(raw: String): List<Suggestion> {
        val j = jsonIn(raw, '[', ']') as? List<*> ?: return emptyList()
        return j.mapNotNull { o ->
            val m = o as? Map<*, *> ?: return@mapNotNull null
            val r = (m["reply"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Suggestion(r, (m["say"] as? String)?.trim().orEmpty(), (m["meaning"] as? String)?.trim().orEmpty())
        }.take(2)
    }

    fun spokenSuggestions(s: List<Suggestion>): String =
        if (s.isEmpty()) "I couldn't think of a reply." else s.mapIndexed { i, x ->
            "${if (i == 0) "First" else "Second"}: ${x.meaning.ifEmpty { x.reply }}" + (if (x.say.isNotEmpty()) ", said ${x.say}" else "") + "."
        }.joinToString(" ") + " Say \"say the first one\" or \"say the second one\"."

    /** The first JSON value between [open] and [close] in a model answer (code fences and chatter allowed). */
    fun jsonIn(raw: String, open: Char, close: Char): Any? {
        val a = raw.indexOf(open); val b = raw.lastIndexOf(close)
        if (a < 0 || b <= a) return null
        return runCatching { Json.parse(raw.substring(a, b + 1)) }.getOrNull()
    }

    // ---------------- requests with several pictures or an audio file ----------------

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    /** One user turn with [jpegs] (in order) and [prompt], for Gemini generateContent. */
    fun imagesBody(system: String, prompt: String, jpegs: List<ByteArray>): String = Json.write(linkedMapOf(
        "system_instruction" to mapOf("parts" to listOf(mapOf("text" to system))),
        "contents" to listOf(mapOf("role" to "user", "parts" to jpegs.map { mapOf("inline_data" to mapOf("mime_type" to "image/jpeg", "data" to b64(it))) } +
            listOf(mapOf("text" to prompt)))),
    ))

    /** One user turn with an audio clip and [prompt]. */
    fun audioBody(prompt: String, audio: ByteArray, mime: String): String = Json.write(linkedMapOf(
        "contents" to listOf(mapOf("role" to "user", "parts" to listOf(
            mapOf("inline_data" to mapOf("mime_type" to mime, "data" to b64(audio))), mapOf("text" to prompt),
        ))),
    ))

    /** 4.2 live web answers (#12): a turn with Google Search grounding (no app functions in the same request). */
    fun searchBody(system: String, turns: List<AiTurn>): String {
        val plain = Json.parse(AiWire.geminiBody(system, turns, null)) as Map<*, *>
        val body = LinkedHashMap<String, Any?>()
        plain.forEach { (k, v) -> body[k as String] = v }
        body["tools"] = listOf(mapOf("google_search" to emptyMap<String, Any?>()))
        return Json.write(body)
    }
}

/** 4.2 live web answers (#12): when a question needs current facts, and the sites an answer cites. */
object WebAnswers {
    private val CURRENT = Regex(
        "\\b(?:today|tonight|tomorrow|yesterday|this (?:week|weekend|morning|evening|afternoon)|right now|currently|current|latest|" +
            "news|headlines?|weather|forecast|temperature outside|rain|snow|score|scores|who won|won the|game tonight|" +
            "open (?:now|today|on)|is .{1,40} open|opening hours|hours today|close today|closing time|price of|stock price|" +
            "exchange rate|traffic|flight|election|polls?|trending|release date|come out|showtimes?)\\b")

    fun looksCurrent(question: String): Boolean = CURRENT.containsMatchIn(question.lowercase(Locale.ROOT))

    /** Site titles (or hosts) cited in a grounded Gemini answer object (one stream chunk or the whole body). */
    fun sources(root: Map<*, *>): List<String> {
        val c = (root["candidates"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: return emptyList()
        val gm = c["groundingMetadata"] as? Map<*, *> ?: return emptyList()
        return (gm["groundingChunks"] as? List<*>).orEmpty().mapNotNull { ch ->
            val web = (ch as? Map<*, *>)?.get("web") as? Map<*, *> ?: return@mapNotNull null
            (web["title"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: (web["uri"] as? String)?.substringAfter("://")?.substringBefore('/')
        }.distinct().take(5)
    }

    fun sourcesLine(sites: List<String>): String? = if (sites.isEmpty()) null else "Sources: " + sites.joinToString(", ")
}

/** 4.2 colour identifier (#22): offline from the middle of a frame. */
object ColorNames {
    /** The median colour of the centre [frac] of an ARGB picture. */
    fun centre(px: IntArray, w: Int, h: Int, frac: Double = 0.2): Int {
        val cw = (w * frac).toInt().coerceAtLeast(1); val ch = (h * frac).toInt().coerceAtLeast(1)
        val x0 = (w - cw) / 2; val y0 = (h - ch) / 2
        val r = IntArray(cw * ch); val g = IntArray(cw * ch); val b = IntArray(cw * ch)
        var n = 0
        for (y in y0 until y0 + ch) for (x in x0 until x0 + cw) {
            val c = px[y * w + x]
            r[n] = (c shr 16) and 0xFF; g[n] = (c shr 8) and 0xFF; b[n] = c and 0xFF; n++
        }
        fun med(a: IntArray): Int { val s = a.copyOf(n); s.sort(); return s[n / 2] }
        return Tonal.argb(med(r), med(g), med(b))
    }

    /** A plain colour name with light/dark: "dark blue", "light grey", "brown", "pink". */
    fun name(argb: Int): String {
        val (l, c, h) = Tonal.lch(argb).let { Triple(it[0], it[1], it[2]) }
        if (c < 9) return when {
            l < 15 -> "black"
            l < 38 -> "dark grey"
            l < 65 -> "grey"
            l < 90 -> "light grey"
            else -> "white"
        }
        val base = when {
            h < 20 || h >= 345 -> if (l > 72) "pink" else "red"
            h < 50 -> if (l > 72) "pink" else "red"
            h < 80 -> if (l < 58) "brown" else if (l > 82 && c < 40) "beige" else "orange"
            h < 115 -> if (l < 60) "olive" else "yellow"
            h < 170 -> "green"
            h < 225 -> if (l > 75) "cyan" else "teal"
            h < 315 -> "blue"
            else -> if (l > 50 && c > 80) "magenta" else if (l > 72) "pink" else "purple"
        }
        return when {
            base in setOf("pink", "beige", "cyan", "brown", "olive", "magenta") -> base
            l < 30 -> "dark $base"
            l > 82 && base != "yellow" -> "light $base"
            else -> base
        }
    }

    fun spoken(argb: Int): String = "It looks ${name(argb)}."
}

/** 4.2 calendar (#20) and daily briefing (#11). */
object Briefing {
    data class Event(val title: String, val begin: Long, val end: Long, val allDay: Boolean = false, val location: String? = null)

    private fun clock(t: Long, tz: TimeZone, h24: Boolean) = SimpleDateFormat(if (h24) "HH:mm" else "h:mm a", Locale.US).apply { timeZone = tz }.format(Date(t))

    /** "Next: dentist at 3:30 PM, in 40 minutes." */
    fun next(events: List<Event>, now: Long, tz: TimeZone = TimeZone.getDefault(), h24: Boolean = false): String {
        val e = events.filter { it.end > now && !it.allDay }.minByOrNull { it.begin }
            ?: return events.firstOrNull { it.allDay && it.end > now }?.let { "Today: ${it.title.ifBlank { "an all-day event" }}, all day." } ?: "Nothing else on your calendar today."
        val title = e.title.ifBlank { "an event" }
        if (e.begin <= now) return "Now: $title, until ${clock(e.end, tz, h24)}."
        val mins = (e.begin - now + 59_999) / 60_000
        val inText = if (mins < 90) "in $mins minute" + (if (mins == 1L) "" else "s") else "in about ${(mins + 30) / 60} hours"
        return "Next: $title at ${clock(e.begin, tz, h24)}, $inText" + (e.location?.takeIf { it.isNotBlank() }?.let { ", at $it" } ?: "") + "."
    }

    /** "What's on today": up to five, in order. */
    fun today(events: List<Event>, now: Long, tz: TimeZone = TimeZone.getDefault(), h24: Boolean = false): String {
        val list = events.filter { it.end > now }.sortedBy { it.begin }.take(5)
        if (list.isEmpty()) return "Nothing on your calendar for the rest of today."
        return "Today: " + list.joinToString("; ") { if (it.allDay) "${it.title} all day" else "${it.title} at ${clock(it.begin, tz, h24)}" } + "."
    }

    /** About 15 seconds of speech from the parts that are on (Settings), in a fixed order. Null parts are skipped. */
    fun compose(time: String?, glassesBattery: Int?, phoneBattery: Int?, nextEvent: String?, vipUnread: Int?, reminders: String?, weather: String?): String =
        listOfNotNull(
            time,
            weather?.trim()?.takeIf { it.isNotEmpty() },
            when {
                glassesBattery != null && phoneBattery != null -> "Glasses at $glassesBattery percent, phone at $phoneBattery."
                glassesBattery != null -> "Glasses at $glassesBattery percent."
                phoneBattery != null -> "Phone at $phoneBattery percent."
                else -> null
            },
            nextEvent,
            vipUnread?.let { if (it == 0) "No new messages from your VIPs." else "$it new message" + (if (it == 1) "" else "s") + " from your VIPs." },
            reminders,
        ).joinToString(" ")

    fun greeting(now: Long, tz: TimeZone = TimeZone.getDefault(), h24: Boolean = false): String {
        val hour = java.util.Calendar.getInstance(tz).apply { timeInMillis = now }.get(java.util.Calendar.HOUR_OF_DAY)
        val part = when (hour) { in 5..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }
        return "$part. It's ${clock(now, tz, h24)} on ${SimpleDateFormat("EEEE d MMMM", Locale.US).apply { timeZone = tz }.format(Date(now))}."
    }

    const val WEATHER_QUESTION = "What's the weather today where I am, in one short spoken sentence with the high, low and chance of rain?"
}

/** 4.2 SOS and check-in (#18): the text the owner's phone sends (the owner presses Send in the SMS app). */
object Sos {
    const val COUNTDOWN_S = 5

    fun message(lat: Double?, lon: Double?, accuracyM: Float?, at: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val time = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }.format(Date(at))
        val where = if (lat != null && lon != null) " My location: ${Geo.mapLink(lat, lon)}" + (accuracyM?.let { " (within ${it.toInt()} m)" } ?: "") + "." else " My phone couldn't get a location."
        return "SOS: I need help.$where Sent from my glasses at $time."
    }

    /** The numbers in a contact list setting: "+1 401 555 0100, 401-555-0199" → digits with a leading +. */
    fun numbers(raw: String?): List<String> = raw.orEmpty().split(',', ';', '\n').map { it.trim() }
        .map { n -> (if (n.startsWith("+")) "+" else "") + n.filter { it.isDigit() } }.filter { it.trimStart('+').length in 3..15 }.distinct()

    /** 4.2.2: after the countdown: the text opened on screen, waiting in a notification, or neither. */
    fun openedLine(onScreen: Boolean, notified: Boolean): String = when {
        onScreen -> "Your SOS text is ready. Press Send."
        notified -> "Your SOS text is waiting in a notification. Tap it, then press Send."
        else -> "I couldn't open your SOS text with the app in the background, and notifications are off. Open P3 Companion to send it."
    }

    fun countdownLine(contacts: Int): String =
        "SOS in $COUNTDOWN_S seconds to " + (if (contacts == 1) "your contact" else "$contacts contacts") + ". Tap the glasses or say stop to cancel."
}

/** 4.2 step-by-step task guide (#7). */
data class TaskGuide(val title: String, val steps: List<Step>, val index: Int = 0) {
    data class Step(val text: String, val timerSeconds: Int = 0)

    val current: Step? get() = steps.getOrNull(index)
    val left: Int get() = (steps.size - index - 1).coerceAtLeast(0)
    val finished: Boolean get() = index >= steps.size

    fun spoken(): String {
        val s = current ?: return "That was the last step. All done."
        return "Step ${index + 1} of ${steps.size}: ${s.text.trim().removeSuffix(".")}." + if (s.timerSeconds > 0) " I'll start a ${spokenSecs(s.timerSeconds)} timer." else ""
    }

    fun next(): TaskGuide = copy(index = (index + 1).coerceAtMost(steps.size))
    fun back(): TaskGuide = copy(index = (index - 1).coerceAtLeast(0))

    fun leftLine(): String = when {
        finished -> "No steps left. You're done."
        left == 0 -> "This is the last step."
        else -> "$left step" + (if (left == 1) "" else "s") + " left after this one."
    }

    fun toJson(): String = Json.write(linkedMapOf("title" to title, "index" to index,
        "steps" to steps.map { linkedMapOf("text" to it.text, "timer_seconds" to it.timerSeconds) }))

    companion object {
        const val MAX_STEPS = 25

        fun spokenSecs(s: Int): String = when {
            s % 3600 == 0 -> "${s / 3600} hour" + if (s / 3600 == 1) "" else "s"
            s % 60 == 0 -> "${s / 60} minute" + if (s / 60 == 1) "" else "s"
            else -> "$s second" + if (s == 1) "" else "s"
        }

        fun fromJson(s: String?): TaskGuide? = s?.let { parse(it)?.let { g -> g.copy(index = ((Json.parse(it) as? Map<*, *>)?.get("index") as? Number)?.toInt()?.coerceIn(0, g.steps.size) ?: 0) } }

        /** Gemini's answer (JSON, maybe in a code fence; or numbered lines as a fallback). */
        fun parse(raw: String, fallbackTitle: String = "Your task"): TaskGuide? {
            val j = FeatureWire.jsonIn(raw, '{', '}') as? Map<*, *>
            if (j != null) {
                val steps = (j["steps"] as? List<*>).orEmpty().mapNotNull { o ->
                    when (o) {
                        is String -> o.trim().takeIf { it.isNotEmpty() }?.let { Step(it) }
                        is Map<*, *> -> (o["text"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            Step(it, ((o["timer_seconds"] as? Number)?.toInt() ?: 0).coerceIn(0, 24 * 3600))
                        }
                        else -> null
                    }
                }.take(MAX_STEPS)
                if (steps.isNotEmpty()) return TaskGuide((j["title"] as? String)?.trim()?.ifEmpty { null } ?: fallbackTitle, steps)
            }
            val lines = raw.lines().map { it.trim() }.mapNotNull { Regex("^(?:\\d+[.)]|[-*•])\\s+(.+)$").find(it)?.groupValues?.get(1)?.trim() }
            return if (lines.isEmpty()) null else TaskGuide(fallbackTitle, lines.take(MAX_STEPS).map { Step(it) })
        }
    }
}

/** 4.2 people ahead (#23) and bystander privacy (#25): counting faces and blurring them, never recognising anyone. */
object FacePolicy {
    private val PERSON = Regex("\\b(?:who|whom|whose|person|people|man|men|woman|women|boy|girl|child|kid|baby|face|faces|he|she|him|her|they|them|someone|somebody|anyone|everyone|crowd|friend|outfit|wearing|hair|smile|expression)\\b")

    /** A question about a person keeps faces (blurring would make it unanswerable). */
    fun aboutPerson(question: String): Boolean = PERSON.containsMatchIn(question.lowercase(Locale.ROOT))

    /** "Two people ahead, one on the left." from face centres as 0..1 across the picture. */
    fun spokenPeople(xs: List<Double>): String {
        if (xs.isEmpty()) return "I don't see anyone ahead."
        fun side(x: Double) = when { x < 0.36 -> "left"; x > 0.64 -> "right"; else -> "ahead" }
        val by = xs.groupingBy { side(it) }.eachCount()
        val n = xs.size
        val words = listOf("no one", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
        fun w(k: Int) = words.getOrElse(k) { k.toString() }
        val head = if (n == 1) "One person" else "${w(n).replaceFirstChar { it.uppercase() }} people"
        if (by.size == 1) return "$head " + when (by.keys.first()) { "ahead" -> "straight ahead."; "left" -> "on the left."; else -> "on the right." }
        val parts = listOf("ahead", "left", "right").mapNotNull { s -> by[s]?.let { c -> "${w(c)} " + if (s == "ahead") "straight ahead" else "on the $s" } }
        return "$head: " + parts.joinToString(", ") + "."
    }

    /** Pixelates a circle of radius [r] around ([cx], [cy]) in an ARGB picture, in place, with [block]-pixel squares. */
    fun pixelate(px: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Int, block: Int = 12) {
        val x0 = (cx - r).coerceAtLeast(0); val x1 = (cx + r).coerceAtMost(w - 1)
        val y0 = (cy - r).coerceAtLeast(0); val y1 = (cy + r).coerceAtMost(h - 1)
        var by = y0
        while (by <= y1) {
            var bx = x0
            while (bx <= x1) {
                val ex = minOf(bx + block - 1, x1); val ey = minOf(by + block - 1, y1)
                var rr = 0L; var gg = 0L; var bb = 0L; var n = 0
                for (y in by..ey) for (x in bx..ex) { val c = px[y * w + x]; rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF; n++ }
                val avg = (0xFF shl 24) or ((rr / n).toInt() shl 16) or ((gg / n).toInt() shl 8) or (bb / n).toInt()
                for (y in by..ey) for (x in bx..ex) {
                    val dx = x - cx; val dy = y - cy
                    if (dx * dx + dy * dy <= r * r) px[y * w + x] = avg
                }
                bx += block
            }
            by += block
        }
    }
}
