package com.zdycomp.p3companion

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 4.2 Features screen (Assistant tab › Features, Settings › Features, or "open features"): one card per
 * feature of docs/FEATURE-RESEARCH.md §b with what to say, its state, buttons and its settings. Everything
 * the voice commands do can be done here too.
 */
class FeaturesScreen(private val a: MainActivity) : Screen {
    override val label = "Features"

    /** A section to scroll to when the screen opens (MEMORY, SAFETY…). */
    var focus: String? = null

    private val ui get() = a.ui
    private val p get() = a.prefs
    private val f get() = a.features

    private fun run(m: Match) = a.runFeature(m)

    private fun card(col: LinearLayout, id: String, title: String, icon: Int, say: String, anchors: MutableMap<String, View>): LinearLayout {
        val c = ui.card()
        c.addView(ui.heading(title, icon))
        c.addView(ui.body("Say: $say", muted = true, sizeSp = 13f))
        col.addView(c, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = ui.dp(8) })
        anchors[id] = c
        return c
    }

    private fun btn(text: String, icon: Int? = null, kind: Btn = Btn.TONAL, onClick: () -> Unit) = ui.button(text, kind, icon, full = false, onClick = onClick)

    private fun ask(title: String, hint: String, yes: String, done: (String) -> Unit) {
        var value = ""
        val field = ui.input("", hint) { value = it }
        ui.dialog(title, view = field, confirm = yes, dismiss = "Cancel") {
            val t = field.text.toString().trim().ifEmpty { value.trim() }
            if (t.isNotEmpty()) done(t)
            true
        }
    }

    private fun stamp(t: Long) = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(t))

    override fun build(): View {
        val col = ui.page()
        val anchors = LinkedHashMap<String, View>()
        val intro = ui.card()
        intro.addView(ui.body("Everything the glasses can do for you, by voice or here. It all stays on your phone; a photo or text goes to the AI " +
            "only when you ask for that answer. The glasses have no screen, so answers are spoken through them and shown here.", muted = true, sizeSp = 13f))
        intro.addView(ui.buttonRow(
            btn("Voice commands", R.drawable.ic_mic) { a.assistant.note(VoiceCommands.helpText()); a.openAssistant(AssistantScreen.SECTION_VOICE) },
            btn("Full glasses test", R.drawable.ic_build) { a.showFullTest() },
        ))
        col.addView(intro)

        // ---- Memory (#1) ----
        val mem = FeatureStores.memory(a).all()
        card(col, MEMORY, "Remember this · ask my memory", R.drawable.ic_history,
            "\"remember that my room is 412\", \"remember this\", \"where did I put my keys\", \"ask my memory …\", \"forget that\" (asks first)", anchors).apply {
            addView(ui.body("${mem.size} memor${if (mem.size == 1) "y" else "ies"} on this phone.", sizeSp = 13f))
            mem.filter { it.kind != MemoryKind.LOG }.takeLast(12).reversed().forEach { e ->
                val what = e.text.ifBlank { e.caption ?: e.kind.label }
                addView(ui.listRow(what.take(90), stamp(e.at) + " · " + e.kind.label + (e.place?.let { " · $it" } ?: ""),
                    if (e.photo != null) R.drawable.ic_photo else R.drawable.ic_text_fields) {
                    ui.sheet(what.take(60), listOfNotNull(
                        e.photo?.let { ph -> SheetItem("Show the photo", R.drawable.ic_photo) { a.openMedia(Uri.parse(ph), "image/jpeg") } },
                        if (e.hasFix) SheetItem("Directions there", R.drawable.ic_link) { a.launch(Intent(Intent.ACTION_VIEW, Uri.parse(Geo.walkTo(e.lat!!, e.lon!!)))) } else null,
                        SheetItem("Delete", R.drawable.ic_delete, danger = true) { FeatureStores.memory(a).delete(e.id); a.refresh() },
                    ))
                })
            }
            addView(ui.buttonRow(
                btn("Remember a note", R.drawable.ic_add) { ask("Remember", "My room is 412", "Remember") { run(Match("mem.save", mapOf("note" to it))); main { a.refresh() } } },
                btn("Ask my memory", R.drawable.ic_chat) { ask("Ask my memory", "What's my room number?", "Ask") { run(Match("mem.ask", mapOf("q" to it))) } },
                btn("Forget all memories", R.drawable.ic_delete_sweep, Btn.DANGER) {
                    a.confirm("Forget all memories?", "Every memory, parking spot, place and log item on this phone is deleted. This can't be undone.", "Forget all") {
                        FeatureStores.memory(a).forgetAll(); a.snack("All memories forgotten."); a.refresh()
                    }
                },
            ))
        }

        // ---- Places (#2, #21) ----
        val park = FeatureStores.memory(a).latest(MemoryKind.PARKING)
        card(col, PLACES, "Where did I park · where am I", R.drawable.ic_link,
            "\"I parked here\", \"mark this spot\", \"where did I park\", \"take me to my car\", \"what's my location\", \"take me to the library\"", anchors).apply {
            addView(ui.body(park?.let { "Parking spot: ${stamp(it.at)}" + (it.place?.let { pl -> ", $pl" } ?: "") + (it.accuracy?.let { acc -> " (±${acc.toInt()} m)" } ?: "") } ?: "No parking spot saved.", sizeSp = 13f))
            addView(ui.buttonRow(
                btn("I parked here") { run(Match("park.save", mapOf("kind" to "parking"))) },
                btn("Where did I park") { run(Match("park.find")) },
                btn("Directions to my car") { run(Match("park.directions")) },
                btn("Where am I") { run(Match("loc.where")) },
            ))
            addView(ui.switchRow("Also take a glasses photo of the spot", null, p.parkingPhoto) { p.parkingPhoto = it })
            addView(ui.switchRow("Feet and miles", "Off: metres and kilometres", p.imperialUnits) { p.imperialUnits = it })
        }

        // ---- Reminders (#3) ----
        val upcoming = Reminders.upcoming(FeatureStores.reminders(a).all(), System.currentTimeMillis())
        card(col, REMINDERS, "Spoken reminders", R.drawable.ic_timer,
            "\"remind me in 20 minutes to check the oven\", \"remind me at 5 to call Alex\", \"what's coming up\", \"cancel the last reminder\"", anchors).apply {
            if (upcoming.isEmpty()) addView(ui.body("No reminders coming up.", muted = true, sizeSp = 13f))
            upcoming.take(8).forEach { r ->
                addView(ui.listRow(if (r.kind == ReminderKind.REMINDER) r.text.ifBlank { "Reminder" } else "Check-in", stamp(r.at), R.drawable.ic_timer,
                    ui.iconButton(R.drawable.ic_close, "Cancel") { FeatureStores.reminders(a).delete(r.id); ReminderScheduler.cancel(a, r.id); a.refresh() }))
            }
            if (!ReminderScheduler.exactAllowed(a) && Build.VERSION.SDK_INT >= 31) addView(ui.banner("Reminders may come a few minutes late until you allow alarms and reminders.", Tone.WARN, "Allow") {
                a.launch(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + a.packageName)))
            })
            addView(ui.buttonRow(btn("What's coming up") { run(Match("rem.upcoming")) }))
        }

        // ---- Save that (#13) ----
        card(col, CLIP, "Save that (the last 30 seconds)", R.drawable.ic_videocam, "\"clip that\", \"save the last 30 seconds\" (with live view open)", anchors).apply {
            addView(ui.switchRow("Keep the last 30 seconds", "While live view runs, its video is kept in the phone's memory (about 1.5 MB) so you can save it after the fact", p.clipRing) { p.clipRing = it })
            addView(ui.buttonRow(btn("Save the last 30 seconds", R.drawable.ic_save) { run(Match("clip.save")) }))
        }

        // ---- Look with me (#4) ----
        card(col, LOOK, "Look with me", R.drawable.ic_videocam,
            "\"look with me\", then ask anything about what you see; \"stop looking\". Ends by itself after 2 minutes without a question.", anchors).apply {
            addView(ui.body(if (f.lookOn) "On: each question carries the newest live picture." else "Off.", sizeSp = 13f))
            addView(ui.buttonRow(if (f.lookOn) btn("Stop looking", R.drawable.ic_stop) { run(Match("look.stop")); a.refresh() }
                else btn("Look with me", R.drawable.ic_videocam) { run(Match("look.start")) }))
        }

        // ---- Notifications (#5) ----
        card(col, NOTIFICATIONS, "Notification reader (VIP only, read only)", R.drawable.ic_notifications,
            "\"read my notifications\", \"who messaged me\", \"pause notifications\", \"resume notifications\"", anchors).apply {
            val allowed = NotificationReader.enabled(a)
            if (!allowed) addView(ui.banner("Android needs you to allow notification access. The app only reads the apps you pick below, and never replies or sends anything. " +
                "If P3 Companion is greyed out there (an app installed from a file), first open App info for P3 Companion, tap the ⋮ menu at the top right, " +
                "tap Allow restricted settings, then come back and allow it.", Tone.INFO, "Allow") {
                a.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
            if (!allowed) addView(ui.buttonRow(btn("App info") {
                a.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.packageName)))
            }))
            addView(ui.switchRow("Read VIP notifications aloud", "While the glasses are connected; never during a call or a voice turn", p.notifReader, enabled = allowed) { p.notifReader = it })
            addView(ui.switchRow("Paused", null, p.notifPaused) { p.notifPaused = it })
            val seen = p.notifSeenApps
            val vip = p.notifVipApps.toMutableSet()
            addView(ui.body(if (seen.isEmpty()) "Apps show up here after they post a notification." else "VIP apps (tap to choose):", muted = true, sizeSp = 13f))
            val flow = Flow(a, ui.dp(8), 0)
            seen.entries.sortedBy { it.value.lowercase() }.forEach { (pkg, name) ->
                flow.addView(ui.chip(name, pkg in vip) { v ->
                    if (pkg in vip) vip -= pkg else vip += pkg
                    p.notifVipApps = vip
                    ui.paintChip(v, name, pkg in vip)
                }, android.view.ViewGroup.MarginLayoutParams(Ui.WRAP, Ui.WRAP))
            }
            addView(flow)
            addView(ui.input(p.notifVipPeople, "VIP people (optional): Alex, Mom") { p.notifVipPeople = it }, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = ui.dp(8) })
            val hours = (0..23).map { "%02d:00".format(it) }
            addView(ui.listRow("Quiet hours", if (p.notifQuietStart == p.notifQuietEnd) "None" else "%02d:00 to %02d:00".format(p.notifQuietStart / 60, p.notifQuietEnd / 60), R.drawable.ic_dark_mode) {
                ui.sheet("Quiet from", hours.mapIndexed { i, h -> SheetItem(h) {
                    p.notifQuietStart = i * 60
                    ui.sheet("Quiet until", hours.mapIndexed { j, h2 -> SheetItem(h2) { p.notifQuietEnd = j * 60; a.refresh() } })
                } } + SheetItem("No quiet hours") { p.notifQuietStart = 0; p.notifQuietEnd = 0; a.refresh() })
            })
            addView(ui.body("${NotifQueue.size} VIP message(s) waiting, ${NotifQueue.others} other notification(s) counted.", muted = true, sizeSp = 13f))
            addView(ui.buttonRow(btn("Read my notifications") { run(Match("notif.read")) }))
        }

        // ---- Meetings (#6) ----
        card(col, MEETINGS, "Meeting recorder · summary", R.drawable.ic_record,
            "\"record this meeting\" (asks that everyone agreed), \"stop the meeting\", \"summarize the meeting\"", anchors).apply {
            if (MeetingRecorder.recording) addView(ui.banner("Recording a meeting since ${stamp(MeetingRecorder.startedAt)}.", Tone.BAD, "Stop") { run(Match("meet.stop")) })
            MeetingRecorder.status?.let { addView(ui.body(it, sizeSp = 13f)) }
            addView(ui.body("Records with the phone's mic (put it on the table) in 5-minute parts, kept on the phone (about 14 MB an hour). Gemini writes the transcript and a summary " +
                "with decisions and action items. Recording people without their agreement may be illegal where you are.", muted = true, sizeSp = 13f))
            if (p.aiKey(AiProvider.GEMINI) == null) addView(ui.body("No Gemini key: recordings are kept as audio you can play or share, with no transcript or summary.", sizeSp = 13f))
            if (!MeetingRecorder.recording) addView(ui.buttonRow(btn("Record a meeting", R.drawable.ic_record) {
                a.confirm("Record this meeting?", "Everyone here should know and agree. The glasses will say that recording started.", "Everyone agreed") {
                    a.features.run(Match("meet.start"))?.after?.invoke()
                }
            }))
            // 4.2.2: each recording can be played, shared (its audio, and the transcript when there is one) and deleted.
            MeetingRecorder.meetings(a).take(5).forEach { d ->
                val sum = MeetingRecorder.summary(d)
                val name = d.name.removePrefix("meet-")
                val mins = MeetingRecorder.minutes(d)
                addView(ui.listRow(name, (sum?.lineSequence()?.firstOrNull()?.take(80) ?: "No summary") + " · about $mins min", R.drawable.ic_mic) {
                    ui.sheet("Meeting $name", listOfNotNull(
                        SheetItem("Play the recording", R.drawable.ic_play) {
                            val parts = MeetingRecorder.parts(d)
                            if (parts.isEmpty()) a.snack("This recording has no audio.")
                            else VoiceClips.play(a, parts, onEach = { a.snack("Playing ${it.name.removeSuffix(".aac")} on the phone's speaker…") }) { err -> a.snack(err?.let { "Couldn't play: $it" } ?: "Finished.") }
                        },
                        SheetItem("Stop playing", R.drawable.ic_stop) { VoiceClips.stop() },
                        sum?.let { SheetItem("Read the summary", R.drawable.ic_text_fields) { ui.dialog("Meeting $name", it, confirm = "Close") { true } } },
                        SheetItem("Share", R.drawable.ic_share) { if (!MeetingRecorder.share(a, d)) a.snack("This recording has no audio to share.") },
                        SheetItem("Delete", R.drawable.ic_delete, danger = true) {
                            a.confirm("Delete this meeting?", "Its recording, transcript and summary are deleted from this phone.", "Delete") {
                                VoiceClips.stop()
                                a.snack(if (MeetingRecorder.delete(d)) "Meeting deleted." else "Couldn't delete it (still recording?).")
                                a.refresh()
                            }
                        },
                    ))
                })
            }
        }

        // ---- Task guide (#7) ----
        val g = f.guide
        card(col, GUIDE, "Step-by-step guide", R.drawable.ic_check_circle,
            "\"walk me through making pizza dough\", then tap the glasses or say \"next step\" (or \"what's next\"), double tap or \"repeat the step\", \"go back a step\", " +
                "\"how many steps left\", \"does this look right\", \"stop the guide\". It closes after 30 minutes unused or when the app closes; \"resume the guide\" opens it again.", anchors).apply {
            if (g == null) addView(ui.buttonRow(btn("Start a guide", R.drawable.ic_add) { ask("Walk me through", "replacing a faucet cartridge", "Start") { run(Match("guide.start", mapOf("task" to it))) } }))
            else {
                addView(ui.text(g.title, Type.TITLE_SMALL))
                g.steps.forEachIndexed { i, st -> addView(ui.body((if (i == g.index) "▶ " else "${i + 1}. ") + st.text + if (st.timerSeconds > 0) " (${TaskGuide.spokenSecs(st.timerSeconds)})" else "",
                    muted = i != g.index, sizeSp = 13f)) }
                addView(ui.buttonRow(btn("Back") { run(Match("guide.back")) }, btn("Repeat") { run(Match("guide.repeat")) }, btn("Next", kind = Btn.FILLED) { run(Match("guide.next")) },
                    btn("Close") { run(Match("guide.stop")) }))
            }
        }

        // ---- Seeing (#8, #9, #22, #23) ----
        card(col, SEEING, "Find, read and identify", R.drawable.ic_photo_camera,
            "\"find the door\", \"read the label\", \"what bill is this\", \"what colour is this\", \"is anyone in front of me\", \"describe this in detail\", \"again\"", anchors).apply {
            addView(ui.buttonRow(
                btn("Find…") { ask("Find in view", "the exit sign", "Find") { run(Match("ai.find", mapOf("thing" to it))) } },
                btn("Read the label") { run(Match("ai.label")) },
                btn("What bill is this") { run(Match("ai.money")) },
                btn("What colour") { run(Match("color.what")) },
                btn("Anyone ahead") { run(Match("people.ahead")) },
                btn("Describe in detail") { run(Match("ai.detailed")) },
            ))
            addView(ui.switchRow("Detailed descriptions", "\"What am I looking at\" describes layout, doors, steps, people, text and hazards, with clock directions", p.detailedDescriptions) { p.detailedDescriptions = it })
            addView(ui.switchRow("Sharpest photos for reading", "Labels and pages use a burst photo (slower)", p.readingBurst) { p.readingBurst = it })
            addView(ui.body("People are only counted (on the phone), never recognised.", muted = true, sizeSp = 13f))
        }

        // ---- Documents (#10) ----
        card(col, DOCS, "Multi-page document reader", R.drawable.ic_text_fields,
            "\"read this document\", tap or \"next page\" for each page, the rear button or \"done\" to finish, then \"read it\", \"summarize the document\" or any question", anchors).apply {
            if (p.aiKey(AiProvider.GEMINI) == null) addView(ui.body("No Gemini key: the pages are saved as photos, but they can't be read to you.", sizeSp = 13f))
            addView(ui.body(when { f.docScanning -> "Scanning pages…"; f.docText != null -> "A document is ready."; else -> "No document yet." }, sizeSp = 13f))
            addView(ui.buttonRow(
                if (f.docScanning) btn("Next page") { run(Match("doc.page")) } else btn("Read a document") { run(Match("doc.start")) },
                *(if (f.docScanning) arrayOf(btn("Done", kind = Btn.FILLED) { run(Match("doc.done")) }) else emptyArray()),
                *(if (f.docText != null) arrayOf(btn("Read it") { run(Match("doc.read")) }, btn("Summarise") { run(Match("doc.summary")) }) else emptyArray()),
            ))
        }

        // ---- Briefing (#11, #20) and web answers (#12) ----
        card(col, BRIEFING, "Daily briefing · calendar · live web answers", R.drawable.ic_auto_awesome,
            "\"good morning\", \"what's next\", \"what's on today\"; questions about today's facts (\"is the pharmacy open\") are answered from the web", anchors).apply {
            addView(ui.buttonRow(btn("Play the briefing", R.drawable.ic_play) { run(Match("brief.run")) }, btn("What's next") { run(Match("cal.next")) }))
            addView(ui.switchRow("Next calendar event", if (a.hasCalendarPermission()) null else "Asks for calendar access (read only)", p.briefCalendar) { p.briefCalendar = it })
            addView(ui.switchRow("Batteries", null, p.briefBattery) { p.briefBattery = it })
            addView(ui.switchRow("VIP messages waiting", null, p.briefMessages) { p.briefMessages = it })
            addView(ui.switchRow("Reminders coming up", null, p.briefReminders) { p.briefReminders = it })
            addView(ui.switchRow("Weather", "Asks Gemini with Google Search, sending your town's name", p.briefWeather) { p.briefWeather = it })
            addView(ui.switchRow("Live web answers", "Gemini searches Google for questions about current facts and the chat lists the sites", p.webAnswers) { p.webAnswers = it })
        }

        // ---- Sound alerts (#15) ----
        card(col, SOUNDS, "Sound alerts", R.drawable.ic_volume_up,
            "\"listen for alarms\", \"stop listening for alarms\"", anchors).apply {
            addView(ui.banner("Not a certified safety device. It listens with the phone's mic for smoke and CO alarm patterns, sirens and repeated beeps, " +
                "and pauses while you talk to the assistant.", Tone.WARN))
            addView(ui.switchRow("Listen for alarms", SoundWatch.lastAlert?.let { "Last: $it" }, SoundWatch.running) { on ->
                run(Match(if (on) "sound.on" else "sound.off"))
            })
        }

        // ---- Inspection log (#16) ----
        val logItems = FeatureStores.memory(a).all().filter { it.kind == MemoryKind.LOG }
        card(col, LOGS, "Inspection log", R.drawable.ic_save,
            "\"log this\", \"log leaking pipe under the sink\", \"start a new log called kitchen\", \"export the log\"", anchors).apply {
            addView(ui.body("Current log: ${p.currentLog} (${logItems.count { it.log == p.currentLog }} items). Each item: a glasses photo, your note, place and time.", sizeSp = 13f))
            addView(ui.buttonRow(
                btn("Log this", R.drawable.ic_photo_camera) { run(Match("log.add")) },
                btn("New log") { ask("New log", "Kitchen", "Start") { run(Match("log.new", mapOf("log" to it))); a.refresh() } },
                btn("Export", R.drawable.ic_share) { a.features.exportLog().let { r -> r.say?.let { a.snack(it) }; r.after?.invoke() } },
            ))
            logItems.mapNotNull { it.log }.distinct().filter { it != p.currentLog }.forEach { name ->
                addView(ui.listRow(name, "${logItems.count { it.log == name }} items", R.drawable.ic_save) { p.currentLog = name; a.refresh() })
            }
        }

        // ---- Find my glasses (#17) ----
        val seen = FeatureStores.memory(a).latest(MemoryKind.GLASSES_SEEN)
        card(col, FIND, "Find my glasses", R.drawable.ic_glasses,
            "\"find my glasses\" (a loud tone through them, or where they were last connected)", anchors).apply {
            addView(ui.body(seen?.let { "Last disconnected ${stamp(it.at)}" + (it.place?.let { pl -> " near $pl" } ?: "") } ?: "The app notes where the glasses disconnect, while it's open and location is allowed.", sizeSp = 13f))
            addView(ui.buttonRow(btn(if (FindTone.playing) "Stop the tone" else "Play the tone") { if (FindTone.playing) FindTone.stop() else run(Match("glasses.find")); a.refresh() }))
        }

        // ---- Safety (#18) ----
        card(col, SAFETY, "SOS and check-in", R.drawable.ic_warning,
            "\"SOS\" or \"send SOS\" (5 seconds to cancel), \"check on me in 30 minutes\", \"I'm OK\"", anchors).apply {
            // 4.2.2: a missed check-in offers the SOS text in a notification, so it needs notifications on.
            if (!FeatureNotify.allowed(a)) addView(ui.banner("Notifications are off for P3 Companion, so a missed check-in can't show its SOS button and an SOS from the background can't open the text.",
                Tone.WARN, "Turn on") {
                a.withNotifications {
                    if (!FeatureNotify.allowed(a)) a.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName))
                    a.refresh()
                }
            })
            if (!ReminderScheduler.exactAllowed(a) && Build.VERSION.SDK_INT >= 31) addView(ui.banner("Check-ins may come a few minutes late until you allow alarms and reminders.", Tone.WARN, "Allow") {
                a.launch(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + a.packageName)))
            })
            addView(ui.body("SOS opens your messages app with a text and a map link to where you are, to these numbers. You press Send: nothing is sent by itself.", muted = true, sizeSp = 13f))
            addView(ui.input(p.sosContacts, "SOS numbers: +1 401 555 0100, …") { p.sosContacts = it; a.refresh() })
            addView(ui.body("${Sos.numbers(p.sosContacts).size} number(s) set.", muted = true, sizeSp = 13f))
            addView(ui.buttonRow(
                btn("Open the SOS text") { a.features.openSos() },
                btn("Check on me in 15 min") { run(Match("checkin.set", mapOf("dur" to "900"))) },
                btn("In 30 min") { run(Match("checkin.set", mapOf("dur" to "1800"))) },
                btn("I'm OK") { run(Match("checkin.ok")) },
            ))
        }

        // ---- Translation reply helper (#24) ----
        card(col, REPLY, "What should I say? (conversation translate)", R.drawable.ic_translate,
            "during conversation translate: \"what should I say\", then \"say the first one\"", anchors).apply {
            addView(ui.buttonRow(btn("Suggest replies") { run(Match("tr.suggest")) }, btn("Say the first") { run(Match("tr.say_choice", mapOf("n" to "1"))) },
                btn("Say the second") { run(Match("tr.say_choice", mapOf("n" to "2"))) }))
        }

        // ---- Privacy (#25) ----
        card(col, PRIVACY, "Bystander privacy", R.drawable.ic_lock,
            "\"blur faces on\", \"blur faces off\"", anchors).apply {
            addView(ui.switchRow("Blur faces before sending", "On the phone, before a photo goes to the AI, unless you ask about a person", p.blurFaces) { p.blurFaces = it })
            addView(ui.switchRow("Announce recording", "\"Recording started\" and \"Recording stopped\" for memos, video and meetings (the glasses have no light the app can control)", p.announceRecording) { p.announceRecording = it })
            addView(ui.body("The app never recognises strangers' faces.", muted = true, sizeSp = 13f))
        }

        // ---- Taps (media keys) ----
        card(col, TAPS, "Glasses taps", R.drawable.ic_play,
            "tap, hold or swipe: talk; double tap: what am I looking at; rear button: repeat or stop the answer; the photo button takes its own photo (change in Settings › Glasses buttons)", anchors).apply {
            addView(ui.choiceRow("Glasses taps control", TapsControl.values().map { it.label }, p.tapsControl.ordinal) { i ->
                p.tapsControl = TapsControl.values()[i]; HardwareKeys.refresh(a, a.assistant.voiceChatOn, p.mediaKeysAlways)
            })
            addView(ui.body("P3 Companion holds the glasses' media keys while they're connected, except while another app plays music.", muted = true, sizeSp = 13f))
        }

        val root = ui.screen("Features", col, back = { a.goBack() })
        focus?.let { id ->
            focus = null
            anchors[id]?.let { v -> v.post { (root.getChildAt(1) as? ScrollView)?.smoothScrollTo(0, v.top) } }
        }
        return root
    }

    private fun main(block: () -> Unit) { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(block, 300) }

    companion object {
        const val MEMORY = "memory"
        const val PLACES = "places"
        const val REMINDERS = "reminders"
        const val LOOK = "look"
        const val CLIP = "clip"
        const val NOTIFICATIONS = "notifications"
        const val MEETINGS = "meetings"
        const val GUIDE = "guide"
        const val SEEING = "seeing"
        const val DOCS = "docs"
        const val BRIEFING = "briefing"
        const val SOUNDS = "sounds"
        const val LOGS = "logs"
        const val FIND = "find"
        const val SAFETY = "safety"
        const val REPLY = "reply"
        const val PRIVACY = "privacy"
        const val TAPS = "taps"
    }
}
