package com.zdycomp.p3companion

import java.util.Locale

/**
 * 4.3.0 (plan §2.8): the stage stamps of one voice turn, so the latency table can be filled from a log: key down,
 * mic open, first speech, end of speech, transcript, request sent, first token, first audio (elapsedRealtime ms, 0 =
 * not reached). Pure Kotlin, JVM-tested; [Assistant] marks them and logs [line] once the first audio plays.
 */
class VoiceStamps {
    var keyAt = 0L
    var micAt = 0L
    var speechAt = 0L
    var endAt = 0L
    var transcriptAt = 0L
    var requestAt = 0L
    var tokenAt = 0L
    var audioAt = 0L
    /** How the words reached the AI: "phone recognizer", "Gemini transcript", "audio in the request"… */
    var path: String? = null

    fun reset() { keyAt = 0; micAt = 0; speechAt = 0; endAt = 0; transcriptAt = 0; requestAt = 0; tokenAt = 0; audioAt = 0; path = null }

    /** Marks a stage once (the first time it's reached in this turn). */
    fun mark(stage: Stage, now: Long) {
        when (stage) {
            Stage.KEY -> if (keyAt == 0L) keyAt = now
            Stage.MIC -> if (micAt == 0L) micAt = now
            Stage.SPEECH -> if (speechAt == 0L) speechAt = now
            Stage.END -> if (endAt == 0L) endAt = now
            Stage.TRANSCRIPT -> if (transcriptAt == 0L) transcriptAt = now
            Stage.REQUEST -> if (requestAt == 0L) requestAt = now
            Stage.TOKEN -> if (tokenAt == 0L) tokenAt = now
            Stage.AUDIO -> if (audioAt == 0L) audioAt = now
        }
    }

    enum class Stage(val label: String) {
        KEY("key"), MIC("mic open"), SPEECH("first speech"), END("end of speech"), TRANSCRIPT("transcript"),
        REQUEST("request sent"), TOKEN("first token"), AUDIO("first audio"),
    }

    private fun at(s: Stage): Long = when (s) {
        Stage.KEY -> keyAt; Stage.MIC -> micAt; Stage.SPEECH -> speechAt; Stage.END -> endAt
        Stage.TRANSCRIPT -> transcriptAt; Stage.REQUEST -> requestAt; Stage.TOKEN -> tokenAt; Stage.AUDIO -> audioAt
    }

    /**
     * "Voice stages: key → mic open 240 ms, mic open → first speech 900 ms, …; end of speech → first audio 1810 ms
     * (Gemini transcript)". Only the stages reached are listed, each against the last one reached before it.
     */
    fun line(): String {
        val reached = Stage.values().filter { at(it) > 0 }
        val parts = reached.zipWithNext { a, b -> "${a.label} → ${b.label} ${(at(b) - at(a)).coerceAtLeast(0)} ms" }
        val total = if (endAt > 0 && audioAt > 0) "; end of speech → first audio ${(audioAt - endAt).coerceAtLeast(0)} ms" else ""
        return "Voice stages: " + (if (parts.isEmpty()) "none" else parts.joinToString(", ")) + total + (path?.let { " ($it)" } ?: "")
    }

    /** End of speech to first audio in ms, or null when either wasn't reached. */
    fun endToAudioMs(): Long? = if (endAt > 0 && audioAt > 0) (audioAt - endAt).coerceAtLeast(0) else null

    companion object {
        private const val PREFIX = "Voice stages: "

        /** The end-of-speech → first-audio figure from a logged [line] (for the Device check report), or null. */
        fun endToAudio(line: String): Long? =
            Regex("end of speech → first audio (\\d+) ms").find(line)?.groupValues?.get(1)?.toLongOrNull()

        fun isStagesLine(line: String): Boolean = line.contains(PREFIX)

        /** "Median end of speech → first audio 1420 ms over 3 turns" from logged lines, or null with none. */
        fun summary(lines: List<String>): String? {
            val ms = lines.mapNotNull { endToAudio(it) }.sorted()
            if (ms.isEmpty()) return null
            val median = ms[ms.size / 2]
            return String.format(Locale.US, "Median end of speech → first audio %d ms over %d turn%s", median, ms.size, if (ms.size == 1) "" else "s")
        }
    }
}

/**
 * 4.3.0 (plan §2.3): the phone's recognizer on the phone's mic. 4.4.0: it is the only listener there (the app's own
 * WAV recording sent to Gemini after a recognizer miss was cut: it was the path that stalled 15 s). Pure Kotlin.
 */
object PhoneFirst {
    /** A partial that is a whole offline command ends the listen when it stays the same this long (not the 700 ms). */
    const val STABLE_MS = 350L

    /**
     * Whether a partial's [match] may end the listen early: a command, but not one that takes free words after it
     * (a question, a phrase, a note) or a yes/no, which the final result handles.
     */
    fun partialCommand(match: Match?): Boolean {
        val id = match?.id ?: return false
        if (id in OPEN_ENDED || id.startsWith("sys.")) return false
        return match.slots.keys.none { it in FREE_SLOTS }
    }

    private val OPEN_ENDED = setOf("tr.say_in", "mem.save", "mem.ask", "log.add", "nav.to", "gallery.describe_last", FnCalls.ASK_VIEW)
    private val FREE_SLOTS = setOf("question", "phrase", "note", "q", "place", "what")
}

/** 4.3.0 (plan §2.4): each stored answer is capped for the request (less prefill), the screen keeps it whole. */
object HistoryCap {
    const val ANSWER_CHARS = 400

    fun answer(text: String): String = if (text.length <= ANSWER_CHARS) text else text.take(ANSWER_CHARS - 1).trimEnd() + "…"
}
