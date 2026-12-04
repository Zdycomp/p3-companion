package com.zdycomp.p3companion

import java.util.Locale

/**
 * 4.2.4: the Quick check's verdicts (live view with and without the audio link, one voice command round trip, three
 * guided taps). 4.3.0: the check grew into the Device check ([DeviceCheck]), which uses these lines; pure, JVM-tested.
 */

/** 4.2.4: one voice command round trip: what was heard, the command it matched (never run), the mic, or why not. */
data class CommandProbe(val heard: String?, val matchId: String?, val mic: String?, val glassesMic: Boolean, val error: String?)

object QuickCheck {
    const val LIVE_MS = 15_000L
    /** After the audio link opens, before counting: the Bluetooth media stream takes a moment to start. */
    const val SETTLE_MS = 2_000L
    /** How long live view may take to show its first picture. */
    const val FIRST_PICTURE_MS = 8_000L
    const val TAPS = 3
    const val TAP_WAIT_MS = 6_000L
    /** After the first key of a tap, the rest of that press (its up, a second key) is still counted. */
    const val TAP_TAIL_MS = 800L
    const val VOICE_PROMPT = "Say: take a picture."
    const val EXPECTED_COMMAND = "glasses.photo"
    /** Fewer pictures a second than this share with the audio link open counts as a cost. */
    const val COST_SHARE = 0.15

    /** One live view measurement. [audioPlaying]: the app's silent loop really played during it. */
    data class LiveRun(val label: String, val pictures: Long, val ms: Long, val dropped: Long, val bytes: Long, val audioPlaying: Boolean) {
        val fps: Double get() = if (ms <= 0) 0.0 else pictures * 1000.0 / ms
        val kbps: Double get() = if (ms <= 0) 0.0 else bytes * 8.0 / ms
    }

    /** One guided tap: the raw keys that arrived (names), the gestures they made, and how long after the prompt. */
    data class Tap(val index: Int, val keys: List<String>, val gestures: List<String>, val latencyMs: Long?)

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

    fun liveLine(r: LiveRun): String =
        "${r.label}: ${f1(r.fps)} fps (${r.pictures} pictures in ${r.ms / 1000} s), ${r.dropped} dropped, ${"%.0f".format(Locale.US, r.kbps)} kbps" +
            if (r.label.contains("audio link") && !r.audioPlaying) " (the audio link didn't open)" else ""

    /** "PASS …" / "WARN …" / "FAIL …" / "INFO …" for the live view comparison. */
    fun liveVerdict(without: LiveRun?, with: LiveRun?): String {
        if (without == null) return "FAIL  Live view: didn't open"
        if (without.pictures == 0L) return "FAIL  Live view: no pictures in ${without.ms / 1000} s"
        val base = "Live view ${f1(without.fps)} fps without app audio"
        if (with == null) return "INFO  $base; not measured with the audio link open"
        if (!with.audioPlaying) return "INFO  $base, ${f1(with.fps)} fps in the second run, but the audio link didn't open, so nothing was compared"
        val cost = 1.0 - with.fps / without.fps
        val slow = if (without.fps < 15.0) " Below 15 fps even without app audio." else ""
        return if (cost >= COST_SHARE)
            "WARN  $base, ${f1(with.fps)} fps with the audio link open (${(cost * 100).toInt()}% fewer pictures): keep \"Keep audio link open for taps\" off.$slow"
        else "PASS  $base, ${f1(with.fps)} fps with the audio link open: no clear cost.$slow"
    }

    fun voiceVerdict(p: CommandProbe?, expected: String = EXPECTED_COMMAND): String {
        if (p == null) return "FAIL  Voice: no answer from the voice check"
        val mic = p.mic?.let { " on the $it" } ?: ""
        val where = if (p.mic == null) "" else if (p.glassesMic) " (the glasses' mic)" else " (not the glasses' mic)"
        return when {
            p.error != null -> "FAIL  Voice: ${p.error}$mic"
            p.matchId == expected -> "PASS  Voice: heard \"${p.heard}\"$mic$where → the photo command (matched offline; not run)"
            p.matchId != null -> "WARN  Voice: heard \"${p.heard}\"$mic → ${p.matchId}, not the photo command"
            else -> "WARN  Voice: heard \"${p.heard}\"$mic, but no command matched"
        }
    }

    /** "KEYCODE_MEDIA_PLAY ×2, KEYCODE_MEDIA_PAUSE" from every tap's keys, in first-seen order. */
    fun keyCounts(taps: List<Tap>): String =
        taps.flatMap { it.keys }.groupingBy { it }.eachCount().entries.joinToString(", ") { if (it.value == 1) it.key else "${it.key} ×${it.value}" }

    fun tapVerdict(taps: List<Tap>, audioLinkSetting: Boolean): String {
        val got = taps.count { it.keys.isNotEmpty() }
        val lat = taps.mapNotNull { it.latencyMs }.takeIf { it.isNotEmpty() }?.let { ", about ${it.average().toLong()} ms after each prompt" } ?: ""
        val tip = if (!audioLinkSetting) " Try Settings › Glasses buttons › \"Keep audio link open for taps\" and run the check again." else ""
        val twice = if (taps.any { it.keys.size > 1 }) " (more than one key per tap)" else ""
        return when {
            taps.isEmpty() -> "SKIP  Taps: not tried"
            got == taps.size -> "PASS  Taps: $got of ${taps.size} arrived as media keys (${keyCounts(taps)})$lat$twice"
            got == 0 -> "FAIL  Taps: none of ${taps.size} arrived as a media key.$tip"
            else -> "WARN  Taps: $got of ${taps.size} arrived (${keyCounts(taps)})$lat.$tip"
        }
    }

    /** The one-screen summary: a title, the three verdicts, and what to do. */
    fun summary(without: LiveRun?, with: LiveRun?, liveSkipped: String?, probe: CommandProbe?, taps: List<Tap>, tapsSkipped: String?,
                audioLinkSetting: Boolean): List<String> = buildList {
        add("Quick check")
        add(liveSkipped?.let { "SKIP  Live view: $it" } ?: liveVerdict(without, with))
        add(voiceVerdict(probe))
        add(tapsSkipped?.let { "SKIP  Taps: $it" } ?: tapVerdict(taps, audioLinkSetting))
        advice(without, with, taps, tapsSkipped == null, audioLinkSetting)?.let { add("INFO  $it") }
    }

    /** One line on the audio-link setting from what was measured, or null when there's nothing to say. */
    fun advice(without: LiveRun?, with: LiveRun?, taps: List<Tap>, tapsTried: Boolean, audioLinkSetting: Boolean): String? {
        val allTaps = tapsTried && taps.isNotEmpty() && taps.all { it.keys.isNotEmpty() }
        val costly = without != null && with != null && with.audioPlaying && without.fps > 0 && 1.0 - with.fps / without.fps >= COST_SHARE
        return when {
            allTaps && audioLinkSetting && costly -> "Every tap arrived and the audio link costs live view: try \"Keep audio link open for taps\" off."
            allTaps && !audioLinkSetting -> "Every tap arrived without the audio link: keep \"Keep audio link open for taps\" off."
            tapsTried && !allTaps && !audioLinkSetting -> "Some taps were lost without the audio link: turn on \"Keep audio link open for taps\" and run the check again."
            else -> null
        }
    }
}
