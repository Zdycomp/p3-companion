package com.zdycomp.p3companion

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 4.5.0: Settings › Advanced › Fine-tuning (TUNING-SPEC §1): the preset, the line the log will say, seven groups of
 * [Knob] rows (the first open), Reset per group and for all, Share and Paste the P3T1 code, and "Run the Device check
 * with these". Drawn from the [Knob] data, so a Compose screen can draw the same list. Every change is logged
 * ("Tuning: STT budget 6.0 s → 9.0 s"). Changes update their row in place (no rebuild, so the page keeps its scroll).
 */
object FineTuningSpec {
    /** The Advanced row's summary: "Default", "Reliable" or "Custom (from Fast) · 3 changed". */
    fun summary(v: TuningValues, base: Tuning.Preset?): String {
        val p = Tuning.presetOf(v)
        if (p == Tuning.Preset.DEFAULT) return "Default"
        if (p != null) return "${p.label} · ${v.changed.size} changed"
        return (if (base != null && base != Tuning.Preset.DEFAULT) "Custom (from ${base.label})" else "Custom") + " · ${v.changed.size} changed"
    }

    /** One row's "default X" line, or null when it's at its default. */
    fun defaultNote(k: Knob, v: Int): String? = if (v == k.default) null else "default ${k.format(k.default)}"

    /** The log line for one change. */
    fun changeLine(k: Knob, from: Int, to: Int): String = "Tuning: ${k.short} ${k.format(from)} → ${k.format(to)}" +
        if (k.connect) " (applies at the next connect)" else ""
}

class FineTuningView(private val a: MainActivity, private val onBack: () -> Unit) {
    private val ui get() = a.ui
    private val p get() = a.prefs
    private var inEffect: TextView? = null
    private var presetRow: View? = null

    companion object {
        /** Open groups, kept while the app runs. */
        private val open = mutableSetOf(TuneGroup.VOICE)
    }

    fun build(): View {
        val col = ui.page()
        col.addView(ui.body("Every value here is today's default until you move it. Changes apply on the next question " +
            "(rows marked \"next connect\" on the next connection) and go into the connection log.", muted = true, sizeSp = 13f))

        col.addView(ui.sectionLabel("Preset"))
        val pg = ui.group()
        val presets = Tuning.Preset.values().toList()
        val cur = Tuning.presetOf(p.tuning)
        pg.addView(ui.column().apply {
            setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
            addView(ui.choiceRow(null, presets.map { it.label }, cur?.let { presets.indexOf(it) } ?: -1) { i -> pickPreset(presets[i]) })
            if (cur == null) addView(ui.text("Custom" + (p.tunePreset?.takeIf { it != Tuning.Preset.DEFAULT }?.let { " (from ${it.label})" } ?: ""),
                Type.BODY_SMALL, ui.s.onSurfaceVariant))
        }.also { presetRow = it })
        col.addView(pg)

        col.addView(ui.sectionLabel("In effect"))
        val eg = ui.group()
        val line = ui.text(Tuning.line(p.tuning, p.tunePreset), Type.BODY_MEDIUM).apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)) }
        inEffect = line
        eg.addView(line)
        col.addView(eg)

        for (g in TuneGroup.values()) {
            val knobs = Knob.inGroup(g)
            val box = ui.group()
            val body = ui.column()
            val isOpen = g in open
            box.addView(ui.listRow(g.title, "${knobs.size} rows" + knobs.count { p.tuning[it] != it.default }.let { if (it > 0) " · $it changed" else "" },
                null, ui.icon(if (isOpen) R.drawable.ic_expand_less else R.drawable.ic_expand_more, ui.s.onSurfaceVariant)) {
                if (g in open) open -= g else open += g
                body.visibility = if (g in open) View.VISIBLE else View.GONE
            })
            knobs.forEach { k -> body.addView(row(k)) }
            body.addView(ui.listRow("Reset this group", null, null, null, danger = true) {
                a.confirm("Reset ${g.title}?", "Put the ${knobs.size} ${g.title} values back to their defaults?", "Reset") {
                    p.resetTuning(g)
                    a.glasses.addLog("Tuning: ${g.title} reset to defaults; " + Tuning.line(p.tuning, p.tunePreset))
                    a.refresh()
                }
            })
            body.visibility = if (isOpen) View.VISIBLE else View.GONE
            box.addView(body)
            col.addView(ui.sectionLabel(g.title))
            col.addView(box)
        }

        col.addView(ui.sectionLabel("Share and reset"))
        val sg = ui.group()
        sg.addView(ui.listRow("Share tuning", "A short code (P3T1;…) with only the changed rows", null, ui.icon(R.drawable.ic_share, ui.s.onSurfaceVariant)) { share() })
        sg.addView(ui.listRow("Paste tuning", "Apply a code someone sent you; you see what changes first", null, ui.icon(R.drawable.ic_chevron_right, ui.s.onSurfaceVariant)) { paste() })
        sg.addView(ui.listRow("Run the Device check with these", null, null, ui.icon(R.drawable.ic_chevron_right, ui.s.onSurfaceVariant)) { a.showDeviceCheck() })
        sg.addView(ui.listRow("Reset all tuning", "Every row back to the 4.4.1 values", null, null, danger = true) {
            a.confirm("Reset all tuning?", "Put all ${Knob.values().size} values back to their defaults?", "Reset") {
                p.resetTuning(null)
                a.glasses.addLog("Tuning: all reset; " + Tuning.line(p.tuning, p.tunePreset))
                a.refresh()
            }
        })
        col.addView(sg)
        return ui.screen("Fine-tuning", col, back = onBack)
    }

    private fun changed(k: Knob, from: Int, to: Int) {
        if (from == to) return
        p.setTune(k, to)
        a.glasses.addLog(FineTuningSpec.changeLine(k, from, to))
        inEffect?.text = Tuning.line(p.tuning, p.tunePreset)
    }

    private fun row(k: Knob): View {
        val cur = p.tuning[k]
        val col = ui.column().apply { setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(6)) }
        val title = ui.text(k.label + (if (k.connect) " · next connect" else ""), Type.BODY_LARGE)
        col.addView(title)
        if (k.help.isNotEmpty()) col.addView(ui.text(k.help, Type.BODY_SMALL, ui.s.onSurfaceVariant))
        val note = ui.text(FineTuningSpec.defaultNote(k, cur) ?: "", Type.BODY_SMALL, ui.s.primary)
        fun paintNote(v: Int) { val n = FineTuningSpec.defaultNote(k, v); note.text = n ?: ""; note.visibility = if (n == null) View.GONE else View.VISIBLE }
        when {
            k.unit == TuneUnit.SWITCH -> {
                return ui.switchRow(k.label, listOfNotNull(k.help.takeIf { it.isNotEmpty() }, FineTuningSpec.defaultNote(k, cur)).joinToString(" · ").ifEmpty { null },
                    cur != 0) { on -> changed(k, p.tuning[k], if (on) 1 else 0) }
            }
            k.isChoice -> {
                val opts = k.options
                col.addView(ui.choiceRow(null, opts.map { it.second }, opts.indexOfFirst { it.first == cur }) { i ->
                    changed(k, p.tuning[k], opts[i].first); paintNote(opts[i].first)
                })
            }
            else -> {
                val count = (k.max - k.min) / k.step + 1
                val value = ui.text(k.format(cur), Type.TITLE_SMALL, ui.s.primary)
                col.addView(value)
                col.addView(ui.slider(count, (cur - k.min) / k.step, onStep = { i -> value.text = k.format(k.min + i * k.step) }) { i ->
                    val v = k.clamp(k.min + i * k.step)
                    changed(k, p.tuning[k], v); value.text = k.format(v); paintNote(v)
                })
            }
        }
        paintNote(cur)
        col.addView(note)
        return col
    }

    private fun pickPreset(pr: Tuning.Preset) {
        val before = p.tuning
        val after = Tuning.values(pr)
        val diff = Tuning.diff(before, after)
        val go = {
            p.applyTuning(after, pr)
            a.glasses.addLog("Tuning: ${pr.label} preset chosen; " + Tuning.line(p.tuning, pr))
            a.refresh()
        }
        if (diff.isEmpty()) { go(); return }
        a.confirm("Use the ${pr.label} preset?", "${diff.size} row(s) change:\n" + diff.take(12).joinToString("\n") +
            if (diff.size > 12) "\n…and ${diff.size - 12} more" else "", "Use it") { go() }
    }

    private fun share() {
        val code = Tuning.encode(p.tuning, p.tunePreset)
        runCatching {
            (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("P3 tuning", code))
        }
        a.shareText("P3 Companion tuning", code + "\n" + Tuning.line(p.tuning, p.tunePreset))
    }

    private fun paste() {
        val clip = runCatching {
            (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(a)?.toString()
        }.getOrNull()?.takeIf { it.trim().startsWith(Tuning.CODE_PREFIX, ignoreCase = true) }.orEmpty()
        var text = clip
        val field = ui.input(clip, "P3T1;…") { text = it }.apply {
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) { text = s?.toString().orEmpty() }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        ui.dialog("Paste tuning", "Paste a tuning code. You'll see what changes before anything is applied.", view = field,
            confirm = "Next", dismiss = "Cancel") {
            val d = runCatching { Tuning.decode(text) }
            d.exceptionOrNull()?.let { a.toast(it.message ?: "That isn't a tuning code."); return@dialog false }
            val got = d.getOrThrow()
            val diff = Tuning.diff(p.tuning, got.values)
            if (diff.isEmpty()) { a.toast("That code changes nothing."); return@dialog true }
            val extra = listOfNotNull(
                got.clamped.takeIf { it.isNotEmpty() }?.let { "Pulled into range: " + it.joinToString { k -> k.short } },
                got.ignored.takeIf { it.isNotEmpty() }?.let { "Ignored: " + it.joinToString() },
            )
            a.confirm("Apply this tuning?", "${diff.size} row(s):\n" + diff.take(15).joinToString("\n") +
                (if (diff.size > 15) "\n…and ${diff.size - 15} more" else "") + extra.joinToString("") { "\n$it" }, "Apply") {
                p.applyTuning(got.values, got.preset)
                a.glasses.addLog("Tuning: pasted code applied; " + Tuning.line(p.tuning, p.tunePreset))
                a.refresh()
            }
            true
        }
    }
}
