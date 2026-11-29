package com.zdycomp.p3companion

import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * 4.2 spoken reminders (#3) and the check-in timer (#18). The time comes from the offline voice
 * command's slots (a duration, or a clock time with am/pm and "tomorrow"); the phone's AlarmManager
 * wakes the app, which speaks through the glasses with a notification as backup. Pure Kotlin.
 */

enum class ReminderKind { REMINDER, CHECKIN, CHECKIN_FOLLOWUP }

data class Reminder(val id: Int, val at: Long, val text: String, val kind: ReminderKind = ReminderKind.REMINDER, val done: Boolean = false) {
    fun toJson(): String = Json.write(linkedMapOf("id" to id, "at" to at, "text" to text, "kind" to kind.name, "done" to done))

    companion object {
        fun fromJson(s: String): Reminder? = runCatching {
            val m = Json.parse(s) as? Map<*, *> ?: return null
            Reminder(
                (m["id"] as? Number)?.toInt() ?: return null, (m["at"] as? Number)?.toLong() ?: return null, m["text"] as? String ?: "",
                ReminderKind.values().firstOrNull { it.name == m["kind"] } ?: ReminderKind.REMINDER, m["done"] == true,
            )
        }.getOrNull()
    }
}

object Reminders {
    /** A check-in not answered within this long sends the SOS prompt (FEATURE-RESEARCH #18). */
    const val CHECKIN_GRACE_MS = 2 * 60_000L

    /**
     * When a reminder said with [slots] fires: "dur" (seconds from now), or "h"/"m" (24-hour, from the
     * clock-time grammar) with "ampm" = "1" when am or pm was said and "day" = "tomorrow". Null when the
     * slots don't give a time.
     */
    fun at(slots: Map<String, String>, now: Long, tz: TimeZone = TimeZone.getDefault()): Long? {
        slots["dur"]?.toLongOrNull()?.let { return if (it in 1..7L * 24 * 3600) now + it * 1000 else null }
        val h = slots["h"]?.toIntOrNull() ?: return null
        val m = slots["m"]?.toIntOrNull() ?: 0
        if (h !in 0..23 || m !in 0..59) return null
        val saidAmPm = slots["ampm"] == "1"
        val tomorrow = slots["day"] == "tomorrow"
        fun next(hour: Int): Long {
            val c = Calendar.getInstance(tz).apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            if (tomorrow) c.add(Calendar.DAY_OF_YEAR, 1) else if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
            return c.timeInMillis
        }
        // "at 5" with no am or pm: the next 5 o'clock, morning or evening.
        if (!saidAmPm && h in 1..12) return minOf(next(h % 12), next(h % 12 + 12))
        return next(h)
    }

    /** "in 20 minutes", "at 5:30 PM", "tomorrow at 9:00 AM". */
    fun whenText(at: Long, now: Long, tz: TimeZone = TimeZone.getDefault(), h24: Boolean = false): String {
        val mins = ((at - now) / 60_000.0).let { kotlin.math.round(it).toLong() }
        if (mins in 1..90) return "in $mins minute" + if (mins == 1L) "" else "s"
        if (mins < 1) return "in under a minute"
        val time = SimpleDateFormat(if (h24) "HH:mm" else "h:mm a", Locale.US).apply { timeZone = tz }.format(Date(at))
        val day = { t: Long -> Calendar.getInstance(tz).apply { timeInMillis = t }.let { it.get(Calendar.YEAR) * 400 + it.get(Calendar.DAY_OF_YEAR) } }
        return when (day(at) - day(now)) {
            0 -> "at $time"
            1 -> "tomorrow at $time"
            else -> "on " + SimpleDateFormat("EEEE d MMMM", Locale.US).apply { timeZone = tz }.format(Date(at)) + " at $time"
        }
    }

    /** What is said when the reminder is set. */
    fun setLine(r: Reminder, now: Long, tz: TimeZone = TimeZone.getDefault(), h24: Boolean = false): String = when (r.kind) {
        ReminderKind.CHECKIN, ReminderKind.CHECKIN_FOLLOWUP -> "I'll check on you ${whenText(r.at, now, tz, h24)}."
        ReminderKind.REMINDER -> "I'll remind you ${whenText(r.at, now, tz, h24)}" + (if (r.text.isNotBlank()) " to ${r.text.trim().removeSuffix(".")}" else "") + "."
    }

    /** What is said when it fires. */
    fun fireLine(r: Reminder): String = when (r.kind) {
        ReminderKind.CHECKIN -> "Are you OK? Say I'm OK, or tap the notification, within two minutes."
        ReminderKind.CHECKIN_FOLLOWUP -> "You didn't answer the check-in. Tap the notification to send your SOS text."
        ReminderKind.REMINDER -> "Reminder: " + r.text.trim().removeSuffix(".").ifEmpty { "you asked me to remind you" } + "."
    }

    /** "What's coming up": the next three, spoken. */
    fun upcomingLine(list: List<Reminder>, now: Long, tz: TimeZone = TimeZone.getDefault(), h24: Boolean = false): String {
        val next = upcoming(list, now).take(3)
        if (next.isEmpty()) return "No reminders coming up."
        return next.joinToString(" ") { r ->
            val w = whenText(r.at, now, tz, h24).replaceFirstChar { it.uppercase() }
            if (r.kind == ReminderKind.REMINDER) "$w: ${r.text.trim().removeSuffix(".")}." else "$w: a check-in."
        }
    }

    fun upcoming(list: List<Reminder>, now: Long): List<Reminder> = list.filter { !it.done && it.at > now - 60_000 }.sortedBy { it.at }

    /** 4.2.2: what "cancel the last reminder" cancels: the reminder set most recently (highest id), never a check-in. */
    fun lastCreated(list: List<Reminder>, now: Long): Reminder? =
        upcoming(list, now).filter { it.kind == ReminderKind.REMINDER }.maxByOrNull { it.id }
}

/** The reminders file (app-private). */
class ReminderStore(private val file: File) {
    private val lock = Any()

    fun all(): List<Reminder> = synchronized(lock) {
        if (!file.isFile) emptyList() else file.readLines(Charsets.UTF_8).mapNotNull { if (it.isBlank()) null else Reminder.fromJson(it) }
    }

    private fun save(list: List<Reminder>) = synchronized(lock) {
        file.parentFile?.mkdirs()
        // Done ones older than a day are dropped.
        val keep = list.filter { !it.done || it.at > System.currentTimeMillis() - 24 * 3600_000L }
        file.writeText(keep.joinToString("") { it.toJson() + "\n" }, Charsets.UTF_8)
    }

    fun add(at: Long, text: String, kind: ReminderKind = ReminderKind.REMINDER): Reminder = synchronized(lock) {
        val list = all()
        val id = (list.maxOfOrNull { it.id } ?: 1000) + 1
        val r = Reminder(id, at, text.trim(), kind)
        save(list + r)
        r
    }

    fun get(id: Int): Reminder? = all().firstOrNull { it.id == id }

    fun markDone(id: Int) = synchronized(lock) { save(all().map { if (it.id == id) it.copy(done = true) else it }) }

    fun delete(id: Int) = synchronized(lock) { save(all().filter { it.id != id }) }

    /** Open check-ins (and their follow-ups) are answered: "I'm OK". Returns how many there were. */
    fun answerCheckIns(): List<Reminder> = synchronized(lock) {
        val open = all().filter { !it.done && it.kind != ReminderKind.REMINDER }
        save(all().map { r -> if (open.any { it.id == r.id }) r.copy(done = true) else r })
        open
    }
}
