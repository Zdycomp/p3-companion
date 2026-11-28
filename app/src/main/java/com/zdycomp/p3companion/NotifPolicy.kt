package com.zdycomp.p3companion

import java.util.Locale

/*
 * 4.2 notification reader with a VIP filter (docs/FEATURE-RESEARCH.md §b #5). Read-only: the app reads
 * notifications only from the apps the owner chose (and, if names are set, only from those people), speaks
 * them through the glasses, and never replies, opens or sends anything. Everything else is only counted.
 * Pure Kotlin, JVM-tested; NotificationReader (the listener service) feeds it.
 */

data class NotifIn(
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val at: Long,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
)

object NotifPolicy {
    enum class Decision { SPEAK, QUEUE, COUNT, IGNORE }

    /** Quiet hours as minutes of the day; [start] == [end] means none. Wraps past midnight (22:00-07:00). */
    fun inQuiet(minuteOfDay: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> minuteOfDay in start until end
        else -> minuteOfDay >= start || minuteOfDay < end
    }

    /** "Alex, Sam Lee; Mom" → [alex, sam lee, mom]. */
    fun people(raw: String?): List<String> = raw.orEmpty().split(',', ';', '\n').map { it.trim().lowercase(Locale.ROOT) }.filter { it.length >= 2 }.distinct()

    fun isVip(n: NotifIn, vipApps: Set<String>, vipPeople: List<String>): Boolean {
        if (n.pkg !in vipApps) return false
        if (vipPeople.isEmpty()) return true
        val who = (n.title + " " + n.text.take(60)).lowercase(Locale.ROOT)
        return vipPeople.any { p -> Regex("(?<![a-z])" + Regex.escape(p) + "(?![a-z])").containsMatchIn(who) }
    }

    fun decide(
        n: NotifIn, ownPkg: String, readerOn: Boolean, vipApps: Set<String>, vipPeople: List<String>,
        paused: Boolean, quiet: Boolean, busy: Boolean,
    ): Decision = when {
        n.pkg == ownPkg || n.ongoing || n.groupSummary || (n.title.isBlank() && n.text.isBlank()) -> Decision.IGNORE
        !isVip(n, vipApps, vipPeople) -> Decision.COUNT
        !readerOn || paused || quiet -> Decision.QUEUE
        busy -> Decision.QUEUE
        else -> Decision.SPEAK
    }

    /** "Message from Alex: running late." (title is the sender in messaging apps). */
    fun spoken(n: NotifIn): String {
        val body = n.text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 220) it.take(217).trimEnd() + "…" else it }
        val who = n.title.trim()
        return when {
            who.isNotEmpty() && body.isNotEmpty() -> "Message from $who: ${body.removeSuffix(".")}."
            who.isNotEmpty() -> "${n.app}: ${who.removeSuffix(".")}."
            else -> "${n.app}: ${body.removeSuffix(".")}."
        }
    }

    /** Same notification posted again (messaging apps re-post on every update). */
    fun key(n: NotifIn): String = n.pkg + "|" + n.title.trim() + "|" + n.text.trim().take(120)

    /** "Who messaged me": senders of the queued VIP messages and the count of the rest. */
    fun whoLine(queued: List<NotifIn>, others: Int): String {
        val by = queued.groupBy { it.title.trim().ifEmpty { it.app } }
        val vip = if (by.isEmpty()) "No new messages from your VIPs" else by.entries.joinToString(", ") { (who, l) -> if (l.size == 1) who else "$who (${l.size})" }.let { "Messages from $it" }
        return "$vip." + if (others > 0) " $others other notification" + (if (others == 1) "" else "s") + "." else ""
    }
}
