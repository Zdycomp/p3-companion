package com.zdycomp.p3companion

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale

/**
 * 4.2.4: Diagnostics › Quick check, one button and about a minute: live view's pictures a second for 15 s without
 * any app audio and 15 s with the silent audio link open (what 4.2.3 always did on screen), one voice command round
 * trip ("say: take a picture", matched offline, nothing run) and three guided taps. One screen of results and a log
 * to share. [QuickCheck] is the pure part (JVM-tested); [QuickCheckRun] drives the phone and the glasses.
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

/**
 * 4.2.4: runs the Quick check on the main thread (each step schedules the next), then hands back the summary lines and
 * a log to share. [onLine] gets each line as it happens.
 */
class QuickCheckRun(private val a: MainActivity, private val onLine: (String) -> Unit, private val done: (List<String>, String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val g = a.glasses
    private val log = StringBuilder()
    private var without: QuickCheck.LiveRun? = null
    private var withAudio: QuickCheck.LiveRun? = null
    private var liveSkipped: String? = null
    private var probe: CommandProbe? = null
    private val taps = mutableListOf<QuickCheck.Tap>()
    private var tapsSkipped: String? = null
    private var savedGesture: ((Gesture) -> Unit)? = null
    private var savedTouch: ((String, ByteArray) -> Unit)? = null
    private val gestures = mutableListOf<Pair<Long, String>>()
    private val pushes = mutableListOf<Pair<Long, String>>()
    private val startedAt = SystemClock.elapsedRealtime()
    private var finished = false

    private fun now() = SystemClock.elapsedRealtime()
    private fun note(s: String) { log.appendLine("${(now() - startedAt) / 1000.0}s  $s"); g.addLog("Quick check: $s") }
    private fun line(s: String) { note(s); onLine(s) }
    private fun connected() = g.state == XkGlasses.State.READY || g.state == XkGlasses.State.BUSY

    fun run() {
        log.appendLine("P3 Companion quick check")
        log.appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, app ${a.appVersion()}")
        log.appendLine("Glasses: ${g.model ?: "?"}, firmware ${g.firmware ?: "?"}, ${if (connected()) "connected" else "not connected"}")
        log.appendLine("Gemini key: ${if (a.assistant.hasKey()) "set" else "not set"}; Keep audio link open for taps: ${if (a.prefs.keepAudioLink) "on" else "off"}")
        log.appendLine("Keys: ${HardwareKeys.describe()}")
        // Taps during the check are counted, never acted on.
        savedGesture = HardwareKeys.onGesture
        savedTouch = a.touchTap
        HardwareKeys.onGesture = { gs -> gestures += now() to gs.label }
        a.touchTap = { node, _ -> pushes += now() to node }
        if (a.assistant.phase != Assistant.Phase.IDLE || a.assistant.voiceChatOn) a.assistant.stop()
        line("INFO  about a minute: live view twice (15 s each), one voice command, three taps")
        live()
    }

    // ---------------- live view, with and without the audio link ----------------

    private fun live() {
        if (g.state != XkGlasses.State.READY) { liveSkipped = "the glasses aren't connected (or are busy)"; line("SKIP  Live view: $liveSkipped"); voice(); return }
        line("INFO  live view: opening")
        g.openPreview { err ->
            if (err != null) { liveSkipped = err; line("FAIL  Live view: $err"); closeLive(); return@openPreview }
            val p0 = g.livePictures
            waitFor(QuickCheck.FIRST_PICTURE_MS, { g.livePictures > p0 }) { ok ->
                if (!ok) { without = QuickCheck.LiveRun("Without app audio", 0, QuickCheck.FIRST_PICTURE_MS, 0, 0, false); closeLive(); return@waitFor }
                // A moment for a claim clip or a reply that just played to leave the link.
                main.postDelayed({
                    measure("Without app audio") { r ->
                        without = r
                        line("INFO  " + QuickCheck.liveLine(r))
                        HardwareKeys.testAudioLink(a, true)
                        main.postDelayed({
                            measure("With the audio link open") { r2 ->
                                withAudio = r2
                                line("INFO  " + QuickCheck.liveLine(r2))
                                HardwareKeys.testAudioLink(a, false)
                                closeLive()
                            }
                        }, QuickCheck.SETTLE_MS)
                    }
                }, 1_000)
            }
        }
    }

    private fun measure(label: String, then: (QuickCheck.LiveRun) -> Unit) {
        val p0 = g.livePictures; val d0 = g.liveDropped; val b0 = g.liveBytes; val t0 = now()
        var audio = false
        // The loop is sampled halfway through: "playing" then means it played during the count.
        main.postDelayed({ audio = HardwareKeys.loopPlaying() }, QuickCheck.LIVE_MS / 2)
        main.postDelayed({
            then(QuickCheck.LiveRun(label, g.livePictures - p0, now() - t0, g.liveDropped - d0, g.liveBytes - b0, audio))
        }, QuickCheck.LIVE_MS)
    }

    private fun closeLive() {
        HardwareKeys.testAudioLink(a, false)
        if (g.preview != XkGlasses.Preview.OFF || g.liveOpening) g.closePreview(immediate = true)
        main.postDelayed({ voice() }, 1_500)
    }

    // ---------------- one voice command round trip ----------------

    private fun voice() {
        line("INFO  voice: say \"take a picture\" after the prompt")
        speakThen(QuickCheck.VOICE_PROMPT) {
            var answered = false
            val t0 = now()
            val timeout = Runnable {
                if (answered) return@Runnable
                answered = true
                a.assistant.stop()
                probe = CommandProbe(null, null, a.assistant.micInUse, false, "no answer in 20 s")
                line(QuickCheck.voiceVerdict(probe)); taps()
            }
            main.postDelayed(timeout, 20_000)
            a.assistant.checkCommand { p ->
                if (answered) return@checkCommand
                answered = true
                main.removeCallbacks(timeout)
                probe = p
                note("voice round trip ${now() - t0} ms" + (a.assistant.lastVoiceError?.let { "; $it" } ?: ""))
                line(QuickCheck.voiceVerdict(p))
                // The spoken answer has finished (the probe answers after it): the taps next.
                main.postDelayed({ taps() }, 500)
            }
        }
    }

    // ---------------- three guided taps ----------------

    private fun taps() {
        if (!connected()) { tapsSkipped = "the glasses aren't connected"; line("SKIP  Taps: $tapsSkipped"); finish(); return }
        HardwareKeys.pinned = true
        HardwareKeys.setActive(a, true)
        main.postDelayed({ note("keys: " + HardwareKeys.describe()); tap(1) }, 600)
    }

    private fun tap(i: Int) {
        if (i > QuickCheck.TAPS) { finish(); return }
        speakThen("Tap the glasses once. Tap $i of ${QuickCheck.TAPS}.") {
            val t0 = now()
            val g0 = gestures.size
            waitFor(QuickCheck.TAP_WAIT_MS, { HardwareKeys.rawSince(t0).any { it.down } || gestures.size > g0 }) { ok ->
                main.postDelayed({
                    val keys = HardwareKeys.rawSince(t0).filter { it.down }
                    val made = gestures.drop(g0).map { it.second }
                    val first = keys.firstOrNull()?.atMs ?: gestures.drop(g0).firstOrNull()?.first
                    val t = QuickCheck.Tap(i, keys.map { it.name }, made, first?.let { it - t0 })
                    taps += t
                    line((if (keys.isNotEmpty()) "INFO  " else "WARN  ") + "tap $i: " +
                        (if (keys.isEmpty()) "no media key" else keys.joinToString { it.name } + " after ${t.latencyMs} ms") +
                        (if (made.isNotEmpty()) " → ${made.joinToString()}" else ""))
                    tap(i + 1)
                }, if (ok) QuickCheck.TAP_TAIL_MS else 0)
            }
        }
    }

    // ---------------- the end ----------------

    private fun finish() {
        if (finished) return
        finished = true
        HardwareKeys.onGesture = savedGesture
        a.touchTap = savedTouch
        HardwareKeys.pinned = false
        HardwareKeys.testAudioLink(a, false)
        HardwareKeys.refresh(a, a.assistant.voiceChatOn, a.prefs.mediaKeysAlways)
        val sum = QuickCheck.summary(without, withAudio, liveSkipped, probe, taps, tapsSkipped, a.prefs.keepAudioLink)
        log.appendLine()
        sum.forEach { log.appendLine(it) }
        if (pushes.isNotEmpty()) log.appendLine("Link pushes during the check: " + pushes.joinToString { "${it.second} at ${(it.first - startedAt) / 1000.0}s" })
        log.appendLine("Raw keys during the check: " + HardwareKeys.rawSince(startedAt).joinToString { "${it.name} ${if (it.down) "down" else "up"} at ${(it.atMs - startedAt) / 1000.0}s" }
            .ifEmpty { "none" })
        log.appendLine()
        log.appendLine("Connection log (last lines):")
        g.logLines(60).forEach { log.appendLine(it) }
        if (!a.assistant.speech.speaking && a.assistant.phase == Assistant.Phase.IDLE) a.assistant.say("Quick check done.")
        done(sum, log.toString())
    }

    // ---------------- helpers ----------------

    /** Speaks [text] (the assistant's voice), then [then] once it's quiet again (at most 8 s). */
    private fun speakThen(text: String, then: () -> Unit) {
        if (a.assistant.phase != Assistant.Phase.IDLE) a.assistant.stop()
        a.assistant.say(text)
        main.postDelayed({ waitFor(8_000, { a.assistant.phase == Assistant.Phase.IDLE }) { then() } }, 150)
    }

    /** Checks [cond] every 100 ms for up to [ms]; [then] gets whether it came true. */
    private fun waitFor(ms: Long, cond: () -> Boolean, then: (Boolean) -> Unit) {
        val end = now() + ms
        val check = object : Runnable {
            override fun run() {
                val ok = runCatching(cond).getOrDefault(false)
                if (ok || now() >= end) then(ok) else main.postDelayed(this, 100)
            }
        }
        check.run()
    }
}
