package com.zdycomp.p3companion

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Carries out an offline voice command (docs/VOICE-COMMANDS.md §2) on the phone and says what to
 * speak. Quick: anything slow (the glasses, the gallery, the AI) runs after the spoken reply, in
 * [Reply.after] or on its own. Lives with the screen ([AppHost]); call everything on the main thread. 4.3.0: the
 * commands for cut features are gone (video on the glasses, counts, Import, SupRevolt, Conversation translate,
 * text size and contrast); the Advanced › Experiments ones answer only when that experiment is on.
 */
class CommandRunner(private val a: AppHost) {

    /** What to say now (null = silence), in which voice, and what to do once it's said. */
    data class Reply(val say: String?, val after: (() -> Unit)? = null, val languageTag: String? = null)

    private val main = Handler(Looper.getMainLooper())
    private val prefs get() = a.prefs
    private val glasses get() = a.glasses
    private val assistant get() = a.assistant
    private var timerPhoto: Runnable? = null

    fun state() = CommandState(
        memoRecording = a.recorder.recording,
        liveViewOpen = a.liveOpen,
    )

    /** "Turn it on in Settings › Advanced" when [e] is off, else null. */
    private fun off(e: Experiment): Reply? =
        if (prefs.experiment(e)) null else Reply("${e.label} is an experiment. Turn it on in Settings, Advanced, first.")

    /** Stop also cancels a photo waiting on a voice timer. */
    fun cancelPending() {
        timerPhoto?.let { main.removeCallbacks(it) }
        timerPhoto = null
        a.features.cancelPending()
    }

    /** The app left the screen: a photo timer is dropped, but the find tone goes on (4.2.2). */
    fun release() {
        timerPhoto?.let { main.removeCallbacks(it) }
        timerPhoto = null
    }

    /** The spoken question before a command that needs a yes. */
    fun question(m: Match): String = when (m.id) {
        "gallery.delete_last" -> "Delete the last photo? Say yes or no."
        "ai.clear" -> "Clear this conversation? Say yes or no."
        // 4.2
        "mem.forget_all" -> "Forget all your memories? This can't be undone. Say yes or no."
        // 4.2.2: "forget that" names what it would delete (never the glasses' last-seen place) and waits for the yes.
        "mem.forget_last" -> MemoryRules.forgetQuestion(MemoryRules.lastForgettable(FeatureStores.memory(a.context).all()))
        else -> "Are you sure? Say yes or no."
    }

    private fun connected() = glasses.state == XkGlasses.State.READY || glasses.state == XkGlasses.State.BUSY

    private fun n(m: Match, k: String) = m.slots[k]?.toIntOrNull()

    fun run(m: Match): Reply = when (m.id) {
        // ---- camera and glasses ----
        "glasses.photo" -> {
            val secs = prefs.selfTimer
            if (secs > 0) photoIn(secs) else Reply("Taking a photo.", after = { a.whenConnected("take the photo") { glasses.takePhoto() } })
        }
        "glasses.photo_timer" -> photoIn((n(m, "n") ?: 5).coerceIn(1, 30))
        // 4.1
        "ai.voice_chat_start" -> if (assistant.voiceChatOn) Reply("Voice chat is already on.")
            else Reply("Voice chat on. Just talk.", after = { a.withMic { assistant.startVoiceChat() } })
        "ai.voice_chat_stop" -> if (!assistant.voiceChatOn) Reply("Voice chat isn't on.")
            else Reply(null, after = { assistant.endVoiceChat("you said stop voice chat") })
        "glasses.burst_photo" -> off(Experiment.BURST_PHOTO) ?: Reply("Burst photo: hold still for about ${prefs.burstCount * 6} seconds.", after = { a.whenConnected("take a burst photo") { a.burstPhoto() } })
        // 4.6.0: the Sharp shot is always there (no experiment to turn on first).
        "glasses.sharp_snapshot" -> if (!a.liveOpen) Reply("Open live view first; a Sharp shot combines its last pictures.")
            else Reply("Sharp shot. Hold still.", after = { a.liveSharpSnapshot() })
        "glasses.live_open" -> Reply("Opening live view.", after = { a.whenConnected("open live view") { a.show(Route.LIVE) } })
        "glasses.live_close" -> if (a.liveOpen) Reply("Live view closed.", after = { a.goBack() })
            else Reply("Live view isn't open.")
        "glasses.live_snapshot" -> if (a.liveSnapshot()) Reply("Snapshot saved.") else Reply("Open live view first.")
        "glasses.battery" -> glassesBattery()
        "glasses.status" -> Reply(when (glasses.state) {
            XkGlasses.State.READY, XkGlasses.State.BUSY -> "Connected to ${glasses.deviceName ?: prefs.glassesName ?: "your glasses"}."
            XkGlasses.State.CONNECTING -> "Connecting."
            XkGlasses.State.IDLE -> "Not connected."
        })
        "glasses.connect" -> when {
            connected() -> Reply("The glasses are already connected.")
            prefs.glassesAddress == null || prefs.userKey == null -> Reply("Set up the glasses first.", after = { a.show(Route.SETUP) })
            else -> Reply("Connecting to your glasses.", after = { a.withBluetooth { glasses.connect(prefs.glassesAddress!!, prefs.glassesName) } })
        }

        // ---- recording ----
        "rec.memo_start" -> off(Experiment.VOICE_MEMO) ?: when {
            a.recorder.recording -> Reply("A memo is already recording.")
            else -> Reply("Recording. Tap the glasses to stop.", after = { a.withMic(forRecording = true) { a.recorder.start() } })
        }
        "rec.memo_stop" -> if (!a.recorder.recording) Reply("Nothing is recording.")
            else { a.recorder.stop(); Reply("Memo saved.") }
        "rec.status" -> Reply(when {
            a.recorder.recording -> "Memo running for ${spokenDuration(a.recorder.elapsedMs() / 1000)}."
            else -> "Nothing is recording."
        })

        // ---- gallery ----
        "gallery.last_photo" -> lastPhoto()?.let { uri -> Reply("Opening your last photo.", after = { a.openMedia(uri, "image/jpeg") }) }
            ?: Reply("No photos yet.")
        "gallery.describe_last" -> lastPhoto()?.let { uri ->
            // 4.0: "what was in that picture" may carry the person's own question (from Gemini function calling).
            val q = m.slots["question"] ?: AiWire.photoPreset(0, prefs.replyLanguage)
            Reply("Looking at your last photo.", after = { assistant.askPhoto(uri, q, voice = true) })
        } ?: Reply("No photos yet.")
        "gallery.count" -> Reply(galleryCount())
        "gallery.delete_last" -> lastPhoto()?.let { uri ->
            Reply("Confirm on your phone.", after = { a.requestDelete(listOf(uri)) { a.toast("Deleted.") } })
        } ?: Reply("No photos yet.")

        // ---- assistant ----
        // 4.3.0: "what am I looking at" answers the cut seeing tools too (find, label, money, colour, people ahead).
        "ai.look" -> photoQuestion("Looking.", AiWire.photoPreset(0, prefs.replyLanguage))
        "ai.read_text" -> photoQuestion("Reading.", AiWire.photoPreset(3, prefs.replyLanguage))
        // 4.0: a photo and the person's own question about it ("is this mushroom safe to eat").
        FnCalls.ASK_VIEW -> m.slots["question"]?.let { photoQuestion("Looking.", it) } ?: Reply("What would you like to know about it?")
        "ai.identify" -> photoQuestion("Checking.", AiWire.photoPreset(1, prefs.replyLanguage))
        "ai.translate_view" -> {
            val lang = m.slots["lang"] ?: prefs.replyLanguage
            photoQuestion("Translating.", "Read all the text in this photo and translate it into $lang. Answer in $lang.")
        }
        "ai.repeat" -> assistant.lastAiLine()?.let { Reply(it) } ?: Reply("Nothing to repeat yet.")
        // 4.4.1: by voice the conversation is cleared without stopping the turn, so "Cleared." is said and voice chat goes on.
        "ai.clear" -> { assistant.clearHistory(); Reply("Cleared.") }

        // ---- translation ----
        "tr.start" -> Reply("Go ahead, I'm listening in ${prefs.translateFrom}.", after = {
            a.show(Route.ASSISTANT)
            main.post { if (assistant.phase == Assistant.Phase.IDLE) assistant.translate() }
        })
        "tr.set_pair" -> {
            m.slots["from"]?.let { prefs.translateFrom = it }
            m.slots["to"]?.let { prefs.translateTo = it }
            a.refresh()
            Reply("Translating ${prefs.translateFrom} to ${prefs.translateTo}.")
        }
        "tr.swap" -> {
            val f = prefs.translateFrom
            prefs.translateFrom = prefs.translateTo
            prefs.translateTo = f
            a.refresh()
            Reply("Now ${prefs.translateFrom} to ${prefs.translateTo}.")
        }
        "tr.say_in" -> {
            val phrase = m.slots["phrase"].orEmpty()
            val lang = m.slots["lang"] ?: prefs.translateTo
            Reply(null, after = { assistant.sayIn(phrase, lang) })
        }
        "tr.reply_language" -> {
            val lang = m.slots["lang"] ?: prefs.replyLanguage
            prefs.replyLanguage = lang
            a.refresh()
            Reply("$lang it is.", languageTag = Languages.byName(lang).tag)
        }

        // ---- phone ----
        "util.time" -> Reply("It's ${android.text.format.DateFormat.getTimeFormat(a.context).format(Date())}.")
        "util.date" -> Reply("Today is ${SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())}.")
        "util.phone_battery" -> {
            val bm = a.context.getSystemService(BatteryManager::class.java)
            val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = bm?.isCharging == true
            val phone = if (level in 0..100) "phone at $level percent" + (if (charging) ", charging" else "") else null
            // 4.0: a bare "battery" on camera glasses names both when the glasses are connected.
            val g = glasses.battery?.takeIf { connected() }
            Reply(when {
                g != null && phone != null -> "Glasses at $g percent" + (if (glasses.charging == true) ", charging" else "") + ", $phone."
                phone != null -> phone.replaceFirstChar { it.uppercase() } + "."
                else -> "I can't read the phone's battery."
            })
        }
        "util.timer" -> setTimer((n(m, "dur") ?: 60).coerceIn(1, 24 * 3600))
        "util.alarm" -> setAlarm(n(m, "h") ?: 7, n(m, "m") ?: 0, m.slots["ampm"] == "1")
        // 4.0: only the phone's torch, kept on until turned off; never the glasses' camera.
        "util.torch" -> off(Experiment.FLASHLIGHT) ?: Reply(TorchController.get(a.context).set(m.slots["onoff"]))
        "util.volume" -> volume(m.slots["dir"] == "up")

        // ---- navigation ----
        "nav.tab" -> {
            val r = Route.byName(m.slots["tab"]) ?: Route.SETTINGS
            Reply("${r.label}.", after = { a.show(r) })
        }

        // ---- settings ----
        "set.speak_answers" -> {
            val on = m.slots["onoff"] != "false"
            prefs.speakChatAnswers = on
            Reply(if (on) "I'll read answers aloud." else "Answers will be text only.")
        }
        "set.tap_to_talk" -> {
            val on = when (m.slots["onoff"]) { "true" -> true; "false" -> false; else -> !prefs.tapToTalk }
            prefs.tapToTalk = on
            Reply("Tap to talk ${if (on) "on" else "off"}.")
        }
        "set.speech_rate" -> {
            prefs.ttsRate = when (m.slots["dir"]) {
                "up" -> prefs.ttsRate + 0.15f
                "down" -> prefs.ttsRate - 0.15f
                else -> 1f
            }
            Reply(if (m.slots["dir"] == "normal") "Normal speed." else "Like this?")
        }
        "set.self_timer" -> {
            val want = n(m, "n") ?: 0
            val v = if (want <= 0) 0 else Prefs.TIMER_STEPS.filter { it > 0 }.minByOrNull { kotlin.math.abs(it - want) } ?: 0
            prefs.selfTimer = v
            Reply(if (v == 0) "Self-timer off." else "Self-timer $v seconds.")
        }

        // ---- where am I ----
        "acc.where_am_i" -> {
            val screen = "${a.route.label}. Glasses ${if (connected()) "connected" else "not connected"}."
            // 4.2: with Parking and where am I on and location allowed, "where am I" also says the street.
            if (prefs.experiment(Experiment.PLACES) && PhonePlace.allowed(a.context)) Reply(null, after = { a.features.whereAmI(screen) }) else Reply(screen)
        }

        // ---- help ----
        "sys.help" -> {
            assistant.note(VoiceCommands.coreHelpText())
            Reply(VoiceCommands.HELP_SPEECH)
        }
        // 4.2: the feature commands.
        else -> a.features.run(m) ?: Reply("I don't know how to do that yet.")
    }

    // ---------------- helpers ----------------

    private fun photoIn(secs: Int): Reply {
        cancelPending()
        return Reply("Photo in $secs seconds.", after = {
            glasses.addLog("Self-timer: $secs s (voice)")
            val r = Runnable {
                timerPhoto = null
                if (glasses.state == XkGlasses.State.READY) glasses.takePhoto() else a.toast("The glasses weren't ready for the photo.")
            }
            timerPhoto = r
            main.postDelayed(r, secs * 1000L)
        })
    }

    private fun photoQuestion(ack: String, question: String): Reply =
        if (!assistant.hasKey()) Reply(null, after = { a.keyNudge(voice = true) })
        else if (glasses.state != XkGlasses.State.READY) Reply(if (glasses.state == XkGlasses.State.BUSY) "The glasses are busy." else "The glasses aren't connected.")
        else Reply(ack, after = { assistant.captureAndAsk(question, voice = true) })

    private fun glassesBattery(): Reply {
        if (!connected()) return Reply("The glasses aren't connected.")
        val level = glasses.battery
        if (level != null) return Reply(batteryText())
        glasses.refresh()
        main.postDelayed({ assistant.say(if (glasses.battery != null) batteryText() else "The glasses didn't report their battery.") }, 1_500)
        return Reply("Checking.")
    }

    private fun batteryText() = "Glasses at ${glasses.battery} percent" + if (glasses.charging == true) ", charging." else "."

    private fun spokenDuration(totalSec: Long): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { "$it hour" + if (it == 1L) "" else "s" },
            m.takeIf { it > 0 }?.let { "$it minute" + if (it == 1L) "" else "s" },
            s.takeIf { it > 0 || (h == 0L && m == 0L) }?.let { "$it second" + if (it == 1L) "" else "s" },
        ).joinToString(" ")
    }

    /** The glasses' last photo, else the newest picture in the app's album. */
    private fun lastPhoto(): Uri? {
        glasses.lastPhoto?.let { return it }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("${Environment.DIRECTORY_PICTURES}/${prefs.albumName}/"))
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 1)
        }
        return runCatching {
            a.context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), args, null)?.use { c ->
                if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null
            }
        }.getOrNull()
    }

    private fun count(collection: Uri, dir: String): Int = runCatching {
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$dir/${prefs.albumName}/"))
        }
        a.context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), args, null)?.use { it.count } ?: 0
    }.getOrDefault(0)

    private fun galleryCount(): String {
        val photos = count(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_PICTURES)
        val videos = count(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_MOVIES)
        return "$photos photo${if (photos == 1) "" else "s"} and $videos video${if (videos == 1) "" else "s"} in ${prefs.albumName}."
    }

    private fun setTimer(secs: Int): Reply {
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "P3 Companion")
        return try {
            a.launch(i)
            Reply("Timer set for ${spokenDuration(secs.toLong())}.")
        } catch (e: ActivityNotFoundException) {
            Reply("No clock app can take timers.")
        } catch (e: SecurityException) {
            Reply("The clock app didn't let me set a timer.")
        }
    }

    private fun setAlarm(hourIn: Int, minute: Int, saidAmPm: Boolean): Reply {
        var hour = hourIn
        // No am or pm with a 12-hour clock: the next time it comes round.
        if (!saidAmPm && !android.text.format.DateFormat.is24HourFormat(a.context) && hour in 1..12) {
            val now = Calendar.getInstance()
            val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            val am = (hour % 12) * 60 + minute
            hour = if (am > nowMin || am + 12 * 60 <= nowMin) hour % 12 else hour % 12 + 12
        }
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "P3 Companion")
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute) }
        val spoken = android.text.format.DateFormat.getTimeFormat(a.context).format(cal.time)
        return try {
            a.launch(i)
            Reply("Alarm set for $spoken.")
        } catch (e: ActivityNotFoundException) {
            Reply("No clock app can take alarms.")
        } catch (e: SecurityException) {
            Reply("The clock app didn't let me set an alarm.")
        }
    }

    private fun volume(up: Boolean): Reply {
        val am = a.context.getSystemService(AudioManager::class.java) ?: return Reply(null)
        // 4.4.0: answers always play on media audio (call audio was cut from the voice path).
        val stream = AudioManager.STREAM_MUSIC
        repeat(2) { runCatching { am.adjustStreamVolume(stream, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) } }
        return Reply(if (up) "Louder." else "Quieter.")
    }
}
