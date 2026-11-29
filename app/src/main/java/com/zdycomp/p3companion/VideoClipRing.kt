package com.zdycomp.p3companion

/**
 * 4.2 "Save that" clip (docs/FEATURE-RESEARCH.md §b #13): while live view runs, the last [windowMs] of
 * H.264 access units are kept, always starting at a picture the decoder can start on ([isEntry]), so a saved
 * clip plays from its first frame. Pure Kotlin, JVM-tested; VideoPipeline feeds it and PreviewRecorder writes
 * the snapshot to an MP4 in the album. Live view's stream costs the glasses' battery, not this ring.
 */
class VideoClipRing<T>(
    val windowMs: Long,
    private val atNs: (T) -> Long,
    private val isEntry: (T) -> Boolean,
    private val maxItems: Int = 4_000,
) {
    private val q = ArrayList<T>()
    /** 4.2.2: the first unit is an entry kept from before a cut (the units right after it were dropped). */
    private var gapAfterFirst = false

    fun add(x: T) = synchronized(q) {
        q += x
        // Keep from the newest entry that is at or before the window's start (so the clip covers the whole window).
        val cutoff = atNs(x) - windowMs * 1_000_000
        var keepFrom = 0
        for (i in q.indices) {
            val y = q[i]
            if (atNs(y) > cutoff) break
            if (isEntry(y)) keepFrom = i
        }
        if (keepFrom > 0) { q.subList(0, keepFrom).clear(); gapAfterFirst = false }
        if (q.size > maxItems) cap()
    }

    /**
     * 4.2.2: over [maxItems] the oldest units go, but never the last entry: with rare key pictures (or only the
     * first) a plain cut dropped every entry and "save that" had nothing to start from after about two minutes.
     */
    private fun cap() {
        val cut = q.size - maxItems
        if ((cut until q.size).any { isEntry(q[it]) }) {
            q.subList(0, cut).clear()
            gapAfterFirst = false
            return
        }
        val e = (cut - 1 downTo 0).firstOrNull { isEntry(q[it]) }
        if (e == null) { q.subList(0, cut).clear(); return }
        val entry = q[e]
        q.subList(0, cut + 1).clear() // one more, so the entry fits within maxItems
        q.add(0, entry)
        gapAfterFirst = true
    }

    /** The kept units from the first entry on, oldest first; empty before the first entry. */
    fun snapshot(): List<T> = synchronized(q) {
        val i = q.indexOfFirst(isEntry)
        if (i < 0) emptyList() else q.subList(i, q.size).toList()
    }

    /** How many seconds a saved clip would hold now. */
    fun seconds(): Int = synchronized(q) {
        val s = snapshot()
        // After a cut the kept entry is older than the units that follow it: the clip's length is theirs.
        val from = if (gapAfterFirst && s.size > 2 && s.first() === q.firstOrNull()) s[1] else s.firstOrNull()
        if (s.size < 2 || from == null) 0 else ((atNs(s.last()) - atNs(from)) / 1_000_000_000L).toInt()
    }

    val size: Int get() = synchronized(q) { q.size }

    fun clear() = synchronized(q) { q.clear(); gapAfterFirst = false }

    companion object {
        const val DEFAULT_SECONDS = 30

        fun spoken(seconds: Int): String = when {
            seconds <= 0 -> "Live view hasn't sent enough video to save yet."
            seconds < 60 -> "Saved the last $seconds seconds."
            else -> "Saved the last ${seconds / 60} minute" + (if (seconds / 60 == 1) "" else "s") + "."
        }
    }
}
