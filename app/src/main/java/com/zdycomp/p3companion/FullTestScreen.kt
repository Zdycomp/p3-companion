package com.zdycomp.p3companion

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import java.io.File
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 4.2 Diagnostics › Full glasses test: every open device test in one guided session (FullTest has the
 * plan, the safety list and the report). Taps and buttons are captured (media keys and link pushes, with
 * timing) instead of running their actions; reads go through XkGlasses.testRequest, which refuses anything
 * off the safe list; the two writes run only when chosen here. The 2B frame is counted, never answered.
 */
class FullTestScreen(private val a: MainActivity) : Screen {
    override val label = "Full glasses test"

    private val main = Handler(Looper.getMainLooper())
    private var optLanguage = false
    private var optFind = false
    private var running = false
    private var plan: FullTestPlan? = null
    private var stepIndex = -1
    private var now: String? = null
    private val results = ArrayList<FullTest.Result>()
    /** 4.2.1: the media keys the guided steps caught, for the media-key step's verdict. */
    private val guidedKeys = ArrayList<Capture>()
    /** 4.2.3: the key codes each guided step got (downs only), for the report. */
    private val stepKeys = LinkedHashMap<FullStep, List<String>>()
    private var stepStart = 0L
    /** 4.2.5: every key and push of the pass with its time; each guided step's time on screen ([GuidedSteps]). */
    private val allCaps = ArrayList<Capture>()
    private val windows = ArrayList<GuidedSteps.Window>()
    /** 4.2.5: the step being waited for (a gesture or the media keys), polled every 250 ms. */
    private var waitingFor: FullStep? = null
    private var mediaWanted = 5
    private val poll = object : Runnable {
        override fun run() { if (running) { tick(); if (waitingFor != null) main.postDelayed(this, 250) } }
    }
    private val pushCounts = HashMap<String, Int>()
    private var report: String? = null
    private var visible = false
    private var saved: Saved? = null

    private class Saved(val onGesture: ((Gesture) -> Unit)?, val touchTap: ((String, ByteArray) -> Unit)?, val button: ((String, ByteArray) -> Unit)?)

    private fun connected() = a.glasses.state.let { it == XkGlasses.State.READY || it == XkGlasses.State.BUSY }

    override fun build(): View {
        visible = true
        val ui = a.ui
        val col = ui.page()
        val intro = ui.card()
        intro.addView(ui.body("One pass through every glasses test still open: taps and buttons (media keys and link pushes), the media-key test, " +
            "the safe reads (1017, 5712, 5770, 1007, 2600, 4110), the 2B frames, Gemini and the glasses' own Opus, echo, and photo timing. " +
            "It takes about 4 minutes and ends with one report to share. Nothing that can change, erase or unpair the glasses is sent; the 2B frame is never answered.",
            muted = true, sizeSp = 13f))
        if (!connected()) intro.addView(ui.banner("Connect the glasses first; only the 2B count runs without them.", Tone.WARN, "Glasses tab") { a.show(MainActivity.TAB_GLASSES) })
        col.addView(intro)

        val opts = ui.card()
        opts.addView(ui.heading("Optional, asked first", R.drawable.ic_warning))
        opts.addView(ui.switchRow("Prompt language round trip (2420)", "Reads the glasses' prompt language, sets it to the same (or English), reads it back, and sets the original again",
            optLanguage, enabled = !running) { optLanguage = it })
        val findNote = if (ModelQuirks.unsupported(a.glasses.model, a.glasses.deviceName).contains("5110")) ModelQuirks.FIND_NOTE
            else "Asks the glasses to ring once for 3 seconds, then stop. The glasses may ring or beep; most likely they refuse it"
        opts.addView(ui.switchRow("Find device (5110 / 5120)", findNote,
            optFind, enabled = !running) { optFind = it })
        col.addView(opts, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = ui.dp(8) })

        val st = ui.card()
        st.addView(ui.heading(if (running) "Running" else if (report != null) "Done" else "Ready", R.drawable.ic_bolt))
        now?.let { st.addView(ui.text(it, Type.TITLE_SMALL, ui.s.primary)) }
        plan?.let { p -> st.addView(ui.body("Step ${(stepIndex + 1).coerceAtMost(p.steps.size)} of ${p.steps.size}", muted = true, sizeSp = 13f)) }
        results.forEach { r -> st.addView(ui.body("[${r.status.mark}] ${r.step.title}: ${r.text}", sizeSp = 13f)) }
        if (!running) st.addView(ui.button(if (report != null) "Run again" else "Start the full test", Btn.FILLED, R.drawable.ic_play) { confirmStart() })
        else st.addView(ui.button("Stop", Btn.OUTLINED, R.drawable.ic_stop) { finish("stopped") })
        report?.let { r ->
            st.addView(ui.buttonRow(
                ui.button("Share the report", Btn.TONAL, R.drawable.ic_share, full = false) { a.shareText("P3 Companion full glasses test", r) },
                ui.button("Copy to the log", Btn.TEXT, full = false) { r.lines().forEach { a.glasses.addLog("Full test: $it") }; a.snack("Added to the connection log.") },
            ))
        }
        col.addView(st, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = ui.dp(8) })
        return ui.screen("Full glasses test", col, back = { goBack() })
    }

    override fun onHidden() { visible = false }

    /** 4.2.2: the back arrow and the system back go to where the test was opened (Diagnostics or Features). */
    private fun goBack() { a.show(a.fullTestFrom) }

    override fun onBack(): Boolean { goBack(); return true }

    /** 4.2.2: the screen was left (another screen, or the app went to the background): a running test ends. */
    fun left() { if (running) finish("left") }

    private fun redraw() { if (visible) a.refresh() }

    private fun confirmStart() {
        val extras = listOfNotNull(if (optLanguage) "the prompt language round trip (2420)" else null, if (optFind) "Find device (the glasses may ring)" else null)
        if (extras.isEmpty()) { start(); return }
        a.confirm("Also run these?", "You chose " + extras.joinToString(" and ") + ". Both are reversible. Go ahead?", "Run them") { start() }
    }

    private fun start() {
        if (running) return
        val hasGemini = a.prefs.aiKey(AiProvider.GEMINI) != null
        plan = FullTestPlan.make(connected(), hasGemini, optLanguage, optFind)
        results.clear(); report = null; pushCounts.clear(); guidedKeys.clear(); stepKeys.clear(); allCaps.clear(); windows.clear()
        running = true
        if (a.assistant.voiceChatOn) a.assistant.endVoiceChat("full glasses test")
        // Capture instead of acting: media keys, touch pushes and the photo button go to the test while it runs.
        saved = Saved(HardwareKeys.onGesture, a.touchTap, a.glasses.onButtonPush)
        HardwareKeys.onGesture = { }
        // 4.2.5: every key of the pass is kept with the time of its DOWN; steps take theirs by time ([GuidedSteps.stepFor]).
        HardwareKeys.keyTap = { name, _, down, t ->
            if (down) allCaps += Capture("key", name, t)
            else {
                val i = allCaps.indexOfLast { it.source == "key" && it.code == name && it.heldMs < 0 }
                if (i >= 0) allCaps[i] = allCaps[i].copy(heldMs = t - allCaps[i].atMs) else allCaps += Capture("key", "$name (up only)", t)
            }
        }
        // 4.2.1: pinned, so nothing hands the keys back during the pass (4.2.0's media-key step lost them).
        // 4.2.3: pinned owns them (session playing; 4.2.4: claimed with a short clip, no loop) from the start to the end.
        HardwareKeys.pinned = true
        HardwareKeys.setActive(a, true)
        main.post { a.glasses.addLog("Full test keys: " + HardwareKeys.describe()) }
        a.touchTap = { _, _ -> }
        a.glasses.onButtonPush = null
        a.glasses.pushTap = { node, data ->
            if (node in SafeNodes.LISTEN) pushCounts.merge(node, 1, Int::plus)
            if (node in SafeNodes.LISTEN) allCaps += Capture("spp", node + if (data.isNotEmpty() && data.size <= 8) ":" + XkGlasses.hex(data).replace(" ", "") else "", SystemClock.elapsedRealtime())
        }
        a.glasses.addLog("Full glasses test started (" + plan!!.steps.joinToString(", ") { it.name } + ")")
        stepIndex = -1
        next()
    }

    private fun say(text: String) { a.assistant.say(text) }

    private fun next() {
        if (!running) return
        val p = plan ?: return
        stepIndex++
        val step = p.steps.getOrNull(stepIndex) ?: run { finish(null); return }
        now = step.prompt
        stepStart = SystemClock.elapsedRealtime()
        redraw()
        when (step) {
            in FullStep.GESTURES -> {
                // 4.2.5: the step waits for its gesture (up to 10 s), then listens a moment more for the rest of it.
                windows += GuidedSteps.Window(step, stepStart)
                say(step.prompt)
                startWaiting(step)
            }
            FullStep.MEDIA_KEYS -> {
                // 4.2.1: make sure the app's media session is the one holding the keys now (it's retaken if it was let go),
                // and count every key from the step's start, the spoken prompt included.
                // 4.2.3: the verdict counts the keys the session itself got (its own raw record), and says how it held them.
                // 4.2.5: it says what to do, ends once the taps arrived, and passes when the guided steps already proved the keys.
                val held = HardwareKeys.holding
                mediaHeld = held
                if (held) HardwareKeys.reassertNow(a) else HardwareKeys.setActive(a, true)
                main.post { a.glasses.addLog("Full test media keys: " + HardwareKeys.describe()) }
                val proven = guidedKeys.isNotEmpty()
                mediaWanted = FullTest.mediaKeysWanted(proven)
                now = FullTest.mediaKeysPrompt(proven)
                redraw()
                say(now!!)
                startWaiting(step)
            }
            FullStep.READS -> reads()
            FullStep.CUSTOM_2B -> done(FullTest.customLine(a.glasses.customCmdCounts.toMap()))
            FullStep.LANGUAGE -> language()
            FullStep.FIND -> find()
            FullStep.OGG -> ogg()
            FullStep.ECHO -> echo()
            FullStep.BURST -> burst()
            else -> done(FullTest.Result(step, FullTest.Status.SKIP, "not run"))
        }
    }

    private fun after(ms: Long, then: () -> Unit) = main.postDelayed({ if (running) then() }, ms)

    private var mediaHeld = false

    private fun startWaiting(step: FullStep) {
        waitingFor = step
        main.removeCallbacks(poll)
        main.postDelayed(poll, 250)
    }

    /** 4.2.5: one look at the step being waited for: still waiting (the countdown on screen), or close it. */
    private fun tick() {
        val step = waitingFor ?: return
        val t = SystemClock.elapsedRealtime()
        val mine = allCaps.filter { it.atMs >= stepStart }
        if (step == FullStep.MEDIA_KEYS) {
            val keys = HardwareKeys.rawSince(stepStart).count { it.down }
            val limit = stepStart + if (mediaWanted == 1) GuidedSteps.WAIT_MS else step.windowMs
            if (keys >= mediaWanted || t >= limit) { waitingFor = null; after(GuidedSteps.SETTLE_MS) { closeMediaKeys() }; return }
            now = FullTest.mediaKeysPrompt(mediaWanted == 1) + "\n" + "$keys of $mediaWanted, ${(limit - t + 999) / 1000} s left"
            redraw()
            return
        }
        val closeAt = GuidedSteps.closeAt(step, stepStart, mine)
        if (t >= closeAt) {
            waitingFor = null
            val i = windows.indexOfLast { it.step == step && it.endMs == GuidedSteps.OPEN }
            if (i >= 0) windows[i] = windows[i].copy(endMs = t)
            now = step.prompt + "\n" + "Done listening."
            redraw()
            // A key that arrives up to a second after the step closed still counts for it.
            after(GuidedSteps.LATE_MS + 50) { closeGesture(step, t) }
            return
        }
        val text = step.prompt + "\n" + GuidedSteps.waitingText(step, closeAt - t, mine.isNotEmpty())
        if (text != now) { now = text; redraw() }
    }

    private fun closeGesture(step: FullStep, endMs: Long) {
        val got = GuidedSteps.attribute(windows, allCaps)[step].orEmpty()
        val keys = got.filter { it.source == "key" }
        guidedKeys += keys
        stepKeys[step] = keys.map { it.code }
        done(GuidedSteps.line(step, got, stepStart, endMs))
    }

    private fun closeMediaKeys() {
        val got = HardwareKeys.rawSince(stepStart).filter { it.down }.map { Capture("key", it.name, it.atMs) }
        val pushes = allCaps.filter { it.source != "key" && it.atMs >= stepStart }
        done(FullTest.mediaKeyVerdict(got + pushes, taps = mediaWanted, earlier = guidedKeys.toList(), holding = mediaHeld,
            byStep = stepKeys.toMap(), held = HardwareKeys.describe(), provenPasses = true))
    }

    private fun done(r: FullTest.Result) {
        if (!running) return
        results += r
        a.glasses.addLog("Full test ${r.step.title}: [${r.status.mark}] ${r.text}")
        main.postDelayed({ next() }, 800)
    }

    // ---- R1-R3: safe reads ----
    private fun reads() {
        val nodes = listOf("1017", "5712", "5770", "1007", "2600", "4110")
        val lines = ArrayList<String>()
        fun one(i: Int) {
            if (!running) return
            val n = nodes.getOrNull(i) ?: run {
                done(FullTest.Result(FullStep.READS, FullTest.Status.INFO, lines.joinToString("; "))); return
            }
            a.glasses.testRequest(n, SafeNodes.READ, ByteArray(0), optedIn = false, timeoutMs = 2_000) { r -> lines += r.line(); main.postDelayed({ one(i + 1) }, 300) }
        }
        one(0)
    }

    // ---- W1: 2420 round trip (opt-in) ----
    private fun language() {
        val g = a.glasses
        g.readPromptLanguage { list, cur ->
            if (list == null || cur == null) { done(FullTest.Result(FullStep.LANGUAGE, FullTest.Status.NONE, "the glasses didn't answer 2410/2420 (list ${list?.joinToString() ?: "?"}, current ${cur ?: "?"}); nothing written")); return@readPromptLanguage }
            val target = if ("en" in list) "en" else cur
            if (!SafeNodes.languageWriteOk(list, target)) { done(FullTest.Result(FullStep.LANGUAGE, FullTest.Status.NONE, "no tag from the glasses' own list to write; nothing written")); return@readPromptLanguage }
            g.testRequest("2420", SafeNodes.WRITE, PromptLanguage.payload(target), optedIn = true) { w ->
                g.readPromptLanguage { _, back ->
                    val accepted = w.answered && w.error == null
                    val restore = { text: String ->
                        if (FullTest.mustRestoreLanguage(accepted, target, cur, back) && SafeNodes.languageWriteOk(list, cur)) g.testRequest("2420", SafeNodes.WRITE, PromptLanguage.payload(cur), optedIn = true) { r2 ->
                            done(FullTest.Result(FullStep.LANGUAGE, FullTest.Status.PASS, "$text; set back to $cur (${r2.error ?: if (r2.answered) "ok" else "no answer"})"))
                        } else done(FullTest.Result(FullStep.LANGUAGE, if (w.answered && w.error == null) FullTest.Status.PASS else FullTest.Status.INFO, "$text; nothing to restore"))
                    }
                    restore("list ${list.joinToString()}, was $cur, wrote $target (${w.error ?: if (w.answered) "accepted" else "no answer"}), read back ${back ?: "?"}")
                }
            }
        }
    }

    // ---- W2: find device (opt-in) ----
    private fun find() {
        say("The glasses may ring now.")
        a.glasses.testRequest("5110", SafeNodes.EXECUTE, SafeNodes.FIND_PAYLOAD, optedIn = true) { r ->
            after(4_000) {
                a.glasses.testRequest("5120", SafeNodes.EXECUTE, ByteArray(0), optedIn = true) { s ->
                    done(FullTest.Result(FullStep.FIND, if (r.answered && r.error == null) FullTest.Status.PASS else FullTest.Status.INFO,
                        "5110 [01 03]: ${r.error ?: if (r.answered) "accepted (did they ring?)" else "no answer"}; 5120: ${s.error ?: if (s.answered) "accepted" else "no answer"}"))
                }
            }
        }
    }

    // ---- T4: Gemini and the glasses' own Opus ----
    private fun record(ms: Long, then: (ShortArray, List<ByteArray>, List<Pair<Long, Double>>) -> Unit) {
        val s = GlassesMicStream(a.glasses)
        val pcm = ArrayList<ShortArray>()
        val packets = ArrayList<ByteArray>()
        val levels = ArrayList<Pair<Long, Double>>()
        var t0 = 0L
        s.addListener { chunk ->
            synchronized(pcm) { pcm += chunk }
            var e = 0.0; for (v in chunk) e += v.toDouble() * v
            val rms = sqrt(e / maxOf(1, chunk.size))
            synchronized(levels) { levels += (SystemClock.elapsedRealtime() - t0) to (if (rms <= 0) -120.0 else 20 * log10(rms / 32768.0)) }
        }
        s.addPacketListener { p -> synchronized(packets) { packets += p } }
        s.start { err ->
            if (err != null) { s.stop(); then(ShortArray(0), emptyList(), emptyList()); return@start }
            t0 = SystemClock.elapsedRealtime()
            synchronized(pcm) { pcm.clear() }; synchronized(packets) { packets.clear() }; synchronized(levels) { levels.clear() }
            main.postDelayed({
                s.stop()
                val flat = synchronized(pcm) { val n = pcm.sumOf { it.size }; ShortArray(n).also { out -> var at = 0; pcm.forEach { System.arraycopy(it, 0, out, at, it.size); at += it.size } } }
                then(flat, synchronized(packets) { packets.toList() }, synchronized(levels) { levels.toList() })
            }, ms)
        }
    }

    private fun ogg() {
        val key = a.prefs.aiKey(AiProvider.GEMINI) ?: run { done(FullTest.Result(FullStep.OGG, FullTest.Status.SKIP, "needs a Gemini key")); return }
        say("Say: this is the voice test.")
        main.postDelayed({
            record(4_500) { pcm, packets, _ ->
                if (packets.isEmpty()) { done(FullTest.Result(FullStep.OGG, FullTest.Status.FAIL, "the glasses' mic stream didn't start")); return@record }
                FeatureStores.io.execute {
                    val model = a.prefs.geminiTextAuto ?: AiWire.TRANSCRIBE_MODEL
                    val lang = Languages.byName(a.prefs.replyLanguage).name
                    // 4.2.5: each format within 15 s (4.2.4's WAV waited 51 s on a busy Gemini); a busy answer is tried once more after 1 s.
                    fun one(bytes: ByteArray, mime: String): Pair<Boolean, String> {
                        val t0 = SystemClock.elapsedRealtime()
                        var r = runCatching { AiClient.transcribe(key, bytes, lang, model, mime, GeminiStt.TOTAL_MS) }
                        var note = ""
                        if (GeminiStt.outcome(r.getOrNull(), r.exceptionOrNull()) == GeminiStt.Outcome.BUSY) {
                            val left = GeminiStt.TOTAL_MS - (SystemClock.elapsedRealtime() - t0) - GeminiStt.RETRY_DELAY_MS
                            if (left >= GeminiStt.MIN_TRY_MS) {
                                Thread.sleep(GeminiStt.RETRY_DELAY_MS)
                                note = " (busy at first, asked again after 1 s)"
                                r = runCatching { AiClient.transcribe(key, bytes, lang, model, mime, left) }
                            }
                        }
                        val ms = SystemClock.elapsedRealtime() - t0
                        val ok = r.getOrNull()?.isNotBlank() == true
                        return ok to ("$mime ${bytes.size / 1024} KB, $ms ms$note: " + r.fold({ "\"${it ?: "(nothing)"}\"" }, { "failed (${(it as? AiException)?.httpCode ?: ""} ${it.message})" }))
                    }
                    val (oggOk, oggLine) = one(OggOpus.build(packets), OggOpus.MIME)
                    val (_, wavLine) = one(Wav.pcm16(pcm, MicCapture.RATE), "audio/wav")
                    main.post {
                        if (oggOk) a.prefs.geminiOggState = AudioUpload.OGG_WORKS
                        else if (oggLine.contains("failed (400") || oggLine.contains("failed (415")) a.prefs.geminiOggState = AudioUpload.OGG_REFUSED
                        done(FullTest.Result(FullStep.OGG, if (oggOk) FullTest.Status.PASS else FullTest.Status.INFO, "$oggLine; $wavLine"))
                    }
                }
            }
        }, 1_800)
    }

    // ---- echo and barge-in ----
    private fun echo() {
        say("Stay quiet for a moment.")
        main.postDelayed({
            var speechFrom = -1L; var speechTo = -1L
            record(9_000) { _, _, levels ->
                if (levels.isEmpty()) { done(FullTest.Result(FullStep.ECHO, FullTest.Status.FAIL, "the glasses' mic stream didn't start")); return@record }
                val quiet = levels.filter { it.first < 1_800 }.map { it.second }
                val during = levels.filter { speechFrom >= 0 && it.first in (speechFrom + 300)..(if (speechTo > 0) speechTo else Long.MAX_VALUE) }.map { it.second }
                if (quiet.isEmpty() || during.isEmpty()) done(FullTest.Result(FullStep.ECHO, FullTest.Status.NONE, "couldn't time the spoken sentence"))
                else done(FullTest.echoLine(quiet.average(), during.average()))
            }
            val t0 = SystemClock.elapsedRealtime()
            main.postDelayed({
                speechFrom = SystemClock.elapsedRealtime() - t0
                a.assistant.speech.speak("This is the echo test. I am talking through the glasses while their microphone listens.",
                    Languages.byName(a.prefs.replyLanguage).tag, throughCall = false) { speechTo = SystemClock.elapsedRealtime() - t0 }
            }, 2_200)
        }, 2_500)
    }

    // ---- photo timing ----
    private fun burst() {
        val times = ArrayList<Long>()
        fun shot(i: Int) {
            if (!running) return
            if (i >= 2) { done(FullTest.burstLine(times)); return }
            val t0 = SystemClock.elapsedRealtime()
            a.glasses.takePhoto(onDone = { uri ->
                if (uri != null) times += SystemClock.elapsedRealtime() - t0
                main.postDelayed({ shot(i + 1) }, 500)
            }, announce = false)
        }
        if (a.glasses.state != XkGlasses.State.READY) { done(FullTest.Result(FullStep.BURST, FullTest.Status.NONE, "the glasses were busy")); return }
        shot(0)
    }

    private fun finish(why: String?) {
        if (!running) return
        running = false
        waitingFor = null
        main.removeCallbacks(poll)
        now = why?.let { "Stopped." } ?: "Finished."
        saved?.let { HardwareKeys.onGesture = it.onGesture; a.touchTap = it.touchTap; a.glasses.onButtonPush = it.button }
        saved = null
        HardwareKeys.keyTap = null
        HardwareKeys.pinned = false
        a.glasses.pushTap = null
        HardwareKeys.refresh(a, a.assistant.voiceChatOn, a.prefs.mediaKeysAlways)
        val p = plan
        val secrets = listOfNotNull(a.prefs.userKey, a.prefs.aiKey(AiProvider.GEMINI), a.prefs.aiKey(AiProvider.CLAUDE))
        val text = FullTest.report(a.appVersion(), a.glasses.deviceName ?: a.prefs.glassesName ?: "not connected", a.glasses.firmware, System.currentTimeMillis(),
            results, p?.skipped.orEmpty(), pushCounts, a.glasses.logLines(120), secrets)
        report = text
        runCatching { File(a.filesDir, "reports").apply { mkdirs() }.let { File(it, "full-test-${System.currentTimeMillis()}.txt").writeText(text) } }
        a.glasses.addLog("Full glasses test ${if (why != null) "stopped" else "finished"}: ${results.size} results")
        say(if (why != null) "Test stopped." else "The full glasses test is done. Share the report from the screen.")
        redraw()
    }
}
