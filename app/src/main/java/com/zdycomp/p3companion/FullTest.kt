package com.zdycomp.p3companion

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 4.2 Diagnostics › Full glasses test: one guided pass through every device test still open
 * (docs/PROTOCOL-RESEARCH.md §4, docs/HARDWARE-MAP.md T1 and T4, the media-key finding of §5, echo and
 * burst timing). This file is the plan, the safety rules and the report; FullTestScreen runs it. Pure
 * Kotlin, JVM-tested. Nothing flagged not-safe in the research docs can be sent through [SafeNodes].
 */

/** What the test pass may send to the glasses. Everything else is refused before it reaches the link. */
object SafeNodes {
    /** Read-only (action 1) requests from PROTOCOL-RESEARCH §4 R1-R3, plus the language list and battery. */
    val READS = linkedSetOf("1017", "5712", "5770", "1007", "2600", "4110", "2410", "2420", "1003")
    /**
     * 4.8.0: execute-form reads (action 3, no data): `C10A` reads the wake word switch (FINDINGS 2026-12-30 §1.4).
     * Its setter `C109` is never on any list here: only Rick's switch in Settings › Glasses sends it.
     */
    val EXEC_READS = setOf("C10A")
    /** Reversible writes, each only after the owner says yes on the screen (W1, W2). */
    val OPT_IN = setOf("2420", "5110", "5120")
    /** Never, whatever the caller asks: unbind/power, dials (flash), media delete, OTA, unknown media control, raw sensors. */
    val NEVER = setOf("102E", "3100", "3200", "3300", "7400", "102A", "102C", "5610", "5620", "1030", "1031", "1032",
        "9000", "9001", "1008", "A000", "A001", "1004", "4700")

    const val READ = 1
    const val WRITE = 2
    const val EXECUTE = 3

    /** Whether [node] with [action] may be sent. [optedIn] = the owner said yes to that write in this run. */
    fun allowed(node: String, action: Int, optedIn: Boolean = false): Boolean {
        val n = node.uppercase(Locale.ROOT)
        if (n in NEVER || n.length != 4) return false
        return when (action) {
            READ -> n in READS
            WRITE -> optedIn && n == "2420"
            EXECUTE -> n in EXEC_READS || (optedIn && (n == "5110" || n == "5120"))
            else -> false
        }
    }

    /** The 2420 round trip writes only a tag the glasses list themselves. */
    fun languageWriteOk(list: List<String>, tag: String): Boolean = tag in list && tag.length < PromptLanguage.TAG_BYTES

    /**
     * Find device (5110): ring once for 3 seconds; GUESS layout [count][seconds] (PROTOCOL-RESEARCH §2.3).
     * 4.2.1: the E13C-5 answers 5110 and 5120 with status 04 (not supported), see [ModelQuirks]; "find my
     * glasses" never sends them; only this opt-in test does.
     */
    val FIND_PAYLOAD = byteArrayOf(1, 3)

    /** Pushes the pass listens for (never sent): music control, find phone, touch, voice memo/photo button. */
    val LISTEN = setOf("5410", "5210", "5220", "C101", "C107", "5760", "57B1", "7320")
}

enum class FullStep(val title: String, val prompt: String, val windowMs: Long) {
    TAP("Tap once", "Tap the touch pad once now.", 7_000),
    DOUBLE("Double tap", "Double-tap the touch pad now.", 7_000),
    LONG("Long press", "Press and hold the touch pad for two seconds now.", 8_000),
    SWIPE_FWD("Swipe forward", "Swipe forward on the touch pad now.", 7_000),
    SWIPE_BACK("Swipe back", "Swipe back on the touch pad now.", 7_000),
    PHOTO_BUTTON("Photo button", "Press the photo button once now.", 12_000),
    REAR_BUTTON("Rear button", "Press the rear button once now.", 7_000),
    MEDIA_KEYS("Media keys", "Tap the touch pad five times, slowly, about one tap a second. The step ends when five taps have arrived.", 20_000),
    READS("Safe reads", "Reading 1017, 5712, 5770, 1007, 2600 and 4110 (read only), and the wake word switch C10A.", 15_000),
    CUSTOM_2B("2B frames", "Counting the 2B frames and their command ids since the glasses connected (never answered).", 0),
    LANGUAGE("Prompt language round trip", "Reading the prompt language, setting it to the same or English, reading it back, and setting it back.", 12_000),
    FIND("Find device", "Asking the glasses to ring once for 3 seconds (5110), then stop (5120).", 8_000),
    OGG("Gemini and the glasses' Opus", "Say \"this is the voice test\" now.", 12_000),
    ECHO("Echo and barge-in", "Stay quiet: the glasses speak a sentence while their mic listens.", 12_000),
    BURST("Photo timing", "Taking two photos to time them. Hold still.", 45_000),
    ;

    val guided: Boolean get() = this in GUIDED

    companion object {
        val GUIDED = setOf(TAP, DOUBLE, LONG, SWIPE_FWD, SWIPE_BACK, PHOTO_BUTTON, REAR_BUTTON, MEDIA_KEYS, OGG)
        val GESTURES = listOf(TAP, DOUBLE, LONG, SWIPE_FWD, SWIPE_BACK, PHOTO_BUTTON, REAR_BUTTON)
    }
}

/** Which steps run, in order, and why the others are skipped. */
data class FullTestPlan(val steps: List<FullStep>, val skipped: Map<FullStep, String>) {
    companion object {
        fun make(connected: Boolean, hasGemini: Boolean, language: Boolean, find: Boolean, glassesMic: Boolean = true): FullTestPlan {
            val skip = LinkedHashMap<FullStep, String>()
            val run = ArrayList<FullStep>()
            for (s in FullStep.values()) {
                val why = when {
                    !connected && s != FullStep.CUSTOM_2B -> "the glasses aren't connected"
                    s == FullStep.LANGUAGE && !language -> "not chosen (opt-in)"
                    s == FullStep.FIND && !find -> "not chosen (opt-in)"
                    s == FullStep.OGG && !hasGemini -> "needs a Gemini key (AI setup)"
                    (s == FullStep.OGG || s == FullStep.ECHO) && !glassesMic -> "the glasses' mic stream isn't available"
                    else -> null
                }
                if (why != null) skip[s] = why else run += s
            }
            return FullTestPlan(run, skip)
        }
    }
}

/** One captured input during a guided step: "key" (media key), "spp" (a push on the link) or "event". */
data class Capture(val source: String, val code: String, val atMs: Long, val heldMs: Long = -1)

object FullTest {
    enum class Status(val mark: String) { PASS("OK"), INFO("INFO"), NONE("NOTHING"), FAIL("FAIL"), SKIP("SKIPPED") }

    data class Result(val step: FullStep, val status: Status, val text: String)

    /** One gesture step: what arrived, by source, with gaps. */
    fun gestureLine(step: FullStep, caps: List<Capture>, startMs: Long): Result {
        if (caps.isEmpty()) return Result(step, Status.NONE, "nothing arrived (no media key and no push on the link)")
        val parts = caps.groupBy { it.source }.entries.joinToString("; ") { (src, l) ->
            val name = when (src) { "key" -> "media keys"; "spp" -> "link pushes"; else -> src }
            "$name: " + l.joinToString(", ") { c -> c.code + " @" + (c.atMs - startMs) + " ms" + if (c.heldMs >= 0) " (held ${c.heldMs} ms)" else "" }
        }
        return Result(step, Status.PASS, parts)
    }

    /**
     * R6: did the five taps come as media keys? [earlier] are the media keys the guided steps caught in this
     * pass: when this step caught none but they did, the keys stopped reaching the app's media session (4.2.0
     * reported "nothing" that way although every guided step had caught keys). [holding] whether the app's
     * session held the keys when the step started (null: unknown).
     */
    fun mediaKeyVerdict(caps: List<Capture>, taps: Int = 5, earlier: List<Capture> = emptyList(), holding: Boolean? = null,
                        byStep: Map<FullStep, List<String>> = emptyMap(), held: String? = null, provenPasses: Boolean = false): Result {
        val keys = caps.filter { it.source == "key" }
        val spp = caps.filter { it.source == "spp" }
        val codes = keys.groupingBy { it.code }.eachCount()
        val before = earlier.filter { it.source == "key" }
        // 4.2.3: which key each guided step got, and how the app held the keys during this step.
        val tail = (if (byStep.isEmpty()) "" else "; per step: " + keysByStep(byStep)) + (held?.let { "; keys $it" } ?: "")
        return when {
            keys.isNotEmpty() -> Result(FullStep.MEDIA_KEYS, Status.PASS,
                "taps arrive as media keys (AVRCP): ${keys.size} key events for $taps taps (" + codes.entries.joinToString { "${it.key} ×${it.value}" } + ")" +
                    (if (spp.isNotEmpty()) "; also ${spp.size} link pushes" else "") + tail)
            // 4.2.5: the guided steps already proved the taps reach the app's session: that is what this step checks.
            before.isNotEmpty() && provenPasses -> Result(FullStep.MEDIA_KEYS, Status.PASS,
                "taps reach the app's media session: the guided steps caught ${before.size} media keys (" +
                    before.groupingBy { it.code }.eachCount().entries.joinToString { "${it.key} ×${it.value}" } + "); none in this step itself" +
                    (if (spp.isNotEmpty()) "; ${spp.size} link pushes" else "") + tail)
            before.isNotEmpty() -> Result(FullStep.MEDIA_KEYS, Status.FAIL,
                "no media key reached the app's session in this step, but the guided steps caught ${before.size} (" +
                    before.groupingBy { it.code }.eachCount().entries.joinToString { "${it.key} ×${it.value}" } + "): taps do arrive as media keys; " +
                    (if (holding == false) "the app's media session had been handed back" else "the app held the session, so Android gave the keys to another app or the glasses sent none") +
                    (if (spp.isNotEmpty()) "; ${spp.size} link pushes" else "") + tail)
            spp.isNotEmpty() -> Result(FullStep.MEDIA_KEYS, Status.INFO, "no media keys; ${spp.size} link pushes (" + spp.map { it.code }.distinct().joinToString() + ")" + tail)
            else -> Result(FullStep.MEDIA_KEYS, Status.NONE, "no media key and no push: the taps go somewhere else (another app, or the glasses' own prompts)" + tail)
        }
    }

    /**
     * 4.2.5: what the media-key step asks. When the guided steps already got media keys it only asks for one more tap
     * (and passes without it); otherwise five slow taps.
     */
    fun mediaKeysPrompt(proven: Boolean): String =
        if (proven) "The guided steps already got your taps as media keys. Tap the touch pad once more to confirm, or just wait."
        else FullStep.MEDIA_KEYS.prompt

    /** 4.2.5: how many key presses end the media-key step early. */
    fun mediaKeysWanted(proven: Boolean): Int = if (proven) 1 else 5

    /** 4.2.3: "Tap once: KEYCODE_MEDIA_PAUSE; Double tap: KEYCODE_MEDIA_NEXT; Long press: none", in step order. */
    fun keysByStep(byStep: Map<FullStep, List<String>>): String =
        byStep.entries.sortedBy { it.key.ordinal }.joinToString("; ") { (step, codes) ->
            step.title + ": " + if (codes.isEmpty()) "none" else codes.groupingBy { it }.eachCount().entries.joinToString(", ") { if (it.value == 1) it.key else "${it.key} ×${it.value}" }
        }

    /** "1017: 4 B 00 00 00 00 (BIN)" / "1007: INVALID_URN" / "5712: no answer". */
    fun readLine(node: String, answered: Boolean, error: String?, hex: String?, json: String?): String = when {
        !answered -> "$node: no answer (unknown)"
        error != null -> "$node: $error"
        json != null -> "$node: $json"
        else -> "$node: " + (hex?.ifEmpty { "(empty)" } ?: "(empty)")
    }

    /** The 2B command ids seen: "cmd 01 ×3 (waits for an answer, never sent), cmd 02 ×1". */
    fun customLine(counts: Map<Int, Int>): Result =
        if (counts.isEmpty()) Result(FullStep.CUSTOM_2B, Status.NONE, "no 2B frames since the glasses connected")
        else Result(FullStep.CUSTOM_2B, Status.INFO, counts.entries.sortedBy { it.key }.joinToString(", ") { (id, n) ->
            "cmd %02X ×%d".format(id, n) + when (id) { 1 -> " (asks for an answer; not answered: layout unknown)"; 2 -> " (no answer needed)"; else -> "" }
        })

    /** Echo: how loud the glasses' own speech came back in their mic, against the quiet before it. */
    /**
     * 4.2.2: after the 2420 round trip the original language is written back whenever it may have changed: the write
     * of another tag was accepted (even if the read-back didn't answer), or the read-back shows another tag.
     */
    fun mustRestoreLanguage(writeAccepted: Boolean, target: String, original: String, readBack: String?): Boolean =
        (writeAccepted && target != original) || (readBack != null && readBack != original)

    fun echoLine(quietDb: Double, duringDb: Double, bargeThresholdDb: Double = 12.0): Result {
        val rise = duringDb - quietDb
        val verdict = when {
            rise < 6 -> "little echo: barge-in by voice should work"
            rise < bargeThresholdDb -> "some echo: barge-in works with the echo gate"
            else -> "strong echo: the reply is heard in the mic, keep barge-in on the tap"
        }
        return Result(FullStep.ECHO, Status.INFO, String.format(Locale.US, "quiet %.1f dB, while speaking %.1f dB (+%.1f dB): %s", quietDb, duringDb, rise, verdict))
    }

    fun burstLine(ms: List<Long>): Result =
        if (ms.isEmpty()) Result(FullStep.BURST, Status.FAIL, "no photo arrived")
        else Result(FullStep.BURST, Status.PASS, ms.joinToString(", ") { "%.1f s".format(Locale.US, it / 1000.0) } + " per photo; average " + "%.1f s".format(Locale.US, ms.average() / 1000.0))

    /** The shareable report. [secrets] (keys) are replaced wherever they appear. */
    fun report(
        appVersion: String, glasses: String, firmware: String?, at: Long, results: List<Result>, skipped: Map<FullStep, String>,
        pushCounts: Map<String, Int>, logTail: List<String>, secrets: List<String> = emptyList(),
    ): String {
        val text = buildString {
            append("P3 Companion $appVersion: full glasses test\n")
            append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(at))).append("\n")
            append("Glasses: $glasses").append(firmware?.let { ", firmware $it" } ?: "").append("\n\n")
            for (s in FullStep.values()) {
                val r = results.lastOrNull { it.step == s }
                when {
                    r != null -> append("[${r.status.mark}] ${s.title}: ${r.text}\n")
                    skipped[s] != null -> append("[${Status.SKIP.mark}] ${s.title}: ${skipped[s]}\n")
                    else -> append("[${Status.SKIP.mark}] ${s.title}: not reached\n")
                }
            }
            append("\nPushes heard during the pass (listen only): ")
            append(SafeNodes.LISTEN.joinToString(", ") { "$it ×${pushCounts[it] ?: 0}" }).append("\n")
            append("Sent nothing outside: reads of ${SafeNodes.READS.joinToString(", ")} and ${SafeNodes.EXEC_READS.joinToString(", ")} (action 3, no data); opt-in writes 2420, 5110/5120 only when chosen. 2B frames are never answered.\n")
            if (logTail.isNotEmpty()) { append("\nConnection log (last ${logTail.size} lines):\n"); logTail.forEach { append(it).append('\n') } }
        }
        return redact(text, secrets)
    }

    fun redact(text: String, secrets: List<String>): String {
        var t = text
        for (s in secrets) if (s.length >= 6) t = t.replace(s, AiWire.maskKey(s))
        return t
    }
}
