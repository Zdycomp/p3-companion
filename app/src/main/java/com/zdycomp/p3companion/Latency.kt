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

/** 4.3.0 (plan §2.3): the phone's recognizer first for the phone and call-audio mics. Pure Kotlin. */
object PhoneFirst {
    /** A partial that is a whole offline command ends the listen when it stays the same this long (not the 700 ms). */
    const val STABLE_MS = 350L

    /** The recognizer listens first whenever there is one; hold to talk keeps the app's own recording. */
    fun useRecognizer(available: Boolean, holdToTalk: Boolean): Boolean = available && !holdToTalk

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

    /** After the recognizer heard nothing (or broke), Gemini listens once more on the same mic. */
    fun fallBackToGemini(code: Int): Boolean = code in setOf(
        android.speech.SpeechRecognizer.ERROR_NO_MATCH, android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        android.speech.SpeechRecognizer.ERROR_CLIENT, android.speech.SpeechRecognizer.ERROR_SERVER,
        android.speech.SpeechRecognizer.ERROR_NETWORK, android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY, -1,
    )
}

/** 4.3.0 (plan §2.3): the glasses' audio inside the chat request, one round trip instead of two. Pure Kotlin. */
object AudioInChat {
    /** The user turn's text when the question is the attached audio. */
    const val ASK = "Answer the spoken question in the attached audio."
    /** The system prompt's extra rule. */
    const val RULE = "The user's question is the attached audio clip: listen to it and answer that, or call a function for it. " +
        "If the clip has no clear speech, say you didn't catch that, in one short sentence."
    /** The chat line until the parallel transcript arrives. */
    const val PLACEHOLDER = "(spoken question; writing it down…)"
    const val UNHEARD = "(spoken question)"

    /**
     * Only a chat turn to Gemini with the app's functions, when nothing needs the words before the request: not the
     * Device check's voice step ([probe]), not a waiting yes or no, not look with me (a picture rides already).
     */
    fun allowed(chat: Boolean, gemini: Boolean, setting: Boolean, tools: Boolean, probe: Boolean, confirm: Boolean, frame: Boolean): Boolean =
        chat && gemini && setting && tools && !probe && !confirm && !frame

    /** A failure that the two-step way may not share (the request was refused), so that turn is asked again that way. */
    fun fallBack(e: Throwable): Boolean = e is AiException && e.httpCode in setOf(400, 413, 415, 422, 500)
}

/** 4.3.0: Settings › Microphone: Automatic keeps the app's order; Phone or Glasses put that first. Pure Kotlin. */
object MicPick {
    fun forChoice(c: Prefs.MicChoice): MicRoute? = when (c) {
        Prefs.MicChoice.AUTO -> null
        Prefs.MicChoice.PHONE -> MicRoute.PHONE
        Prefs.MicChoice.GLASSES -> MicRoute.GLASSES_SCO
    }

    /**
     * [routes] with [first] tried first. The phone stays as the last resort; Phone alone uses only the phone. Glasses
     * puts [first] ahead, then the other glasses mic the app had, then the phone.
     */
    fun apply(routes: List<MicRoute>, first: MicRoute?): List<MicRoute> = when (first) {
        null -> routes
        MicRoute.PHONE -> listOf(MicRoute.PHONE)
        MicRoute.GLASSES_SCO, MicRoute.GLASSES_SPP -> {
            (listOf(first) + routes.filter { it != MicRoute.PHONE && it != first } + MicRoute.PHONE).distinct()
        }
    }
}

/** 4.3.0 (plan §2.4): each stored answer is capped for the request (less prefill), the screen keeps it whole. */
object HistoryCap {
    const val ANSWER_CHARS = 400

    fun answer(text: String): String = if (text.length <= ANSWER_CHARS) text else text.take(ANSWER_CHARS - 1).trimEnd() + "…"
}
