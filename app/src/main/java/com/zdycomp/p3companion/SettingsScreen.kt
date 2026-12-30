package com.zdycomp.p3companion

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/**
 * 4.3.0 (plan §4.1): Settings, tightened to 8 groups and 27 rows from [SettingsSpec]; everything else is one level
 * down in Advanced ([AdvancedScreen]). The rows are drawn here from the shared spec, which the 5.0.0 Compose screen
 * draws too. Changes are saved the moment they're made.
 */
class SettingsScreen(private val a: MainActivity) : Screen {
    override val label = "Settings"

    override fun build(): View {
        val ui = a.ui
        val col = ui.page()
        SpecViews.draw(a, col, SettingsSpec.main(a.prefs, SpecViews.env(a)))
        col.addView(ui.text("Not made by or connected to NovaSight, Shenju or LensMoo.", Type.BODY_SMALL, ui.s.onSurfaceVariant).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(16), 0, 0)
        })
        return ui.screen("Settings", col)
    }
}

/** Draws [SettingGroup]s with the app's View toolkit and carries out their changes and actions. */
object SpecViews {

    fun env(a: MainActivity): SettingsSpec.Env {
        val p = a.prefs
        val g = a.glasses
        val glassesLine = when {
            p.glassesAddress == null -> "No glasses set up"
            else -> (p.glassesName ?: "Glasses") + " · " + when (g.state) {
                XkGlasses.State.READY, XkGlasses.State.BUSY -> "connected" + (g.battery?.let { " · $it%" } ?: "")
                XkGlasses.State.CONNECTING -> "connecting"
                else -> "not connected"
            }
        }
        fun mask(k: String?) = k?.let { if (p.hideKeys) "Saved" else AiWire.maskKey(it) }
        val gem = p.aiKey(AiProvider.GEMINI)
        return SettingsSpec.Env(
            glassesLine = glassesLine,
            dynamicAvailable = Themes.dynamicAvailable,
            geminiKeyMasked = mask(gem),
            claudeKeyMasked = mask(p.aiKey(AiProvider.CLAUDE)),
            version = a.appVersion(),
            geminiVoiceBlocked = gem != null && TtsBilling.blocked(TtsBilling.blockedThisRun, p.geminiVoiceRefusedKey, gem),
            modelLine = p.aiModel(p.aiProvider),
            glassesConnected = g.state == XkGlasses.State.READY || g.state == XkGlasses.State.BUSY,
            wakeWord = g.wakeWordState,
        )
    }

    fun draw(a: MainActivity, col: LinearLayout, groups: List<SettingGroup>, onAction: (SettingsSpec.Action) -> Boolean = { false }) {
        val ui = a.ui
        for (group in groups) {
            col.addView(ui.sectionLabel(group.title))
            val g = ui.group()
            for (row in group.rows) g.addView(row(a, row, onAction))
            group.note?.let { n ->
                g.addView(ui.text(n, Type.BODY_SMALL, ui.s.onSurfaceVariant).apply { setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(12)) })
            }
            col.addView(g)
        }
    }

    private fun row(a: MainActivity, row: SettingRow, onAction: (SettingsSpec.Action) -> Boolean): View {
        val ui = a.ui
        return when (row) {
            is SettingRow.Toggle -> ui.switchRow(row.title, row.summary, row.checked, enabled = row.enabled) { on -> change(a, row.id, on.toString()) }
            is SettingRow.Choice -> if (row.segmented) {
                ui.column().apply {
                    setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(8))
                    addView(ui.choiceRow(row.title, row.options.map { it.label }, row.options.indexOfFirst { it.value == row.selected }.coerceAtLeast(0)) { i ->
                        change(a, row.id, row.options[i].value)
                    })
                    row.summary?.let { addView(ui.text(it, Type.BODY_SMALL, ui.s.onSurfaceVariant).apply { setPadding(0, ui.dp(4), 0, 0) }) }
                }
            } else {
                ui.listRow(row.title, row.selectedLabel + (row.summary?.let { " · $it" } ?: ""), null,
                    ui.icon(R.drawable.ic_chevron_right, ui.s.onSurfaceVariant)) {
                    ui.sheet(row.title, row.options.map { o -> SheetItem(o.label, selected = o.value == row.selected) { change(a, row.id, o.value) } })
                }
            }
            is SettingRow.Slider -> ui.column().apply {
                setPadding(0, ui.dp(8), 0, 0)
                val label = ui.text("${row.title}: ${row.summary ?: ""}", Type.BODY_LARGE).apply { setPadding(ui.dp(16), 0, ui.dp(16), 0) }
                addView(label)
                val stepSize = (row.max - row.min) / (row.steps + 1)
                val count = row.steps + 2
                addView(ui.slider(count, Math.round((row.value - row.min) / stepSize),
                    onStep = { i -> label.text = "${row.title}: ${fmt(row.min + i * stepSize)}" }) { i ->
                    change(a, row.id, (row.min + i * stepSize).toString())
                })
            }
            is SettingRow.Link -> ui.listRow(row.title, row.summary, null,
                if (row.danger) null else ui.icon(R.drawable.ic_chevron_right, ui.s.onSurfaceVariant), danger = row.danger) {
                if (!onAction(row.action)) act(a, row.action)
            }
        }
    }

    private fun fmt(v: Float) = String.format(java.util.Locale.US, "%.2gx", v)

    /** One change from a row: guards that need the phone, then the spec, then what the screen must do. */
    fun change(a: MainActivity, id: String, value: String) {
        val p = a.prefs
        if (id == SettingsSpec.LOCK && value != "0" && !AppLock.deviceSecure(a)) {
            a.toast("Set a screen lock on your phone first.")
            a.refresh()
            return
        }
        val effect = SettingsSpec.set(p, id, value)
        if (id == SettingsSpec.LOCK && value != "0") AppLock.markUnlocked()
        if (id == SettingsSpec.LOW_BATTERY && value != "0") a.withNotifications {}
        when (effect) {
            SettingsSpec.Effect.NONE -> {}
            // 4.8.0: only here does the app send C109 (your switch), then it reads the switch back.
            SettingsSpec.Effect.WAKE_WORD -> {
                a.snack("Wake word: telling the glasses…")
                a.glasses.setWakeWord(value == "true") { line -> a.snack(line); a.refresh() }
            }
            SettingsSpec.Effect.REFRESH, SettingsSpec.Effect.VOICE -> a.refresh()
            SettingsSpec.Effect.RECREATE -> a.recreate()
            SettingsSpec.Effect.SECURE_WINDOW -> { a.applySecureWindow(); a.refresh() }
            SettingsSpec.Effect.GESTURES -> { a.gesturesChanged(); a.refresh() }
            SettingsSpec.Effect.KEYS -> {
                HardwareKeys.refresh(a, a.assistant.voiceChatOn, p.mediaKeysAlways)
                HardwareKeys.audioCheck()
                a.refresh()
            }
        }
    }

    /** The Link rows shared by Settings and Advanced. */
    fun act(a: MainActivity, action: SettingsSpec.Action) {
        val ui = a.ui
        val p = a.prefs
        when (action) {
            SettingsSpec.Action.SETUP -> {
                val items = mutableListOf(SheetItem("Set up or connect glasses", R.drawable.ic_bluetooth) { a.show(MainActivity.TAB_HOME) })
                if (p.glassesAddress != null) items += SheetItem("Forget these glasses", R.drawable.ic_delete, p.glassesName, danger = true) {
                    a.confirm("Forget glasses?", "You'll pick them again from your paired devices.", "Forget") {
                        a.glasses.disconnect()
                        p.glassesAddress = null
                        p.glassesName = null
                        a.refresh()
                    }
                }
                ui.sheet("Glasses", items)
            }
            SettingsSpec.Action.GEMINI_KEY, SettingsSpec.Action.CLAUDE_KEY, SettingsSpec.Action.AI_MODEL -> a.showAiSetup()
            SettingsSpec.Action.TEST_KEYS -> AiSetup.testBothKeys(a)
            SettingsSpec.Action.BUTTON_SHEET -> ui.dialog("Photo button", icon = R.drawable.ic_photo_camera,
                message = "The glasses take the photo themselves when you press it, and the app saves it over Bluetooth while connected. " +
                    "It can't be given another action.", confirm = "OK") { true }
            SettingsSpec.Action.ADVANCED -> a.showDiagnostics()
            SettingsSpec.Action.ABOUT -> a.showAbout()
            SettingsSpec.Action.DEVICE_CHECK -> a.showDeviceCheck()
            SettingsSpec.Action.FULL_TEST -> a.showFullTest()
            SettingsSpec.Action.SHARE_LOG -> a.shareText("P3 glasses log", AdvancedScreen.redact(a.glasses.logText()))
            SettingsSpec.Action.BT_FIXES -> ui.sheet("Bluetooth quick fixes", listOf(
                SheetItem("Run in the background", R.drawable.ic_power, "Lets the link stay up with the screen off") { AdvancedScreen.askBatteryExemption(a) },
                SheetItem("Bluetooth settings", R.drawable.ic_bluetooth) {
                    runCatching { a.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                },
                SheetItem("App permissions", R.drawable.ic_lock) {
                    runCatching {
                        a.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.packageName, null)))
                    }
                },
            ))
            SettingsSpec.Action.GEMINI_VOICE_TEST -> AiSetup.previewVoice(a, p.geminiVoice)
            SettingsSpec.Action.GEMINI_VOICE_RETRY -> {
                a.assistant.speech.retryGeminiVoice()
                AiSetup.previewVoice(a, p.geminiVoice)
                a.refresh()
            }
            SettingsSpec.Action.BACKUP -> a.saveSettingsFile()
            SettingsSpec.Action.RESTORE -> a.restoreSettingsFile()
            SettingsSpec.Action.RESET -> a.confirm("Reset settings?", "Every option goes back to its default. Your glasses key, AI keys and saved glasses stay.", "Reset") {
                p.resetToDefaults()
                a.recreate()
            }
            SettingsSpec.Action.TEST_VOICE, SettingsSpec.Action.CONNECTION_LOG, SettingsSpec.Action.FINE_TUNING -> a.showDiagnostics()
        }
    }
}
