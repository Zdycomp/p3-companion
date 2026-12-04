package com.zdycomp.p3companion

import java.util.Locale

/*
 * 4.2: prompts and request bodies for the features kept in 4.3.0 (look with me, live web answers, blurring faces).
 * Pure Kotlin (no android.*), so the JVM tests run exactly what the app sends. 4.3.0 cut the seeing tools (find,
 * label, money, colour, people), documents, meetings, the reply helper, the briefing, SOS and guides.
 */
object FeatureWire {

    // ---------------- look with me (#4) ----------------

    const val LOOK_RULE = "You can see what the user sees in the attached frame, taken just now. Answer briefly for the ear. " +
        "If the frame is too blurry to answer, say so and ask them to hold still."

    /** A look-with-me session ends after this long without a question (FEATURE-RESEARCH #4). */
    const val LOOK_IDLE_MS = 2 * 60_000L

    /** 4.2 live web answers (#12): a turn with Google Search grounding (no app functions in the same request). */
    fun searchBody(system: String, turns: List<AiTurn>, thinking: Map<String, Any?>? = null): String {
        val plain = Json.parse(AiWire.geminiBody(system, turns, null, thinking = thinking)) as Map<*, *>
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

/** 4.2 bystander privacy: blurring faces before a photo goes to the AI, never recognising anyone. */
object FacePolicy {
    private val PERSON = Regex("\\b(?:who|whom|whose|person|people|man|men|woman|women|boy|girl|child|kid|baby|face|faces|he|she|him|her|they|them|someone|somebody|anyone|everyone|crowd|friend|outfit|wearing|hair|smile|expression)\\b")

    /** A question about a person keeps faces (blurring would make it unanswerable). */
    fun aboutPerson(question: String): Boolean = PERSON.containsMatchIn(question.lowercase(Locale.ROOT))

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
