package com.zdycomp.p3companion

import android.view.View
import android.widget.LinearLayout

/**
 * 4.3.0 (plan §0.2): Advanced › Device check. One step at a time: what to do, when it passes, what the app measured,
 * and Pass / Fail / Skip (plus "Turn on for this check" for an experiment that's off). One report at the end.
 * Leaving the app (P1 locks the phone, P16 reopens the app) doesn't stop it; Stop or Back does.
 */
class DeviceCheckScreen(private val a: MainActivity) : Screen {
    override val label = "Device check"

    // 4.4.1: the run lives in the process ([DeviceCheckRun.active]), so a rebuilt activity picks it up again.
    private var run: DeviceCheckRun?
        get() = DeviceCheckRun.active
        set(v) { DeviceCheckRun.active = v }

    init { DeviceCheckRun.active?.attach(a) { a.runOnUiThread { a.refresh() } } }

    override fun build(): View {
        val ui = a.ui
        val col = ui.page()
        val r = run
        if (r == null || (r.finished && r.report == null)) intro(col) else if (r.finished) done(col, r) else step(col, r)
        return ui.screen("Device check", col, back = { if (!onBack()) a.goBack() })
    }

    private fun intro(col: LinearLayout) {
        val ui = a.ui
        val card = ui.card()
        card.addView(ui.heading("Prove what works on your glasses", R.drawable.ic_check_circle))
        card.addView(ui.body(
            "About 15 minutes with the glasses on and connected. Each step is spoken and shown: do what it says, then mark " +
                "Pass, Fail or Skip. Some steps measure the result themselves and suggest the answer. At the end you get one report " +
                "to share; failures go to the top of the fix list.",
            muted = true, sizeSp = 14f,
        ))
        val left = DeviceCheck.leftOut(a.prefs.deviceCheckSkips)
        if (left.isNotEmpty()) card.addView(ui.body("Left out (skipped twice for a missing setup): " + left.joinToString(), muted = true, sizeSp = 13f)
            .apply { setPadding(0, ui.dp(8), 0, 0) })
        card.addView(ui.button("Start the Device check", Btn.FILLED, R.drawable.ic_play) {
            a.withMic {
                run = DeviceCheckRun(a) { a.runOnUiThread { a.refresh() } }.also { it.start() }
                a.refresh()
            }
        }, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = ui.dp(12) })
        col.addView(card)
        a.prefs.deviceCheckReport?.let { rep ->
            col.addView(ui.sectionLabel("Last report"))
            col.addView(reportCard(rep))
        }
    }

    private fun step(col: LinearLayout, r: DeviceCheckRun) {
        val ui = a.ui
        val s = r.current
        col.addView(ui.progress().apply { max = r.steps.size; progress = r.index.coerceAtLeast(0) })
        col.addView(ui.text("Step ${r.index + 1} of ${r.steps.size}", Type.LABEL_LARGE, ui.s.onSurfaceVariant).apply {
            setPadding(0, ui.dp(8), 0, ui.dp(8))
        })
        if (s == null) { col.addView(ui.body("Finishing…")); return }
        val card = ui.card()
        card.addView(ui.text("${s.id} · ${s.title}", Type.TITLE_LARGE))
        card.addView(ui.body(s.prompt, sizeSp = 16f).apply { setPadding(0, ui.dp(8), 0, 0) })
        card.addView(ui.text("Passes when: ${s.passWhen}", Type.BODY_MEDIUM, ui.s.onSurfaceVariant).apply { setPadding(0, ui.dp(8), 0, 0) })
        val off = s.experiments.filter { !a.prefs.experiment(it) }
        if (off.isNotEmpty()) {
            card.addView(ui.banner("Off now: " + off.joinToString { it.label }, Tone.INFO, "Turn on for this check") { r.turnOn() })
        }
        r.notes.forEach { n -> card.addView(ui.text(n, Type.BODY_MEDIUM, ui.s.primary).apply { setPadding(0, ui.dp(6), 0, 0) }) }
        val sug = r.suggested?.verdict
        card.addView(ui.buttonRow(
            ui.button("Pass", if (sug == DeviceCheck.Verdict.PASS || sug == null) Btn.FILLED else Btn.TONAL, R.drawable.ic_check, full = false) { r.mark(DeviceCheck.Verdict.PASS) },
            ui.button("Fail", if (sug == DeviceCheck.Verdict.FAIL) Btn.FILLED else Btn.TONAL, R.drawable.ic_error, full = false) { r.mark(DeviceCheck.Verdict.FAIL) },
            ui.button("Skip", Btn.TEXT, full = false) { r.mark(DeviceCheck.Verdict.SKIPPED) },
        ).apply { setPadding(0, ui.dp(12), 0, 0) })
        col.addView(card)
        col.addView(ui.button("Stop the check", Btn.TEXT, R.drawable.ic_stop, full = false) { r.stop(); a.refresh() })
        if (r.results.isNotEmpty()) {
            col.addView(ui.sectionLabel("So far"))
            val g = ui.group()
            r.results.forEach { res -> g.addView(ui.listRow(DeviceCheck.line(res), null)) }
            col.addView(g)
        }
    }

    private fun done(col: LinearLayout, r: DeviceCheckRun) {
        val ui = a.ui
        val card = ui.card()
        card.addView(ui.heading("Done: " + DeviceCheck.summary(r.results), R.drawable.ic_check_circle))
        val fix = DeviceCheck.fixFirst(r.results)
        if (fix.isNotEmpty()) card.addView(ui.body("Fix first:\n" + fix.joinToString("\n") { "• $it" }, sizeSp = 14f).apply { setPadding(0, ui.dp(8), 0, 0) })
        card.addView(ui.buttonRow(
            ui.button("Share report", Btn.FILLED, R.drawable.ic_share, full = false) { share(r.report ?: "") },
            ui.button("Run again", Btn.TEXT, R.drawable.ic_refresh, full = false) { run = null; a.refresh() },
        ).apply { setPadding(0, ui.dp(12), 0, 0) })
        col.addView(card)
        r.report?.let { col.addView(reportCard(it)) }
    }

    private fun reportCard(text: String): View {
        val ui = a.ui
        return ui.outlinedCard().apply {
            addView(ui.mono(AdvancedScreen.redact(text.lines().take(60).joinToString("\n"))))
            addView(ui.button("Share report", Btn.TEXT, R.drawable.ic_share, full = false) { share(text) })
        }
    }

    private fun share(text: String) = a.shareText("P3 Companion device check", AdvancedScreen.redact(text))

    /** Back during a check asks first, then stops it (its results so far make the report). */
    override fun onBack(): Boolean {
        val r = run ?: return false
        if (r.finished) return false
        a.confirm("Stop the Device check?", "The steps done so far make the report.", "Stop") { r.stop(); a.refresh() }
        return true
    }

    /** The app went to the background (P1 locks the phone; P16 reopens the app): the check keeps going. */
    fun left() { run?.paused() }

    fun resumed() { run?.resumed() }
}
