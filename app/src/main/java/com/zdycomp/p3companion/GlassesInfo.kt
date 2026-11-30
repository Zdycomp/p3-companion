package com.zdycomp.p3companion

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 4.2.1: small facts from the 4.2.0 full glasses test on an E13C-5 (firmware 1.0.0), kept free of Android so
 * the JVM tests cover them: the glasses' storage (5712), what this model doesn't support, the raw sign-in reads
 * logged for later (1017, 2600), the voice-memo state pushes (5760), and the nudge to add a Gemini key.
 */

/** 5712 (read only): `{"total_memory":665338288,"remain_memory":665338288}`, bytes. */
object GlassesStorage {
    class Info(val freeBytes: Long, val totalBytes: Long) {
        val freeMb: Long get() = mb(freeBytes)
        val totalMb: Long get() = mb(totalBytes)
        /** "Glasses storage: 635 MB free of 635 MB". */
        val line: String get() = "Glasses storage: $freeMb MB free of $totalMb MB"
    }

    private const val MIB = 1024L * 1024L

    /** Whole MB (MiB), rounded to the nearest. */
    fun mb(bytes: Long): Long = (bytes + MIB / 2) / MIB

    private fun num(v: Any?): Long? = when (v) {
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull()
        else -> null
    }

    /** The storage from a parsed 5712 JSON object, or null when it isn't there or makes no sense. */
    fun parse(j: Map<*, *>?): Info? {
        if (j == null) return null
        val total = num(j["total_memory"]) ?: return null
        val free = num(j["remain_memory"]) ?: return null
        if (total <= 0 || free < 0 || free > total) return null
        return Info(free, total)
    }

    /** The same from the reply's JSON text. */
    fun parseText(json: String?): Info? {
        val total = FullRes.jsonNumber(json, "total_memory") ?: return null
        val free = FullRes.jsonNumber(json, "remain_memory") ?: return null
        if (total <= 0 || free < 0 || free > total) return null
        return Info(free, total)
    }
}

/** What a glasses model is known not to do (from the owner's own tests), so the app doesn't keep asking. */
object ModelQuirks {
    /** E13C-5, firmware 1.0.0: Find device 5110 [01 03] and its stop 5120 answer status 04 ("not supported"). */
    val E13C5_UNSUPPORTED = setOf("5110", "5120")

    fun isE13C5(model: String?, name: String? = null): Boolean =
        listOfNotNull(model, name).any { it.uppercase(Locale.ROOT).replace(" ", "").replace("-", "").contains("E13C5") }

    /**
     * The nodes this model doesn't support. An unknown model is treated as an E13C-5 (the only P3 tested),
     * so Find device is never assumed to work.
     */
    fun unsupported(model: String?, name: String? = null): Set<String> =
        if (model == null || isE13C5(model, name)) E13C5_UNSUPPORTED else emptySet()

    /** The note on the Find device switch in the full test. */
    const val FIND_NOTE = "Not supported on the E13C-5 (they answer status 04), so Find my glasses plays a tone instead. " +
        "Only this test sends 5110 / 5120, and only when you switch it on"
}

/** The raw sign-in reads kept in the log for later (read only): 1017 and 2600 aren't understood yet. */
object SignInReads {
    val NODES = listOf("1017", "2600")

    /** 4.2.3: how long the sign-in storage read (5712) waits; 1 s was just too short on an E13C-5 (it answered late). */
    const val STORAGE_TIMEOUT_MS = 2_500L

    /** 4.2.2: the reads are due for [device] only once per run of the app ([done]: the devices already read). */
    fun due(done: Set<String>, device: String): Boolean = device !in done

    /** "Sign-in read 2600 (raw, not understood yet): 00 08 00 12 00 3C 00 0C 00 0D 00". */
    fun line(node: String, hex: String?, error: String?): String = when {
        error != null -> "Sign-in read $node: $error"
        hex == null -> "Sign-in read $node: no answer"
        else -> "Sign-in read $node (raw, not understood yet): " + hex.ifEmpty { "(empty)" }
    }
}

/** 5760 pushes: the glasses' voice memo state, with the time and how long after the mic stream started. */
object MemoState {
    /** "5760 voice memo state 1 at 14:03:22.517, 3.8 s after the mic stream started". */
    fun line(state: Int?, wallMs: Long, sinceMicMs: Long?): String =
        "5760 voice memo state ${state ?: "-"} at " + SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(wallMs)) +
            (if (sinceMicMs != null && sinceMicMs >= 0) String.format(Locale.US, ", %.1f s after the mic stream started", sinceMicMs / 1000.0)
            else ", the app's mic stream was off")
}

/**
 * 4.2.1: with no Gemini key, one clear prompt (on app start and when a Gemini feature is used), a button to AI
 * setup, and the steps to get a free key in plain words. The key is never built in.
 */
object KeyNudge {
    const val MESSAGE = "Add a free Gemini key in AI setup to use voice chat, the Gemini voice and the smart features."
    /** Spoken after the first time in a run, when a voice request needs the key. */
    const val SHORT = "That needs a Gemini key. Add one in AI setup."
    const val WORKS_WITHOUT = "Without a key these still work: photos, live view, the flashlight, voice commands like \"take a picture\", " +
        "burst sharpening, saving your parking spot, and reminders spoken by the phone's voice."

    val STEPS = listOf(
        "Tap Open Google AI Studio below.",
        "Sign in with your Google account.",
        "Tap Get API key.",
        "Tap Create API key.",
        "Copy the key.",
        "Come back here, paste it in the box and tap Save key.",
        "Tap Test key.",
    )

    /** The steps as one numbered list. */
    fun stepsText(): String = STEPS.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")

    /** At app start: no Gemini key, not shown yet in this run, and not in the last [everyMs]. */
    fun startDue(hasGeminiKey: Boolean, shownThisRun: Boolean, lastShownAt: Long, now: Long, everyMs: Long = 20L * 3600 * 1000): Boolean =
        !hasGeminiKey && !shownThisRun && (lastShownAt <= 0 || now - lastShownAt >= everyMs || now < lastShownAt)

    /** What to say when a Gemini feature is used without the key: the whole prompt once a run, then the short line (by voice only). */
    fun spoken(spokenThisRun: Boolean, voice: Boolean): String? = when {
        !spokenThisRun -> MESSAGE
        voice -> SHORT
        else -> null
    }

    /** The AI setup's Test result in plain words. */
    fun testLine(modelsLine: String?, report: String?): String =
        if (modelsLine != null) "Your Gemini key works ($modelsLine)." else "The key didn't work: " + (report?.removePrefix("Couldn't read the model list: ") ?: "no answer") +
            ". Check that you copied the whole key."
}
