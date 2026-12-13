package com.zdycomp.p3companion

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 4.3.0 (plan §4.2): Settings › Advanced, one level: Check and share (the Device check is the one diagnostics flow
 * with one report; Test voice; the full glasses test; the connection log), Experiments, Voice, AI, Keys and the
 * settings file. Drawn from [SettingsSpec.advanced].
 */
class AdvancedScreen(private val a: MainActivity) : Screen {
    override val label = "Advanced"

    @Volatile private var running = false
    @Volatile private var testText: String? = null
    private var resultsBox: LinearLayout? = null
    private var logView: TextView? = null
    private var showLog = false
    private var visible = false
    /** 4.5.0: Fine-tuning shows in place of Advanced (its back arrow comes back here). */
    private var tuningOpen = false

    override fun onBack(): Boolean {
        if (!tuningOpen) return false
        tuningOpen = false
        a.refresh()
        return true
    }

    override fun build(): View {
        val ui = a.ui
        visible = true
        if (tuningOpen) return FineTuningView(a) { tuningOpen = false; a.refresh() }.build()
        val col = ui.page()

        // The last Device check, if there is one.
        a.prefs.deviceCheckReport?.let { r ->
            val card = ui.tonalCard()
            card.addView(ui.text("Last Device check", Type.TITLE_SMALL))
            card.addView(ui.body(r.lines().firstOrNull { it.startsWith("Result") || it.contains("PASS") } ?: r.lines().first(), muted = true, sizeSp = 13f))
            card.addView(ui.buttonRow(
                ui.button("Share report", Btn.TEXT, R.drawable.ic_share, full = false) { a.shareText("P3 Companion device check", redact(r)) },
            ))
            col.addView(card, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { bottomMargin = ui.dp(8) })
        }

        SpecViews.draw(a, col, SettingsSpec.advanced(a.prefs, SpecViews.env(a))) { action ->
            when (action) {
                SettingsSpec.Action.TEST_VOICE -> { if (!running) a.withMic { voiceTest() }; true }
                SettingsSpec.Action.CONNECTION_LOG -> { showLog = !showLog; a.refresh(); true }
                SettingsSpec.Action.FINE_TUNING -> { tuningOpen = true; a.refresh(); true }
                else -> false
            }
        }

        // 4.5.0: the assistant options (tap to talk, the glasses' mic, voice commands, hold to talk, pitch, Gemini's
        // speech model, quick photo questions) had no row in 4.4.1; they're here again.
        col.addView(ui.sectionLabel("Assistant options"))
        col.addView(AiSetup.optionsGroup(a))

        if (running || testText != null) {
            val results = ui.card()
            results.addView(ui.heading("Test voice", R.drawable.ic_mic))
            val box = ui.column()
            resultsBox = box
            render(testText)
            results.addView(box)
            if (!running && testText != null) results.addView(ui.button("Share", Btn.TEXT, R.drawable.ic_share, full = false) {
                a.shareText("P3 Companion voice test", redact(testText ?: ""))
            })
            col.addView(results, 0)
        }

        if (showLog) {
            val logCard = ui.card()
            logCard.addView(ui.heading("Connection log", R.drawable.ic_history))
            val lv = ui.mono(logText()).apply { setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12)) }
            logView = lv
            logCard.addView(ScrollView(a).apply {
                background = ui.rounded(ui.s.surfaceContainerLowest, 12)
                isNestedScrollingEnabled = true
                addView(lv)
            }, LinearLayout.LayoutParams(Ui.MATCH, ui.dp(320)))
            logCard.addView(ui.buttonRow(
                ui.button("Refresh", Btn.TEXT, R.drawable.ic_refresh, full = false) { logView?.text = logText() },
                ui.button("Share log", Btn.TEXT, R.drawable.ic_share, full = false) { a.shareText("P3 glasses log", redact(a.glasses.logText())) },
                ui.button("Clear", Btn.TEXT, R.drawable.ic_delete_sweep, full = false) { a.glasses.clearLog(); logView?.text = logText() },
            ))
            col.addView(logCard, 1.coerceAtMost(col.childCount))
        }
        return ui.screen("Advanced", col, back = { a.goBack() })
    }

    private fun render(text: String?) {
        val box = resultsBox ?: return
        val ui = a.ui
        box.removeAllViews()
        (text ?: "Starting…").lines().filter { it.isNotBlank() }.forEach { line ->
            box.addView(ui.text(line, Type.BODY_MEDIUM).apply { gravity = Gravity.START; setPadding(0, ui.dp(2), 0, ui.dp(2)) })
        }
    }

    private fun logText(): String {
        val lines = a.glasses.logLines(Tuning.now[Knob.G2].takeIf { it > 0 } ?: Int.MAX_VALUE)
        return if (lines.isEmpty()) "Nothing yet." else redact(lines.joinToString("\n"))
    }

    private fun voiceTest() {
        if (running) return
        running = true
        val sb = StringBuilder()
        sb.appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, app ${a.appVersion()}")
        fun line(s: String) {
            sb.appendLine(s)
            testText = sb.toString()
            if (visible) render(testText)
        }
        testText = sb.toString()
        a.refresh()
        VoiceTest(a, ::line) { _ ->
            testText = sb.toString()
            running = false
            if (visible) a.refresh()
        }.run()
    }

    override fun onHidden() {
        visible = false
        resultsBox = null
        logView = null
    }

    companion object {
        private val MAC = Regex("(?i)\\b([0-9a-f]{2}:){5}[0-9a-f]{2}\\b")
        private val KEY = Regex("\\b[0-9a-f]{32}\\b")

        /** Hides full Bluetooth addresses and anything shaped like a glasses key. */
        fun redact(text: String): String =
            text.replace(MAC) { XkGlasses.maskAddress(it.value) }.replace(KEY) { KeyFinder.mask(it.value) }

        fun askBatteryExemption(a: MainActivity) {
            val pm = a.getSystemService(PowerManager::class.java)
            if (pm?.isIgnoringBatteryOptimizations(a.packageName) == true) { a.toast("Already allowed."); return }
            runCatching {
                @SuppressLint("BatteryLife")
                val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}"))
                a.startActivity(i)
            }.onFailure {
                runCatching { a.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
    }
}
