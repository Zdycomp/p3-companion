package com.zdycomp.p3companion

import android.content.ActivityNotFoundException
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 4.2: the feature commands, the same way as [CommandRunner]: a short spoken reply now, the slow part (a photo,
 * a location fix, Gemini) afterwards. 4.3.0: only the features kept as Settings › Advanced › Experiments remain
 * (remember things, parking and where am I, the inspection log, save the last 30 seconds, the find tone, blur
 * faces), each answering only when its experiment is on, plus "look with me". Reminders, check-ins, SOS, the
 * notification reader, meetings, guides, the document reader, the briefing, sound alerts, the reply helper and the
 * separate seeing tools (find, label, money, colour, people) were cut: the "what am I looking at" question covers
 * the seeing ones. Lives with the screen ([AppHost]); main thread.
 */
class FeatureRunner(private val a: AppHost) {

    private val main = Handler(Looper.getMainLooper())
    private val ctx get() = a.context
    private val prefs get() = a.prefs
    private val glasses get() = a.glasses
    private val assistant get() = a.assistant
    private val memory get() = FeatureStores.memory(ctx)

    private fun reply(say: String?, after: (() -> Unit)? = null) = CommandRunner.Reply(say, after)

    /** A Gemini feature with no key: the AI setup button, and the prompt spoken once (then a short line). */
    private fun noKey() = reply(null, after = { a.keyNudge(voice = true) })

    private fun connected() = glasses.state == XkGlasses.State.READY || glasses.state == XkGlasses.State.BUSY
    private fun key(): String? = prefs.aiKey(prefs.aiProvider)
    private fun geminiKey(): String? = prefs.aiKey(AiProvider.GEMINI)
    private fun now() = System.currentTimeMillis()

    /** Speaks [text] now or after the current turn, and shows it in the chat. */
    private fun say(text: String) = assistant.say(text)

    var lookOn = false; private set
    private var lastState: XkGlasses.State? = null

    /** "Stop" also stops the find tone. */
    fun cancelPending() = FindTone.stop()

    /** A gesture while the find tone plays stops it. True when used. */
    fun onGesture(action: HwAction, g: Gesture): Boolean {
        if (!FindTone.playing || action == HwAction.NOTHING) return false
        FindTone.stop()
        glasses.addLog(DeviceCheck.LOG_FOUND)
        say("Found them.")
        return true
    }

    /** 4.2.3: a feature started or ended: the media keys follow (owned while one runs, [KeyOwnership.featureRunning]). */
    private fun keysChanged() = HardwareKeys.refresh(ctx, assistant.voiceChatOn, prefs.mediaKeysAlways)

    /** Called when the glasses' link changes: a drop saves where they were last seen (for the find tone). */
    fun glassesChanged() {
        val st = glasses.state
        val was = lastState
        lastState = st
        val connectedNow = st == XkGlasses.State.READY || st == XkGlasses.State.BUSY
        // 4.4.1: where they were last seen is recorded by GlassesEvents (app-wide), not here: this runs only on screen.
        HardwareKeys.refresh(ctx, assistant.voiceChatOn, prefs.mediaKeysAlways)
        if (!connectedNow && lookOn && st == XkGlasses.State.IDLE) stopLook("the glasses disconnected")
    }

    private fun entry(kind: MemoryKind, text: String, loc: Location?, photo: Uri? = null, caption: String? = null, log: String? = null) = MemoryEntry(
        memory.newId(now()), now(), kind, text, photo?.toString(), caption, loc?.latitude, loc?.longitude, loc?.accuracy, null, log,
    )

    /** "Turn on … in Settings › Advanced" when [e] is off, else null. */
    private fun off(e: Experiment): CommandRunner.Reply? =
        if (prefs.experiment(e)) null else reply("${e.label} is an experiment. Turn it on in Settings, Advanced, first.")

    // ---------------- running a command ----------------

    /** The reply for a feature command, or null when [m] isn't one. */
    fun run(m: Match): CommandRunner.Reply? = when (m.id) {
        // ---- memory ----
        "mem.save" -> off(Experiment.MEMORY) ?: saveMemory(m.slots["note"], m.slots["photo"] == "1")
        "mem.ask" -> off(Experiment.MEMORY) ?: askMemory(m.slots["q"].orEmpty())
        "mem.list" -> off(Experiment.MEMORY) ?: reply(MemoryRules.recallable(memory.all()).size.let { n -> "$n memor" + (if (n == 1) "y" else "ies") + " kept on this phone." })
        "mem.forget_all" -> off(Experiment.MEMORY) ?: run { memory.forgetAll(); reply("All memories forgotten.") }
        "mem.forget_last" -> off(Experiment.MEMORY) ?: (MemoryRules.lastForgettable(memory.all())?.let { e -> memory.delete(e.id); reply("Forgot: " + (e.text.ifBlank { e.caption ?: e.kind.label }).take(80) + ".") }
            ?: reply("There's nothing to forget."))

        // ---- places ----
        "park.save" -> off(Experiment.PLACES) ?: saveSpot(if (m.slots["kind"] == "place") MemoryKind.PLACE else MemoryKind.PARKING)
        "park.find" -> off(Experiment.PLACES) ?: findSpot()
        "park.directions" -> off(Experiment.PLACES) ?: ((memory.latest(MemoryKind.PARKING) ?: memory.latest(MemoryKind.PLACE))?.takeIf { it.hasFix }?.let { e ->
            reply("Opening walking directions to your car.", after = { openMaps(Geo.walkTo(e.lat!!, e.lon!!)) })
        } ?: reply("I don't have a parking spot saved. Say \"I parked here\" next time."))
        "loc.where" -> off(Experiment.PLACES) ?: reply("Checking where you are.", after = { a.withLocation { whereAmI(null) } })
        "nav.to" -> off(Experiment.PLACES) ?: (m.slots["place"]?.let { p -> reply("Opening walking directions to $p.", after = { openMaps(Geo.walkTo(p)) }) } ?: reply("Where to?"))

        // ---- "save that" clip ----
        "clip.save" -> off(Experiment.SAVE_CLIP) ?: if (a.liveOpen) reply(null, after = { a.liveSaveClip { line -> say(line) } })
            else reply("Open live view first; it keeps the last 30 seconds.")

        // ---- look with me (part of "what am I looking at") ----
        "look.start" -> startLook()
        "look.stop" -> if (lookOn) { stopLook(null); reply("Stopped looking.") } else reply("Look with me isn't on.")

        // ---- inspection log ----
        "log.new" -> off(Experiment.INSPECTION_LOG) ?: run { prefs.currentLog = m.slots["log"].orEmpty(); reply("New log: ${prefs.currentLog}.") }
        "log.add" -> off(Experiment.INSPECTION_LOG) ?: logThis(m.slots["log"], m.slots["note"])
        "log.count" -> off(Experiment.INSPECTION_LOG) ?: run { val n = memory.all().count { it.kind == MemoryKind.LOG && it.log == prefs.currentLog }; reply("$n item" + (if (n == 1) "" else "s") + " in the ${prefs.currentLog} log.") }
        "log.export" -> off(Experiment.INSPECTION_LOG) ?: exportLog()

        // ---- find my glasses ----
        "glasses.find" -> off(Experiment.FIND_TONE) ?: findGlasses()

        // ---- settings ----
        "set.blur_faces" -> {
            prefs.blurFaces = when (m.slots["onoff"]) { "true" -> true; "false" -> false; else -> !prefs.blurFaces }
            reply(if (prefs.blurFaces) "Faces will be blurred before a photo goes to the AI, unless you ask about a person." else "Face blurring off.")
        }
        else -> null
    }

    // ---------------- memory ----------------

    private fun saveMemory(note: String?, photo: Boolean): CommandRunner.Reply {
        if (photo && !connected()) return reply("Connect the glasses to remember what you see, or say \"remember that\" and the words.")
        val text = note?.trim().orEmpty()
        return reply(if (photo) "Remembering this." else MemoryWire.savedLine(MemoryEntry("", 0, MemoryKind.NOTE, text)), after = {
            val e0 = entry(if (photo) MemoryKind.PHOTO else MemoryKind.NOTE, text, null)
            memory.add(e0)
            // 4.2.2: every later change is made to the entry as it is then (by id), so none undoes another.
            if (PhonePlace.allowed(ctx)) PhonePlace.current(ctx, 4_000, 50f) { loc ->
                if (loc != null) {
                    memory.modify(e0.id) { it.copy(lat = loc.latitude, lon = loc.longitude, accuracy = loc.accuracy) }
                    PhonePlace.address(ctx, loc.latitude, loc.longitude) { addr -> if (addr != null) memory.modify(e0.id) { it.copy(place = addr) } }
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
                val raw = ImagePrep.jpegForAi(ctx.contentResolver, uri, 960)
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
            PhonePlace.current(ctx, 10_000, 20f) { loc ->
                if (loc == null) { say("I couldn't get a location fix. Try again outside or near a window."); return@current }
                val e = entry(kind, if (kind == MemoryKind.PARKING) "parked here" else "marked spot", loc)
                memory.add(e)
                say((if (kind == MemoryKind.PARKING) "Parking spot saved" else "Spot saved") + ", accurate to about ${Geo.spokenDistance(loc.accuracy.toDouble(), prefs.imperialUnits)}.")
                PhonePlace.address(ctx, loc.latitude, loc.longitude) { addr -> if (addr != null) memory.modify(e.id) { it.copy(place = addr) } }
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
                PhonePlace.current(ctx, 6_000, 25f) { here ->
                    if (here == null) { say("I couldn't get your location." + (spot.place?.let { " You parked near $it." } ?: "")); return@current }
                    PhonePlace.heading(ctx, here) { heading ->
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
        PhonePlace.current(ctx, 6_000, 50f) { loc ->
            if (loc == null) { say((prefix?.let { "$it " } ?: "") + "I couldn't get your location."); return@current }
            PhonePlace.address(ctx, loc.latitude, loc.longitude) { addr ->
                say((prefix?.let { "$it " } ?: "") + (addr?.let { "You're near $it." } ?: String.format(java.util.Locale.US, "You're at %.4f, %.4f.", loc.latitude, loc.longitude)))
            }
        }
    }

    private fun openMaps(uri: String) {
        try { a.launch(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) } catch (e: ActivityNotFoundException) { a.snack("No maps app on this phone.") }
    }


    // ---------------- look with me ----------------

    private val lookIdle = object : Runnable {
        override fun run() {
            if (!lookOn) return
            val idle = SystemClock.elapsedRealtime() - maxOf(assistant.lastAskAt, lookStartedAt)
            val limit = Tuning.ms(Knob.L11)
            if (idle >= limit) { stopLook("${Knob.L11.format(limit.toInt())} without a question"); say("Look with me ended.") }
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
            assistant.frameSource = { a.liveFrameJpeg() }
            main.removeCallbacks(lookIdle); main.postDelayed(lookIdle, 15_000)
            a.whenConnected("open live view") { a.show(Route.LIVE) }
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


    // ---------------- inspection log ----------------

    private fun logThis(logName: String?, note: String?): CommandRunner.Reply {
        logName?.let { prefs.currentLog = it }
        val log = prefs.currentLog
        return reply(null, after = {
            val e0 = entry(MemoryKind.LOG, note.orEmpty(), null, log = log)
            memory.add(e0)
            if (PhonePlace.allowed(ctx)) PhonePlace.current(ctx, 4_000, 30f) { loc -> loc?.let { l -> memory.modify(e0.id) { it.copy(lat = l.latitude, lon = l.longitude, accuracy = l.accuracy) } } }
            val count = { memory.all().count { it.kind == MemoryKind.LOG && it.log == log } }
            if (glasses.state != XkGlasses.State.READY) { say("Logged in $log, ${count()} items. No photo: the glasses aren't connected."); return@reply }
            takePhoto { uri ->
                if (uri == null) { say("Logged the note in $log; the photo didn't come through."); return@takePhoto }
                memory.modify(e0.id) { it.copy(photo = uri.toString()) }
                val k = key()
                if (k == null) { say("Logged in $log, ${count()} items."); return@takePhoto }
                FeatureStores.io.execute {
                    val tag = runCatching {
                        val jpeg = ImagePrep.jpegForAi(ctx.contentResolver, uri, 960)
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
        if (connected()) return reply("Playing a loud tone through the glasses for a minute. Tap them or say stop when you find them.", after = {
            // 4.5.0: logged after the tone really started (4.4.1 logged it first, so a failed tone still passed P15).
            val how = FindTone.start(60, ctx)
            glasses.addLog(if (how.startsWith("playing")) DeviceCheck.LOG_TONE + " for a minute, $how" else "Find my glasses: $how")
        })
        val seen = memory.latest(MemoryKind.GLASSES_SEEN) ?: return reply("They aren't connected, and I don't know where they were last seen.")
        val mins = (now() - seen.at) / 60_000
        val ago = when { mins < 2 -> "just now"; mins < 90 -> "$mins minutes ago"; else -> "${mins / 60} hours ago" }
        return reply("The glasses were last connected $ago" + (seen.place?.let { ", near $it" } ?: "") + ".", after = {
            if (seen.hasFix && PhonePlace.allowed(ctx)) PhonePlace.current(ctx, 5_000, 30f) { here ->
                if (here != null) PhonePlace.heading(ctx, here) { h -> say(Geo.spokenTo("That place", here.latitude, here.longitude, seen.lat!!, seen.lon!!, h, prefs.imperialUnits)) }
            }
        })
    }


    // ---------------- photos and Gemini ----------------

    private fun takePhoto(burst: Boolean = false, done: (Uri?) -> Unit) {
        if (glasses.state != XkGlasses.State.READY) { done(null); return }
        if (burst) {
            val chat = assistant.voiceChatOn
            if (chat) assistant.endVoiceChat("burst photo")
            BurstCapture.photoBurst(ctx, glasses, progress = {}) { uri, _ -> done(uri); if (chat) a.withMic { assistant.startVoiceChat() } }
        } else glasses.takePhoto(onDone = { done(it) })
    }

    private fun textAskRaw(system: String, user: String, k: String, done: (String?, String?) -> Unit) {
        FeatureStores.io.execute {
            val r = runCatching { AiClient.ask(prefs.aiProvider, k, prefs.aiModel(prefs.aiProvider), system, listOf(AiTurn(true, user))) }
            main.post { done(r.getOrNull(), r.exceptionOrNull()?.message) }
        }
    }
}
