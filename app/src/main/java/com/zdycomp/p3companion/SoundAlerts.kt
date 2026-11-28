package com.zdycomp.p3companion

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/*
 * 4.2 sound alerts (docs/FEATURE-RESEARCH.md §b #15): on-phone detectors on 16 kHz mic audio, no
 * library and no network. Smoke alarms beep the standard temporal-three pattern (three 0.5 s beeps,
 * 0.5 s apart, then 1.5 s of quiet), CO alarms the temporal-four pattern (four 0.1 s beeps), both near
 * 3 kHz; sirens are one loud tone sweeping between about 500 and 1800 Hz; appliances repeat a pure tone.
 * Goertzel filters measure how much of each 20 ms frame is one tone. Not a certified safety device.
 * Pure Kotlin, JVM-tested with synthetic sounds.
 */

enum class SoundAlert(val label: String, val spoken: String) {
    SMOKE("Smoke alarm pattern", "I hear a smoke alarm pattern."),
    CO("Carbon monoxide alarm pattern", "I hear a carbon monoxide alarm pattern."),
    SIREN("Siren", "I hear a siren."),
    BEEPS("Repeated beeping", "I hear repeated beeping, maybe an appliance."),
}

object Goertzel {
    /**
     * Share of the frame's energy in one tone at [hz] (0..1; about 1 for a pure tone on the bin), from the
     * Goertzel power over [n] samples starting at [off].
     */
    fun share(x: ShortArray, off: Int, n: Int, hz: Double, rate: Int, energy: Double): Double {
        if (energy <= 0) return 0.0
        val w = 2 * PI * hz / rate
        val k = 2 * cos(w)
        var s1 = 0.0; var s2 = 0.0
        for (i in 0 until n) {
            val s0 = x[off + i] + k * s1 - s2
            s2 = s1; s1 = s0
        }
        val p = s1 * s1 + s2 * s2 - k * s1 * s2
        return (p / (energy * n / 2.0)).coerceIn(0.0, 1.0)
    }
}

class SoundAlertDetector(private val rate: Int = 16_000, private val cooldownMs: Long = 30_000) {
    /** 20 ms frames. */
    val frameMs = 20
    private val n = rate * frameMs / 1000
    /** Every 50 Hz from 500 to 3600 Hz: sirens use up to 1800 Hz, alarms from 2700 Hz, beeps any of them. */
    private val bins = (0..62).map { 500.0 + it * 50.0 }
    private val shares = DoubleArray(bins.size)
    private val buf = ShortArray(n)
    private var fill = 0
    private var tMs = 0L
    private var lastAlertAt = -cooldownMs - 1

    // Run-length history of the ~3 kHz tone (on/off, ms), newest last, ~10 s.
    private data class Run(val on: Boolean, var ms: Int)
    private val alarmRuns = ArrayDeque<Run>()
    // Other tonal beeps (any frequency 500-3600 Hz).
    private val beepRuns = ArrayDeque<Run>()
    // Siren: the dominant low-band frequency of each tonal frame over the last 4 s.
    private val sirenTrack = ArrayDeque<Double>()

    /** Last frame's level (dBFS) and best tone share, for the screen. */
    var levelDb = -120.0; private set
    var toneShare = 0.0; private set

    /** Feeds audio; returns an alert when one is heard (at most one per [cooldownMs]). */
    fun feed(pcm: ShortArray, len: Int = pcm.size): SoundAlert? {
        var out: SoundAlert? = null
        var i = 0
        while (i < len) {
            val take = minOf(n - fill, len - i)
            System.arraycopy(pcm, i, buf, fill, take)
            fill += take; i += take
            if (fill == n) { fill = 0; frame()?.let { if (out == null) out = it } }
        }
        return out
    }

    private fun push(runs: ArrayDeque<Run>, on: Boolean) {
        val last = runs.lastOrNull()
        if (last != null && last.on == on) last.ms += frameMs else runs.addLast(Run(on, frameMs))
        var total = runs.sumOf { it.ms }
        while (total > 10_000 && runs.size > 1) total -= runs.removeFirst().ms
    }

    private fun frame(): SoundAlert? {
        tMs += frameMs
        var e = 0.0
        for (v in buf) e += v.toDouble() * v
        val rms = sqrt(e / n)
        levelDb = if (rms <= 0) -120.0 else 20 * log10(rms / 32768.0)
        val loud = levelDb > -50
        var alarm = 0.0; var siren = 0.0; var sirenHz = 0.0; var any = 0.0
        if (loud) for (i in bins.indices) {
            val hz = bins[i]
            val v = Goertzel.share(buf, 0, n, hz, rate, e)
            shares[i] = v
            if (v > any) any = v
            if (hz >= 2_700 && v > alarm) alarm = v
            if (hz <= 1_800 && v > siren) { siren = v; sirenHz = hz }
        }
        toneShare = max(any, max(alarm, siren))
        val alarmOn = alarm > 0.45
        push(alarmRuns, alarmOn)
        push(beepRuns, any > 0.45)
        if (siren > 0.45) sirenTrack.addLast(sirenHz) else sirenTrack.addLast(-1.0)
        while (sirenTrack.size > 4_000 / frameMs) sirenTrack.removeFirst()

        val found = when {
            temporal(alarmRuns, 4, 60..180, 60..180) -> SoundAlert.CO
            temporal(alarmRuns, 3, 380..700, 380..700) -> SoundAlert.SMOKE
            sirenHeard() -> SoundAlert.SIREN
            beeps() -> SoundAlert.BEEPS
            else -> null
        } ?: return null
        if (tMs - lastAlertAt < cooldownMs) return null
        lastAlertAt = tMs
        alarmRuns.clear(); beepRuns.clear(); sirenTrack.clear()
        return found
    }

    /** [count] tone runs in [onMs] separated by gaps in [gapMs], then a longer quiet (the pattern's pause) now. */
    private fun temporal(runs: ArrayDeque<Run>, count: Int, onMs: IntRange, gapMs: IntRange): Boolean {
        val list = runs.toList()
        if (list.size < count * 2) return false
        val tail = list.last()
        // The group ends with a quiet longer than the in-group gaps (or the pattern's 1.5 s / 5 s pause starting).
        if (tail.on || tail.ms < gapMs.last + 100) return false
        val group = list.subList(list.size - 1 - (count * 2 - 1), list.size - 1)
        if (group.size != count * 2 - 1 || !group.first().on) return false
        val before = list.getOrNull(list.size - 1 - count * 2)
        if (before != null && (before.on || before.ms < gapMs.first)) return false
        return group.withIndex().all { (i, r) -> if (i % 2 == 0) r.on && r.ms in onMs else !r.on && r.ms in gapMs }
    }

    private fun sirenHeard(): Boolean {
        val tonal = sirenTrack.filter { it > 0 }
        if (sirenTrack.size < 3_000 / frameMs || tonal.size < sirenTrack.size * 0.75) return false
        val lo = tonal.minOrNull() ?: return false; val hi = tonal.maxOrNull() ?: return false
        if (hi - lo < 300) return false
        // It has to move: a steady tone (a kettle whistle) is not a siren.
        var moves = 0; var prev = tonal.first()
        for (f in tonal) { if (kotlin.math.abs(f - prev) >= 50) moves++; prev = f }
        return moves >= 8
    }

    private fun beeps(): Boolean {
        val list = beepRuns.toList()
        // Judged once the beeping has stopped for 2 s (longer than the smoke pattern's 1.5 s pause).
        val tail = list.lastOrNull() ?: return false
        if (tail.on || tail.ms < 2_000) return false
        val ons = list.filter { it.on && it.ms in 60..1_200 }
        if (ons.size < 5) return false
        // Regular: similar lengths (an appliance), not speech.
        val avg = ons.map { it.ms }.average()
        return ons.all { kotlin.math.abs(it.ms - avg) < avg * 0.35 + 30 } && list.none { it.on && it.ms > 1_500 }
    }
}
