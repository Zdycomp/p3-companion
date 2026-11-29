package com.zdycomp.p3companion

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * 4.2 "Remember this / ask my memory" (docs/FEATURE-RESEARCH.md §b #1), "Where did I park" (#2), the
 * inspection log (#16) and the glasses' last-seen place (#17) all keep their entries here: one app-private
 * JSON-lines file, nothing shared. Only a recall question sends the newest entries (as text: captions, never
 * photos) to Gemini, for that one answer. Pure Kotlin (java.io only), JVM-tested.
 */

enum class MemoryKind(val label: String) {
    NOTE("Note"),
    PHOTO("Photo"),
    PARKING("Parking spot"),
    PLACE("Place"),
    LOG("Log item"),
    GLASSES_SEEN("Glasses last seen"),
}

data class MemoryEntry(
    val id: String,
    val at: Long,
    val kind: MemoryKind,
    val text: String = "",
    /** content:// uri of a glasses photo kept in the album, if any. */
    val photo: String? = null,
    /** One line about the photo, from Gemini, for the recall index. */
    val caption: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Accuracy of the fix in metres. */
    val accuracy: Float? = null,
    /** Street address, when the phone could look it up. */
    val place: String? = null,
    /** Inspection log name ("Kitchen"), for kind LOG. */
    val log: String? = null,
) {
    val hasFix: Boolean get() = lat != null && lon != null

    fun toJson(): String = Json.write(linkedMapOf<String, Any?>(
        "id" to id, "at" to at, "kind" to kind.name, "text" to text,
    ).apply {
        photo?.let { put("photo", it) }; caption?.let { put("caption", it) }
        lat?.let { put("lat", it) }; lon?.let { put("lon", it) }; accuracy?.let { put("acc", it.toDouble()) }
        place?.let { put("place", it) }; log?.let { put("log", it) }
    })

    companion object {
        fun fromJson(line: String): MemoryEntry? = runCatching {
            val m = Json.parse(line) as? Map<*, *> ?: return null
            val id = m["id"] as? String ?: return null
            val at = (m["at"] as? Number)?.toLong() ?: return null
            val kind = MemoryKind.values().firstOrNull { it.name == m["kind"] } ?: MemoryKind.NOTE
            MemoryEntry(
                id, at, kind, m["text"] as? String ?: "", m["photo"] as? String, m["caption"] as? String,
                (m["lat"] as? Number)?.toDouble(), (m["lon"] as? Number)?.toDouble(), (m["acc"] as? Number)?.toFloat(),
                m["place"] as? String, m["log"] as? String,
            )
        }.getOrNull()
    }
}

/** The entries file. Thread-safe; every write rewrites or appends one small file. */
class MemoryStore(private val file: File) {
    private val lock = Any()
    private var counter = 0

    fun newId(at: Long): String = synchronized(lock) { "m" + at.toString(36) + "-" + (counter++).toString(36) }

    fun all(): List<MemoryEntry> = synchronized(lock) {
        if (!file.isFile) return emptyList()
        file.readLines(Charsets.UTF_8).mapNotNull { if (it.isBlank()) null else MemoryEntry.fromJson(it) }
    }

    fun add(e: MemoryEntry): MemoryEntry = synchronized(lock) {
        file.parentFile?.mkdirs()
        file.appendText(e.toJson() + "\n", Charsets.UTF_8)
        e
    }

    fun update(e: MemoryEntry) = rewrite { list -> list.map { if (it.id == e.id) e else it } }

    /**
     * 4.2.2: changes the entry with [id] as it is in the file now (not a copy read earlier, which would undo a
     * change made in between: a photo, a caption, an address). Nothing happens when it's gone.
     */
    fun modify(id: String, change: (MemoryEntry) -> MemoryEntry) = rewrite { list -> list.map { if (it.id == id) change(it) else it } }

    /** 4.2.2: [e] becomes the only entry of its kind (the glasses' last-seen place is kept once, not once per drop). */
    fun putSingle(e: MemoryEntry) = rewrite { list -> list.filter { it.kind != e.kind } + e }

    /** 4.2.2: "forget all memories": everything the owner saved; the app's own entries ([MemoryRules.automatic]) stay. */
    fun forgetAll() = rewrite { list -> list.filter { MemoryRules.automatic(it) } }

    fun delete(id: String) = rewrite { list -> list.filter { it.id != id } }

    /** "Forget all memories". */
    fun clear() = synchronized(lock) { file.delete(); Unit }

    fun deleteKind(kind: MemoryKind) = rewrite { list -> list.filter { it.kind != kind } }

    fun latest(kind: MemoryKind): MemoryEntry? = all().lastOrNull { it.kind == kind }

    fun logs(): List<String> = all().filter { it.kind == MemoryKind.LOG }.mapNotNull { it.log }.distinct()

    private fun rewrite(change: (List<MemoryEntry>) -> List<MemoryEntry>) = synchronized(lock) {
        val next = change(all())
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(next.joinToString("") { it.toJson() + "\n" }, Charsets.UTF_8)
        if (!tmp.renameTo(file)) { file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8); tmp.delete() }
        Unit
    }
}

/** Prompts and the offline fallback for "ask my memory". */
object MemoryWire {
    /** How many entries go with a recall question. */
    const val RECALL_ENTRIES = 200

    const val CAPTION_PROMPT = "Describe this photo in one line for a memory index: objects, place, any text."

    fun stamp(at: Long, tz: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.US).apply { timeZone = tz }.format(Date(at))

    /** One entry as one line of text for the model (no photo, no uri). */
    fun line(e: MemoryEntry, tz: TimeZone = TimeZone.getDefault()): String = buildString {
        append(stamp(e.at, tz)).append(" | ").append(e.kind.label)
        e.log?.let { append(" (").append(it).append(")") }
        when {
            e.place != null -> append(" | at ").append(e.place)
            e.hasFix -> append(" | at ").append(String.format(Locale.US, "%.5f, %.5f", e.lat, e.lon))
        }
        if (e.text.isNotBlank()) append(" | said: ").append(e.text.trim())
        e.caption?.let { append(" | photo: ").append(it.trim()) }
    }

    /** The system prompt and the user turn for a recall question over the newest entries. */
    fun recall(entries: List<MemoryEntry>, question: String, replyLanguage: String, now: Long, tz: TimeZone = TimeZone.getDefault()): Pair<String, String> {
        val lang = Languages.byName(replyLanguage).name
        val system = "Answer only from these memory entries. Give the entry's time and place. If none answers, say so. " +
            "The answer is spoken through the user's glasses: one or two short sentences, plain text.\n" + AiWire.languageRule(lang)
        val list = entries.takeLast(RECALL_ENTRIES)
        val user = "Now: ${stamp(now, tz)}\nMemory entries, oldest first:\n" +
            (if (list.isEmpty()) "(none)" else list.joinToString("\n") { "- " + line(it, tz) }) +
            "\n\nQuestion: ${question.trim()}"
        return system to user
    }

    private val STOP = setOf("the", "a", "an", "my", "i", "is", "are", "was", "what", "where", "did", "do", "put", "leave", "left",
        "to", "of", "in", "on", "at", "it", "me", "you", "remember", "tell", "about", "that", "this", "for", "and", "or", "when")

    private fun words(s: String): Set<String> = s.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length > 1 && it !in STOP }
        .map { it.removeSuffix("s") }.toSet()

    /** Offline: the entry sharing the most words with the question (newest wins a tie), or null. */
    fun best(entries: List<MemoryEntry>, question: String): MemoryEntry? {
        val q = words(question)
        if (q.isEmpty()) return null
        var best: MemoryEntry? = null
        var score = 0
        for (e in entries) {
            val s = words(e.text + " " + (e.caption ?: "") + " " + (e.log ?: "") + " " + (e.place ?: "")).count { it in q }
            if (s > 0 && s >= score) { score = s; best = e }
        }
        return best
    }

    /** What the phone says for an offline hit. */
    fun spokenHit(e: MemoryEntry, now: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val what = e.text.ifBlank { e.caption ?: e.kind.label }
        val where = e.place?.let { " at $it" } ?: ""
        return "On ${SimpleDateFormat("EEEE d MMMM 'at' HH:mm", Locale.US).apply { timeZone = tz }.format(Date(e.at))}$where you said: $what."
    }

    /** "Remembered: my room is 412." */
    fun savedLine(e: MemoryEntry): String = when {
        e.kind == MemoryKind.PHOTO && e.text.isBlank() -> "Remembered this" + (e.place?.let { ", at $it" } ?: "") + "."
        else -> "Remembered: " + e.text.trim().removeSuffix(".") + "."
    }
}

/** 4.2 inspection log (#16): the CSV report shared with the photos. */
object InspectionReport {
    private fun cell(s: String?): String {
        val v = s ?: ""
        return if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v
    }

    fun csv(entries: List<MemoryEntry>, tz: TimeZone = TimeZone.getDefault()): String = buildString {
        append("time,log,note,tag,latitude,longitude,address,photo\r\n")
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = tz }
        for (e in entries) {
            append(listOf(
                f.format(Date(e.at)), e.log, e.text, e.caption,
                e.lat?.let { String.format(Locale.US, "%.6f", it) }, e.lon?.let { String.format(Locale.US, "%.6f", it) },
                e.place, e.photo?.substringAfterLast('/'),
            ).joinToString(",") { cell(it) }).append("\r\n")
        }
    }

    /** The log name in a spoken "log this in kitchen", cleaned; "General" when none. */
    fun cleanName(raw: String?): String = raw?.trim()?.replace(Regex("[^A-Za-z0-9 _-]"), "")?.take(40)?.trim()
        ?.replaceFirstChar { it.uppercase() }?.ifEmpty { null } ?: "General"
}
