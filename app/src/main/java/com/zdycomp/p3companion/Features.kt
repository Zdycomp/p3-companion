package com.zdycomp.p3companion

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import java.io.File
import java.util.Calendar

/**
 * 4.2: carries out the feature commands (docs/FEATURE-RESEARCH.md §b top 25; docs/VOICE-COMMANDS.md §4.2)
 * for CommandRunner, the same way: a short spoken reply now, the slow part (a photo, a location fix, Gemini)
 * afterwards, its result spoken through the glasses and shown in the chat. Lives with the activity; main thread.
 * Everything is kept on the phone; a photo or text goes to Gemini only for the request that needs it.
 */
class FeatureRunner(private val a: MainActivity) {

    private val main = Handler(Looper.getMainLooper())
    private val prefs get() = a.prefs
    private val glasses get() = a.glasses
    private val assistant get() = a.assistant
    private val memory get() = FeatureStores.memory(a)
    private val reminders get() = FeatureStores.reminders(a)

    private fun reply(say: String?, after: (() -> Unit)? = null) = CommandRunner.Reply(say, after)

    /** 4.2.1: a Gemini feature with no key: the AI setup button, and the prompt spoken once (then a short line). */
    private fun noKey() = reply(null, after = { a.keyNudge(voice = true) })

    private fun connected() = glasses.state == XkGlasses.State.READY || glasses.state == XkGlasses.State.BUSY
    private fun key(): String? = prefs.aiKey(prefs.aiProvider)
    private fun geminiKey(): String? = prefs.aiKey(AiProvider.GEMINI)
    private fun now() = System.currentTimeMillis()
    private fun h24() = android.text.format.DateFormat.is24HourFormat(a)

    /** Speaks [text] now or after the current turn, and shows it in the chat. */
    private fun say(text: String) = assistant.say(text)

    // ---------------- state the matcher reads ----------------

    /**
     * 4.2.2: the open guide. A guide saved before the app last closed isn't opened by itself (a tap would be "next"
     * without the owner knowing); "resume the guide" opens it. It closes by itself after [GuidePolicy.IDLE_MS] unused.
     */
    var guide: TaskGuide? = null
        get() {
            val g = field ?: return null
            if (GuidePolicy.expired(guideUsedAt, now())) {
                field = null
                glasses.addLog("Guide closed: ${GuidePolicy.IDLE_MS / 60_000} minutes without a step (say \"resume the guide\" to go on)")
                main.post { a.refresh() }
                return null
            }
            return g
        }
        private set
    private var guideUsedAt = 0L
    private var docPages = ArrayList<Uri>()
    var docScanning = false; private set
    var docText: String? = null; private set
    private var lastAgain: Match? = null
    private var suggestions: List<FeatureWire.Suggestion> = emptyList()
    private var sosPending: Runnable? = null
    var lookOn = false; private set
    private var lastState: XkGlasses.State? = null

    val meetingRecording: Boolean get() = MeetingRecorder.recording

    fun state(s: CommandState): CommandState = s.copy(
        meetingRecording = MeetingRecorder.recording, guideActive = guide?.finished == false,
        docScanning = docScanning, docReady = docText != null,
    )

    /** "Stop" also cancels an SOS countdown and the find tone. */
    fun cancelPending() {
        sosPending?.let { main.removeCallbacks(it); sosPending = null; say("SOS cancelled.") }
        FindTone.stop()
    }

    /**
     * A gesture while a feature is open: during the document scan a tap adds a page and the rear button or a hold
     * ends it, during a guide a tap is "next" and a double tap (media "next" on these glasses) repeats, and any tap
     * cancels an SOS countdown or stops the find tone. True when used.
     */
    fun onGesture(action: HwAction, g: Gesture): Boolean {
        val use = FeatureGestures.decide(action, g, sosPending != null, FindTone.playing, docScanning, guide?.finished == false)
        when (use) {
            FeatureGestures.Use.NONE -> return false
            FeatureGestures.Use.CANCEL_SOS -> cancelPending()
            FeatureGestures.Use.STOP_FIND_TONE -> { FindTone.stop(); say("Found them.") }
            FeatureGestures.Use.DOC_PAGE -> runNow(Match("doc.page"))
            FeatureGestures.Use.DOC_DONE -> runNow(Match("doc.done"))
            FeatureGestures.Use.GUIDE_REPEAT -> runNow(Match("guide.repeat"))
            FeatureGestures.Use.GUIDE_NEXT -> runNow(Match("guide.next"))
        }
        return true
    }

    /** 4.2.3: a feature started or ended: the media keys follow (owned while one runs, [KeyOwnership.featureRunning]). */
    private fun keysChanged() = HardwareKeys.refresh(a, assistant.voiceChatOn, prefs.mediaKeysAlways)

    private fun runNow(m: Match) { run(m)?.let { r -> r.say?.let { say(it) }; r.after?.invoke() } }

    /** Called when the glasses' link changes: a drop saves where they were last seen (#17). */
    fun glassesChanged() {
        val st = glasses.state
        val was = lastState
        lastState = st
        val connectedNow = st == XkGlasses.State.READY || st == XkGlasses.State.BUSY
        if (was == XkGlasses.State.READY && st == XkGlasses.State.IDLE) {
            // 4.2.1: the time is kept even without a location, so "find my glasses" can always say when they were last connected.
            // 4.2.2: one entry, replaced at each drop (it used to pile up and crowd recall).
            if (PhonePlace.allowed(a)) PhonePlace.current(a, 6_000, 50f) { loc -> memory.putSingle(entry(MemoryKind.GLASSES_SEEN, "the glasses disconnected", loc)) }
            else memory.putSingle(entry(MemoryKind.GLASSES_SEEN, "the glasses disconnected", null))
        }
        HardwareKeys.refresh(a, assistant.voiceChatOn, prefs.mediaKeysAlways)
        if (!connectedNow && lookOn && st == XkGlasses.State.IDLE) stopLook("the glasses disconnected")
    }

    private fun entry(kind: MemoryKind, text: String, loc: Location?, photo: Uri? = null, caption: String? = null, log: String? = null) = MemoryEntry(
        memory.newId(now()), now(), kind, text, photo?.toString(), caption, loc?.latitude, loc?.longitude, loc?.accuracy, null, log,
    )

    // ---------------- running a command ----------------

    /** The reply for a feature command, or null when [m] isn't one. */
    fun run(m: Match): CommandRunner.Reply? = when (m.id) {
        // ---- memory (#1) ----
        "mem.save" -> saveMemory(m.slots["note"], m.slots["photo"] == "1")
        "mem.ask" -> askMemory(m.slots["q"].orEmpty())
        "mem.list" -> reply("Your memories.", after = { a.showFeatures(FeaturesScreen.MEMORY) })
        "mem.forget_all" -> { memory.forgetAll(); reply("All memories forgotten.") }
        // 4.2.2: asked with a spoken yes first (VoiceCommands), and never the glasses' last-seen place.
        "mem.forget_last" -> MemoryRules.lastForgettable(memory.all())?.let { e -> memory.delete(e.id); reply("Forgot: " + (e.text.ifBlank { e.caption ?: e.kind.label }).take(80) + ".") }
            ?: reply("There's nothing to forget.")

        // ---- places (#2, #21) ----
        "park.save" -> saveSpot(if (m.slots["kind"] == "place") MemoryKind.PLACE else MemoryKind.PARKING)
        "park.find" -> findSpot()
        "park.directions" -> (memory.latest(MemoryKind.PARKING) ?: memory.latest(MemoryKind.PLACE))?.takeIf { it.hasFix }?.let { e ->
            reply("Opening walking directions to your car.", after = { openMaps(Geo.walkTo(e.lat!!, e.lon!!)) })
        } ?: reply("I don't have a parking spot saved. Say \"I parked here\" next time.")
        "loc.where" -> reply("Checking where you are.", after = { a.withLocation { whereAmI(null) } })
        "nav.to" -> m.slots["place"]?.let { p -> reply("Opening walking directions to $p.", after = { openMaps(Geo.walkTo(p)) }) } ?: reply("Where to?")

        // ---- reminders and check-ins (#3, #18) ----
        "rem.set" -> setReminder(m.slots, ReminderKind.REMINDER)
        "checkin.set" -> setReminder(m.slots, ReminderKind.CHECKIN)
        "rem.upcoming" -> reply(Reminders.upcomingLine(reminders.all(), now(), h24 = h24()))
        // 4.2.2: the reminder set most recently, not the one furthest away (that could be a check-in).
        "rem.cancel" -> Reminders.lastCreated(reminders.all(), now())?.let { r ->
            reminders.delete(r.id); ReminderScheduler.cancel(a, r.id)
            reply("Cancelled the reminder" + (if (r.text.isNotBlank()) " to ${r.text}" else "") + ".")
        } ?: reply("No reminders to cancel.")
        "checkin.ok" -> {
            val open = reminders.answerCheckIns()
            open.forEach { ReminderScheduler.cancel(a, it.id); FeatureNotify.cancel(a, ReminderReceiver.NOTIFY_BASE + it.id) }
            reply(if (open.isEmpty()) "Good to hear." else "Good. Check-in cancelled.")
        }
        "sos.start" -> sos()

        // ---- "save that" clip (#13) ----
        "clip.save" -> a.liveView()?.takeIf { a.currentScreen == MainActivity.SCREEN_LIVE }?.let { lv ->
            reply(null, after = { lv.saveClip { line -> say(line) } })
        } ?: reply("Open live view first; it keeps the last 30 seconds.")

        // ---- look with me (#4) ----
        "look.start" -> startLook()
        "look.stop" -> if (lookOn) { stopLook(null); reply("Stopped looking.") } else reply("Look with me isn't on.")

        // ---- notifications (#5) ----
        "notif.read" -> readNotifications()
        "notif.who" -> reply(if (!NotificationReader.enabled(a)) "Allow notification access on the Features screen first." else NotifPolicy.whoLine(NotifQueue.peek(), NotifQueue.others))
        "notif.pause" -> { prefs.notifPaused = true; reply("Notifications paused. Say resume notifications to hear them again.") }
        "notif.resume" -> { prefs.notifPaused = false; reply(if (prefs.notifReader) "I'll read your VIP notifications again." else "Turn on the notification reader on the Features screen first.") }

        // ---- meetings (#6) ----
        "meet.start" -> startMeeting()
        "meet.stop" -> stopMeeting()
        "meet.summary" -> MeetingRecorder.meetings(a).firstOrNull()?.let { d ->
            MeetingRecorder.summary(d)?.let { s -> reply(null, after = { assistant.note(s); assistant.readAloud(s) }) }
                ?: reply(if (MeetingRecorder.processing) "The summary is still being written." else "That meeting has no summary yet.")
        } ?: reply("No meetings recorded yet.")

        // ---- task guide (#7) ----
        "guide.start" -> startGuide(m.slots["task"].orEmpty())
        "guide.next" -> guideStep { it.next() }
        "guide.back" -> guideStep { it.back() }
        "guide.repeat" -> guide?.let { reply(it.spoken()) } ?: reply("No guide is open. Say \"walk me through\" and the task.")
        "guide.left" -> guide?.let { reply(it.leftLine()) } ?: reply("No guide is open.")
        "guide.stop" -> if (guide != null) { setGuide(null); reply("Guide closed.") } else reply("No guide is open.")
        "guide.resume" -> resumeGuide()
        "guide.check" -> guide?.current?.let { s -> photoAsk("Checking.", FeatureWire.checkStep(s.text, prefs.replyLanguage)) } ?: reply("No guide step to check.")

        // ---- seeing (#8, #9, #22, #23) ----
        "ai.find" -> again(m) { photoAsk("Looking for ${m.slots["thing"]}.", FeatureWire.find(m.slots["thing"].orEmpty(), prefs.replyLanguage), liveOk = true) }
        "ai.label" -> again(m) { photoAsk("Reading the label.", FeatureWire.label(prefs.replyLanguage), burst = prefs.readingBurst, shortSpoken = true) }
        "ai.money" -> again(m) { photoAsk("Checking the money.", FeatureWire.money(prefs.replyLanguage)) }
        "ai.detailed" -> again(m) { photoAsk("Looking around.", FeatureWire.detailed(prefs.replyLanguage)) }
        "color.pattern" -> again(m) { photoAsk("Looking at the pattern.", FeatureWire.pattern(prefs.replyLanguage), liveOk = true) }
        "color.what" -> again(m) { picture("Checking the colour.") { bmp -> colour(bmp) } }
        "people.ahead" -> again(m) { picture("Looking.") { bmp -> FaceTools.spokenPeople(bmp) } }
        "feat.again" -> lastAgain?.let { run(it) } ?: reply("Nothing to do again yet.")

        // ---- documents (#10) ----
        "doc.start" -> startDoc()
        "doc.page" -> if (!docScanning) reply("Say \"read this document\" first.") else docPage()
        "doc.done" -> if (!docScanning) reply("No document is being scanned.") else docDone()
        "doc.read" -> docText?.let { t -> reply(null, after = { assistant.readAloud(t) }) } ?: reply("No document scanned yet.")
        "doc.summary" -> docText?.let { t -> textAsk("Summarising.", FeatureWire.docSummary(t, prefs.replyLanguage)) } ?: reply("No document scanned yet.")
        "doc.ask" -> docText?.let { t -> textAsk("Looking in the document.", FeatureWire.docQuestion(t, m.slots["q"].orEmpty(), prefs.replyLanguage)) } ?: reply("No document scanned yet.")

        // ---- briefing and calendar (#11, #20) ----
        "brief.run" -> reply(null, after = { briefing() })
        "cal.next" -> reply(null, after = { a.withCalendar { events -> say(Briefing.next(events, now(), h24 = h24())) } })
        "cal.today" -> reply(null, after = { a.withCalendar { events -> say(Briefing.today(events, now(), h24 = h24())) } })

        // ---- sound alerts (#15) ----
        "sound.on" -> if (SoundWatch.running) reply("Already listening for alarms.") else reply("Listening for alarms with the phone's mic. This is not a certified safety device.", after = {
            a.withMic(forRecording = true) {
                // 4.2.2: the check holds the app-wide objects only, never this activity.
                val asst = assistant; val memo = a.recorder
                SoundWatch.start(a) { asst.phase != Assistant.Phase.IDLE || asst.voiceChatOn || memo.recording || MeetingRecorder.recording }?.let { say(it) }
                a.refresh()
            }
        })
        "sound.off" -> if (!SoundWatch.running) reply("Sound alerts aren't on.") else { SoundWatch.stop(a); a.refresh(); reply("Stopped listening for alarms.") }

        // ---- inspection log (#16) ----
        "log.new" -> { prefs.currentLog = m.slots["log"].orEmpty(); reply("New log: ${prefs.currentLog}.") }
        "log.add" -> logThis(m.slots["log"], m.slots["note"])
        "log.count" -> { val n = memory.all().count { it.kind == MemoryKind.LOG && it.log == prefs.currentLog }; reply("$n item" + (if (n == 1) "" else "s") + " in the ${prefs.currentLog} log.") }
        "log.export" -> exportLog()

        // ---- find my glasses (#17) ----
        "glasses.find" -> findGlasses()

        // ---- translation reply helper (#24) ----
        "tr.suggest" -> suggestReplies()
        "tr.say_choice" -> suggestions.getOrNull((m.slots["n"]?.toIntOrNull() ?: 1) - 1)?.let { s ->
            reply(null, after = { assistant.speech.speak(s.reply, Languages.byName(prefs.translateTo).tag, throughCall = false) { } })
        } ?: reply("Ask \"what should I say\" first.")

        // ---- settings (#23, #25) ----
        "set.blur_faces" -> {
            prefs.blurFaces = when (m.slots["onoff"]) { "true" -> true; "false" -> false; else -> !prefs.blurFaces }
            reply(if (prefs.blurFaces) "Faces will be blurred before a photo goes to the AI, unless you ask about a person." else "Face blurring off.")
        }
        "set.detailed" -> {
            prefs.detailedDescriptions = when (m.slots["onoff"]) { "true" -> true; "false" -> false; else -> !prefs.detailedDescriptions }
            reply("Detailed descriptions ${if (prefs.detailedDescriptions) "on" else "off"}.")
        }
        "nav.features" -> reply("Features.", after = { a.showFeatures() })
        else -> null
    }

    private fun again(m: Match, go: () -> CommandRunner.Reply): CommandRunner.Reply { lastAgain = m; return go() }

    // ---------------- memory ----------------

    private fun saveMemory(note: String?, photo: Boolean): CommandRunner.Reply {
        if (photo && !connected()) return reply("Connect the glasses to remember what you see, or say \"remember that\" and the words.")
        val text = note?.trim().orEmpty()
        return reply(if (photo) "Remembering this." else MemoryWire.savedLine(MemoryEntry("", 0, MemoryKind.NOTE, text)), after = {
            val e0 = entry(if (photo) MemoryKind.PHOTO else MemoryKind.NOTE, text, null)
            memory.add(e0)
            // 4.2.2: every later change is made to the entry as it is then (by id), so none undoes another.
            if (PhonePlace.allowed(a)) PhonePlace.current(a, 4_000, 50f) { loc ->
                if (loc != null) {
                    memory.modify(e0.id) { it.copy(lat = loc.latitude, lon = loc.longitude, accuracy = loc.accuracy) }
                    PhonePlace.address(a, loc.latitude, loc.longitude) { addr -> if (addr != null) memory.modify(e0.id) { it.copy(place = addr) } }
                }
            }
            if (photo) takePhoto { uri ->
                if (uri == null) { say("The photo didn't come through, but I kept the note."); return@takePhoto }
                memory.modify(e0.id) { it.copy(photo = uri.toString()) }
                caption(uri) { cap ->
                    memory.modify(e0.id) { it.copy(caption = cap) }
                    say(if (cap != null) "Remembered: $cap" else "Remembered this.")
                }
            }
        })
    }

    private fun caption(uri: Uri, done: (String?) -> Unit) {
        val k = key() ?: run { done(null); return }
        FeatureStores.io.execute {
            val cap = runCatching {
                val raw = ImagePrep.jpegForAi(a.contentResolver, uri, 960)
                val jpeg = if (prefs.blurFaces) FaceTools.blur(raw) else raw
                AiClient.ask(prefs.aiProvider, k, prefs.aiModel(prefs.aiProvider), "Answer with one line, plain text.", listOf(AiTurn(true, MemoryWire.CAPTION_PROMPT)), jpeg).trim().take(200)
            }.getOrNull()
            main.post { done(cap) }
        }
    }

    private fun askMemory(q: String): CommandRunner.Reply {
        // 4.2.2: the glasses' last-seen place isn't something the owner asked to remember.
        val all = MemoryRules.recallable(memory.all())
        if (all.isEmpty()) return reply("Your memory is empty. Say \"remember that\" and something to keep.")
        val k = key() ?: return reply(MemoryWire.best(all, q)?.let { MemoryWire.spokenHit(it, now()) } ?: "I couldn't find that in your memories.")
        return reply("Checking your memories.", after = {
            val (system, user) = MemoryWire.recall(all, q, prefs.replyLanguage, now())
            textAskRaw(system, user, k) { ans, err -> say(ans ?: err ?: "I couldn't check your memories.") }
        })
    }

    // ---------------- places ----------------

    private fun saveSpot(kind: MemoryKind): CommandRunner.Reply = reply(if (kind == MemoryKind.PARKING) "Saving your parking spot." else "Marking this spot.", after = {
        a.withLocation {
            PhonePlace.current(a, 10_000, 20f) { loc ->
                if (loc == null) { say("I couldn't get a location fix. Try again outside or near a window."); return@current }
                val e = entry(kind, if (kind == MemoryKind.PARKING) "parked here" else "marked spot", loc)
                memory.add(e)
                say((if (kind == MemoryKind.PARKING) "Parking spot saved" else "Spot saved") + ", accurate to about ${Geo.spokenDistance(loc.accuracy.toDouble(), prefs.imperialUnits)}.")
                PhonePlace.address(a, loc.latitude, loc.longitude) { addr -> if (addr != null) memory.modify(e.id) { it.copy(place = addr) } }
                if (kind == MemoryKind.PARKING && prefs.parkingPhoto && glasses.state == XkGlasses.State.READY) takePhoto { uri ->
                    if (uri != null) memory.modify(e.id) { it.copy(photo = uri.toString()) }
                }
            }
        }
    })

    private fun findSpot(): CommandRunner.Reply {
        val spot = memory.latest(MemoryKind.PARKING) ?: memory.latest(MemoryKind.PLACE)
            ?: return reply("I don't have a parking spot saved. Say \"I parked here\" when you park.")
        if (!spot.hasFix) return reply("That spot has no location.")
        return reply("Checking.", after = {
            a.withLocation {
                PhonePlace.current(a, 6_000, 25f) { here ->
                    if (here == null) { say("I couldn't get your location." + (spot.place?.let { " You parked near $it." } ?: "")); return@current }
                    PhonePlace.heading(a) { heading ->
                        val what = if (spot.kind == MemoryKind.PARKING) "your car" else "the spot"
                        say(Geo.spokenTo(what, here.latitude, here.longitude, spot.lat!!, spot.lon!!, heading, prefs.imperialUnits) +
                            (spot.place?.let { " It's near $it." } ?: "") + " Say \"take me to my car\" for walking directions.")
                    }
                }
            }
        })
    }

    /** "You're near 12 Main Street, Cranston." [prefix] is said first (the screen answer for "where am I"). */
    fun whereAmI(prefix: String?) {
        PhonePlace.current(a, 6_000, 50f) { loc ->
            if (loc == null) { say((prefix?.let { "$it " } ?: "") + "I couldn't get your location."); return@current }
            PhonePlace.address(a, loc.latitude, loc.longitude) { addr ->
                say((prefix?.let { "$it " } ?: "") + (addr?.let { "You're near $it." } ?: String.format(java.util.Locale.US, "You're at %.4f, %.4f.", loc.latitude, loc.longitude)))
            }
        }
    }

    private fun openMaps(uri: String) {
        try { a.launch(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) } catch (e: ActivityNotFoundException) { a.snack("No maps app on this phone.") }
    }

    // ---------------- reminders ----------------

    private fun setReminder(slots: Map<String, String>, kind: ReminderKind): CommandRunner.Reply {
        val at = Reminders.at(slots, now()) ?: return reply("When should I remind you?")
        val r = reminders.add(at, if (kind == ReminderKind.CHECKIN) "check-in" else slots["what"].orEmpty(), kind)
        ReminderScheduler.schedule(a, r)
        val note = (if (!ReminderScheduler.exactAllowed(a)) " Allow alarms and reminders on the Features screen so it comes on time." else "") +
            // 4.2.2: a missed check-in offers the SOS text in a notification; say so when notifications are off.
            (if (kind == ReminderKind.CHECKIN && !FeatureNotify.allowed(a)) " Notifications are off, so a missed check-in can't show its SOS button. Turn them on for P3 Companion." else "")
        return reply(Reminders.setLine(r, now(), h24 = h24()) + note, after = { a.withNotifications { } })
    }

    // ---------------- SOS (#18): the owner presses Send in their SMS app ----------------

    /** 4.2.2: the activity is on screen (so it may open another app). */
    private fun onScreen(): Boolean = GlassesEvents.foreground?.get() === a

    private fun sos(): CommandRunner.Reply {
        val numbers = Sos.numbers(prefs.sosContacts)
        if (numbers.isEmpty()) return reply("Add an SOS contact on the Features screen first.", after = { a.showFeatures(FeaturesScreen.SAFETY) })
        if (sosPending != null) return reply("SOS is already counting down. Tap the glasses or say stop to cancel.")
        return reply(Sos.countdownLine(numbers.size), after = {
            val r = Runnable { sosPending = null; openSos() }
            sosPending = r
            main.postDelayed(r, Sos.COUNTDOWN_S * 1000L)
        })
    }

    /** Opens the SMS app with the SOS text and the place filled in; nothing is sent until the owner presses Send. */
    fun openSos() {
        val numbers = Sos.numbers(prefs.sosContacts)
        if (numbers.isEmpty()) { a.showFeatures(FeaturesScreen.SAFETY); return }
        val go = { loc: Location? ->
            val text = Sos.message(loc?.latitude, loc?.longitude, loc?.accuracy, now())
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + numbers.joinToString(";"))).putExtra("sms_body", text)
            // 4.2.2: Android doesn't let an app in the background open another app, so a notification opens the text then.
            if (onScreen()) { a.launch(i); say(Sos.openedLine(onScreen = true, notified = false)) }
            else {
                val pi = android.app.PendingIntent.getActivity(a, 8, i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
                val shown = FeatureNotify.show(a, SOS_NOTIFY, "SOS text ready", "Tap to open your SOS text, then press Send.", alert = true, pi)
                say(Sos.openedLine(onScreen = false, notified = shown))
            }
        }
        if (PhonePlace.allowed(a)) PhonePlace.current(a, 4_000, 50f) { go(it) } else go(null)
    }

    // ---------------- look with me ----------------

    private val lookIdle = object : Runnable {
        override fun run() {
            if (!lookOn) return
            val idle = SystemClock.elapsedRealtime() - maxOf(assistant.lastAskAt, lookStartedAt)
            if (idle >= FeatureWire.LOOK_IDLE_MS) { stopLook("two minutes without a question"); say("Look with me ended.") }
            else main.postDelayed(this, 15_000)
        }
    }
    private var lookStartedAt = 0L

    private fun startLook(): CommandRunner.Reply {
        if (!connected()) return reply("Connect the glasses first.")
        if (geminiKey() == null && key() == null) return noKey()
        if (lookOn) return reply("Look with me is on. Just ask.")
        return reply("Look with me on. Ask about anything you see; say stop looking to end.", after = {
            lookOn = true
            keysChanged()
            lookStartedAt = SystemClock.elapsedRealtime()
            assistant.frameSource = { a.liveView()?.takeIf { a.currentScreen == MainActivity.SCREEN_LIVE }?.frameJpeg() }
            main.removeCallbacks(lookIdle); main.postDelayed(lookIdle, 15_000)
            a.whenConnected("open live view") { a.showLiveView() }
            if (!assistant.voiceChatOn) main.postDelayed({ a.withMic { if (!assistant.voiceChatOn) assistant.startVoiceChat() } }, 1_200)
        })
    }

    private fun stopLook(why: String?) {
        lookOn = false
        keysChanged()
        assistant.frameSource = null
        main.removeCallbacks(lookIdle)
        why?.let { glasses.addLog("Look with me ended: $it") }
    }

    // ---------------- notifications ----------------

    private fun readNotifications(): CommandRunner.Reply {
        if (!NotificationReader.enabled(a)) return reply("Allow notification access on the Features screen first.", after = { a.showFeatures(FeaturesScreen.NOTIFICATIONS) })
        val list = NotifQueue.take(5)
        val others = NotifQueue.others
        NotifQueue.clearCounts()
        if (list.isEmpty()) return reply("No new messages from your VIPs." + if (others > 0) " $others other notification" + (if (others == 1) "" else "s") + "." else "")
        return reply(list.joinToString(" ") { NotifPolicy.spoken(it) } + (if (NotifQueue.size > 0) " There are more; say read my notifications again." else ""))
    }

    // ---------------- meetings ----------------

    private fun startMeeting(): CommandRunner.Reply {
        if (MeetingRecorder.recording) return reply("A meeting is already recording.")
        return reply(null, after = {
            a.withMic(forRecording = true) {
                if (assistant.voiceChatOn) assistant.endVoiceChat("meeting recording")
                val err = MeetingRecorder.start(a)
                if (err != null) say(err) else say(FeatureWire.meetingStartLine(geminiKey() != null))
                keysChanged()
                a.refresh()
            }
        })
    }

    private fun stopMeeting(): CommandRunner.Reply {
        val d = MeetingRecorder.stop(a) ?: return reply("No meeting is recording.")
        keysChanged()
        a.refresh()
        return reply("Recording stopped." + if (geminiKey() != null) " Writing the transcript and summary." else "", after = {
            MeetingRecorder.process(a, d, prefs) { summary, err ->
                if (summary != null) { assistant.note(summary); say("The meeting summary is ready. " + FeatureWire.shortPart(summary)) } else err?.let { say(it) }
                a.refresh()
            }
        })
    }

    // ---------------- task guide ----------------

    private fun setGuide(g: TaskGuide?) {
        guide = g
        guideUsedAt = now()
        prefs.guideJson = g?.toJson()
        keysChanged()
        a.refresh()
    }

    /** 4.2.2: "resume the guide": the guide saved before the app closed (or closed itself when idle) opens again. */
    private fun resumeGuide(): CommandRunner.Reply {
        guide?.let { return reply("The guide is open. " + it.spoken()) }
        val saved = TaskGuide.fromJson(prefs.guideJson)?.takeIf { GuidePolicy.resumable(it) }
            ?: return reply("There's no guide to resume. Say \"walk me through\" and the task.")
        setGuide(saved)
        return reply("Back to ${saved.title}. " + saved.spoken())
    }

    private fun startGuide(task: String): CommandRunner.Reply {
        val k = key() ?: return noKey()
        if (task.isBlank()) return reply("Which task should I walk you through?")
        return reply("Getting the steps for $task.", after = {
            val (system, user) = FeatureWire.guidePrompt(task)
            textAskRaw(system, user, k) { ans, err ->
                val g = ans?.let { TaskGuide.parse(it, task.replaceFirstChar { c -> c.uppercase() }) }
                if (g == null) { say(err ?: "I couldn't split that into steps."); return@textAskRaw }
                setGuide(g)
                say("${g.steps.size} steps. Tap the glasses or say next step to go on. " + stepLine(g))
            }
        })
    }

    private fun stepLine(g: TaskGuide): String {
        g.current?.takeIf { it.timerSeconds > 0 }?.let { s ->
            val r = reminders.add(now() + s.timerSeconds * 1000L, "the timer for step ${g.index + 1} is done")
            ReminderScheduler.schedule(a, r)
        }
        return g.spoken()
    }

    private fun guideStep(change: (TaskGuide) -> TaskGuide): CommandRunner.Reply {
        val g = guide ?: return reply("No guide is open. Say \"walk me through\" and the task.")
        val n = change(g)
        setGuide(if (n.finished) null else n)
        return reply(if (n.finished) "That was the last step. All done." else stepLine(n))
    }

    // ---------------- documents ----------------

    private fun startDoc(): CommandRunner.Reply {
        if (!connected()) return reply("Connect the glasses first.")
        docPages = ArrayList(); docText = null; docScanning = true
        keysChanged()
        a.refresh()
        return reply(FeatureWire.docStartLine(geminiKey() != null))
    }

    private fun docPage(): CommandRunner.Reply = reply("Page ${docPages.size + 1}.", after = {
        takePhoto(prefs.readingBurst) { uri ->
            if (uri == null) { say("The page didn't come through. Try again."); return@takePhoto }
            val k = key()
            if (k == null) { docPages += uri; say("Page ${docPages.size} kept."); return@takePhoto }
            FeatureStores.io.execute {
                val hint = runCatching {
                    val jpeg = ImagePrep.jpegForAi(a.contentResolver, uri, 960)
                    FeatureWire.framingHint(AiClient.ask(prefs.aiProvider, k, prefs.aiModel(prefs.aiProvider), "Answer in a few words.", listOf(AiTurn(true, FeatureWire.FRAME_CHECK)), jpeg))
                }.getOrNull()
                main.post {
                    if (hint != null) say("$hint Tap to take that page again.")
                    else { docPages += uri; say("Page ${docPages.size} kept. Next page, or say done.") }
                }
            }
        }
    })

    private fun docDone(): CommandRunner.Reply {
        docScanning = false
        keysChanged()
        a.refresh()
        if (docPages.isEmpty()) return reply("No pages were kept.")
        val k = geminiKey() ?: return reply("${docPages.size} pages saved in your gallery. Reading them needs a Gemini key.")
        val pages = docPages.toList()
        return reply("Reading ${pages.size} page" + (if (pages.size == 1) "" else "s") + ".", after = {
            FeatureStores.io.execute {
                val r = runCatching {
                    val jpegs = pages.map { ImagePrep.jpegForAi(a.contentResolver, it, 1600) }
                    AiClient.askImages(k, prefs.aiModel(AiProvider.GEMINI), AiWire.languageRule(Languages.byName(prefs.replyLanguage).name), FeatureWire.TRANSCRIBE_PAGES, jpegs)
                }
                main.post {
                    r.onSuccess { text ->
                        docText = text
                        runCatching { File(a.filesDir, "documents").apply { mkdirs() }.let { File(it, "doc-${now()}.txt").writeText(text) } }
                        assistant.note(text)
                        say("Done. Say read it, summarise it, or ask me about it.")
                    }.onFailure { say(it.message ?: "I couldn't read the pages.") }
                    a.refresh()
                }
            }
        })
    }

    // ---------------- briefing ----------------

    private fun briefing() {
        val parts = HashMap<String, String?>()
        val bm = a.getSystemService(BatteryManager::class.java)
        val phone = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val glassesBatt = glasses.battery?.takeIf { connected() }
        var pending = 2
        fun finish() {
            if (--pending > 0) return
            say(Briefing.compose(
                Briefing.greeting(now(), h24 = h24()), if (prefs.briefBattery) glassesBatt else null, if (prefs.briefBattery) phone else null,
                if (prefs.briefCalendar) parts["cal"] else null,
                if (prefs.briefMessages && NotificationReader.enabled(a)) NotifQueue.size else null,
                if (prefs.briefReminders) Reminders.upcoming(reminders.all(), now()).takeIf { it.isNotEmpty() }?.let { Reminders.upcomingLine(it, now(), h24 = h24()) } else null,
                parts["weather"],
            ))
        }
        if (prefs.briefCalendar && a.hasCalendarPermission()) a.withCalendar { ev -> parts["cal"] = Briefing.next(ev, now(), h24 = h24()); finish() } else finish()
        val k = geminiKey()
        if (prefs.briefWeather && k != null && PhonePlace.allowed(a)) {
            PhonePlace.current(a, 4_000, 3_000f) { loc ->
                if (loc == null) { finish(); return@current }
                PhonePlace.locality(a, loc.latitude, loc.longitude) { town ->
                    FeatureStores.io.execute {
                        val w = runCatching {
                            AiClient.askSearch(k, prefs.aiModel(AiProvider.GEMINI), AiWire.systemPrompt(prefs.replyLanguage, spoken = true),
                                Briefing.WEATHER_QUESTION + (town?.let { " I'm in $it." } ?: "")).first
                        }.getOrNull()
                        main.post { parts["weather"] = w; finish() }
                    }
                }
            }
        } else finish()
    }

    // ---------------- inspection log ----------------

    private fun logThis(logName: String?, note: String?): CommandRunner.Reply {
        logName?.let { prefs.currentLog = it }
        val log = prefs.currentLog
        return reply(null, after = {
            val e0 = entry(MemoryKind.LOG, note.orEmpty(), null, log = log)
            memory.add(e0)
            if (PhonePlace.allowed(a)) PhonePlace.current(a, 4_000, 30f) { loc -> loc?.let { l -> memory.modify(e0.id) { it.copy(lat = l.latitude, lon = l.longitude, accuracy = l.accuracy) } } }
            val count = { memory.all().count { it.kind == MemoryKind.LOG && it.log == log } }
            if (glasses.state != XkGlasses.State.READY) { say("Logged in $log, ${count()} items. No photo: the glasses aren't connected."); return@reply }
            takePhoto { uri ->
                if (uri == null) { say("Logged the note in $log; the photo didn't come through."); return@takePhoto }
                memory.modify(e0.id) { it.copy(photo = uri.toString()) }
                val k = key()
                if (k == null) { say("Logged in $log, ${count()} items."); return@takePhoto }
                FeatureStores.io.execute {
                    val tag = runCatching {
                        val jpeg = ImagePrep.jpegForAi(a.contentResolver, uri, 960)
                        AiClient.ask(prefs.aiProvider, k, prefs.aiModel(prefs.aiProvider), "Answer in five words or fewer.",
                            listOf(AiTurn(true, "Name the trade item and any visible defect in five words.")), if (prefs.blurFaces) FaceTools.blur(jpeg) else jpeg).trim().take(80)
                    }.getOrNull()
                    main.post {
                        memory.modify(e0.id) { it.copy(caption = tag) }
                        say("Logged in $log, ${count()} items." + (tag?.let { " Tagged: $it." } ?: ""))
                    }
                }
            }
        })
    }

    fun exportLog(name: String = prefs.currentLog): CommandRunner.Reply {
        val items = memory.all().filter { it.kind == MemoryKind.LOG && it.log == name }
        if (items.isEmpty()) return reply("The $name log is empty.")
        return reply("Sharing the $name log.", after = {
            val csv = InspectionReport.csv(items)
            val photos = ArrayList(items.mapNotNull { it.photo?.let(Uri::parse) })
            val i = if (photos.isEmpty()) Intent(Intent.ACTION_SEND).setType("text/csv")
            else Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, photos).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.putExtra(Intent.EXTRA_SUBJECT, "Inspection log: $name").putExtra(Intent.EXTRA_TEXT, csv)
            a.launch(Intent.createChooser(i, "Share the $name log"))
        })
    }

    // ---------------- find my glasses ----------------

    private fun findGlasses(): CommandRunner.Reply {
        // 4.2.1: the E13C-5 refuses the glasses' own find command (5110 / 5120 answer status 04), so it's never sent here:
        // a loud repeating tone on media audio (A2DP, the glasses' speakers) does the ringing.
        if (connected()) return reply("Playing a loud tone through the glasses for a minute. Tap them or say stop when you find them.", after = { FindTone.start(60, a) })
        val seen = memory.latest(MemoryKind.GLASSES_SEEN) ?: return reply("They aren't connected, and I don't know where they were last seen.")
        val mins = (now() - seen.at) / 60_000
        val ago = when { mins < 2 -> "just now"; mins < 90 -> "$mins minutes ago"; else -> "${mins / 60} hours ago" }
        return reply("The glasses were last connected $ago" + (seen.place?.let { ", near $it" } ?: "") + ".", after = {
            if (seen.hasFix && PhonePlace.allowed(a)) PhonePlace.current(a, 5_000, 30f) { here ->
                if (here != null) PhonePlace.heading(a) { h -> say(Geo.spokenTo("That place", here.latitude, here.longitude, seen.lat!!, seen.lon!!, h, prefs.imperialUnits)) }
            }
        })
    }

    // ---------------- reply helper ----------------

    private fun suggestReplies(): CommandRunner.Reply {
        val k = key() ?: return noKey()
        val lines = assistant.convoEntries.takeLast(8).map { e -> "${e.from}: ${e.original}" + (e.translation?.let { " (${e.to}: $it)" } ?: "") }
        if (lines.isEmpty()) return reply("Start translating the conversation first, then ask what to say.")
        return reply("Thinking of replies.", after = {
            val (system, user) = FeatureWire.replyHelper(lines, prefs.translateTo)
            textAskRaw(system, user, k) { ans, err ->
                suggestions = ans?.let { FeatureWire.parseSuggestions(it) }.orEmpty()
                if (suggestions.isNotEmpty()) assistant.note(suggestions.mapIndexed { i, s -> "${i + 1}. ${s.reply} (${s.say}): ${s.meaning}" }.joinToString("\n"))
                say(if (suggestions.isEmpty()) err ?: "I couldn't think of a reply." else FeatureWire.spokenSuggestions(suggestions))
            }
        })
    }

    // ---------------- photos and Gemini ----------------

    private fun takePhoto(burst: Boolean = false, done: (Uri?) -> Unit) {
        if (glasses.state != XkGlasses.State.READY) { done(null); return }
        if (burst) {
            val chat = assistant.voiceChatOn
            if (chat) assistant.endVoiceChat("burst photo")
            BurstCapture.photoBurst(a, glasses, progress = {}) { uri, _ -> done(uri); if (chat) a.withMic { assistant.startVoiceChat() } }
        } else glasses.takePhoto(onDone = { done(it) })
    }

    /**
     * A live frame when live view shows one, else a glasses photo, decoded; the result of [use] is spoken.
     * 4.2.2: the decoding (downsampled) and [use] (face finding) run on the feature thread, not the main thread.
     */
    private fun picture(ack: String, use: (Bitmap) -> String): CommandRunner.Reply {
        val live = a.liveView()?.takeIf { a.currentScreen == MainActivity.SCREEN_LIVE }?.frameBitmap()
        if (live != null) return reply(ack, after = {
            FeatureStores.io.execute {
                val line = runCatching { use(live) }.getOrDefault("That didn't work.")
                live.recycle()
                main.post { say(line) }
            }
        })
        if (glasses.state != XkGlasses.State.READY) return reply(if (glasses.state == XkGlasses.State.BUSY) "The glasses are busy." else "The glasses aren't connected.")
        return reply(ack, after = {
            takePhoto { uri ->
                if (uri == null) { say("The photo didn't come through."); return@takePhoto }
                FeatureStores.io.execute {
                    val line = runCatching {
                        val bmp = decodeSmall(uri, 1280) ?: return@runCatching "The photo didn't come through."
                        use(bmp).also { bmp.recycle() }
                    }.getOrDefault("That didn't work.")
                    main.post { say(line) }
                }
            }
        })
    }

    /** A photo decoded at no more than about [maxSide] pixels on its long side. Background thread. */
    private fun decodeSmall(uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        a.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return a.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }

    private fun colour(bmp: Bitmap): String {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return ColorNames.spoken(ColorNames.centre(px, w, h))
    }

    /**
     * A photo (or the live frame when [liveOk] and live view shows one) asked about with [prompt]. The answer
     * is spoken (only its first line when [shortSpoken]; the whole text is shown in the chat).
     */
    private fun photoAsk(ack: String, prompt: String, liveOk: Boolean = false, burst: Boolean = false, shortSpoken: Boolean = false): CommandRunner.Reply {
        val k = key() ?: return noKey()
        val frame = if (liveOk) a.liveView()?.takeIf { a.currentScreen == MainActivity.SCREEN_LIVE }?.frameJpeg() else null
        if (frame == null && glasses.state != XkGlasses.State.READY) return reply(if (glasses.state == XkGlasses.State.BUSY) "The glasses are busy." else "The glasses aren't connected.")
        return reply(ack, after = {
            val ask = { jpeg: ByteArray ->
                FeatureStores.io.execute {
                    val r = runCatching {
                        val send = assistant.photoFilter?.let { f -> f(jpeg, prompt) } ?: jpeg
                        AiClient.ask(prefs.aiProvider, k, prefs.aiModel(prefs.aiProvider), AiWire.systemPrompt(prefs.replyLanguage, spoken = !shortSpoken), listOf(AiTurn(true, prompt)), send)
                    }
                    main.post {
                        r.onSuccess { ans ->
                            if (shortSpoken) { assistant.note(ans); say(FeatureWire.shortPart(ans)) } else say(ans)
                        }.onFailure { say(it.message ?: "That didn't work.") }
                    }
                }
            }
            if (frame != null) ask(frame) else takePhoto(burst) { uri ->
                if (uri == null) { say("The photo didn't come through. Try again."); return@takePhoto }
                FeatureStores.io.execute {
                    val j = runCatching { ImagePrep.jpegForAi(a.contentResolver, uri, 1280) }.getOrNull()
                    main.post { if (j == null) say("I couldn't read that photo.") else ask(j) }
                }
            }
        })
    }

    private fun textAsk(ack: String, prompt: Pair<String, String>): CommandRunner.Reply {
        val k = key() ?: return noKey()
        return reply(ack, after = { textAskRaw(prompt.first, prompt.second, k) { ans, err -> say(ans ?: err ?: "That didn't work.") } })
    }

    private fun textAskRaw(system: String, user: String, k: String, done: (String?, String?) -> Unit) {
        FeatureStores.io.execute {
            val r = runCatching { AiClient.ask(prefs.aiProvider, k, prefs.aiModel(prefs.aiProvider), system, listOf(AiTurn(true, user))) }
            main.post { done(r.getOrNull(), r.exceptionOrNull()?.message) }
        }
    }

    // ---------------- calendar (READ_CALENDAR, asked when first used) ----------------

    companion object {
        const val SOS_NOTIFY = 7_950

        /** Today's events (now until midnight, plus any still running). Background thread. */
        fun todayEvents(ctx: android.content.Context, now: Long): List<Briefing.Event> = runCatching {
            val end = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }.timeInMillis
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUrisCompat.append(it, now - 12 * 3600_000L, end) }.build()
            val cols = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION)
            ctx.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                val out = ArrayList<Briefing.Event>()
                while (c.moveToNext()) out += Briefing.Event(c.getString(0) ?: "", c.getLong(1), c.getLong(2), c.getInt(3) == 1, c.getString(4))
                out.filter { it.end > now }
            } ?: emptyList()
        }.getOrDefault(emptyList())
    }
}

private object ContentUrisCompat {
    fun append(b: Uri.Builder, start: Long, end: Long) {
        android.content.ContentUris.appendId(b, start)
        android.content.ContentUris.appendId(b, end)
    }
}
