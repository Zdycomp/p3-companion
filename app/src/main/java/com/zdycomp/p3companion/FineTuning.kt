package com.zdycomp.p3companion

import android.view.View
import android.widget.TextView

/**
 * Settings › Advanced › Fine-tuning. 4.6.0: the 9 rows that change something you notice ([Knob.rows]) in three groups,
 * the line the log will say, Reset, and "Run the Device check with these". Drawn from the [Knob] data, so a Compose
 * screen can draw the same list. Every change is logged ("Tuning: mic beep Off → On") and updates its row in place.
 * 4.5.0's presets and P3T1 share code are gone: with 9 rows they had nothing left to carry.
 */
object FineTuningSpec {
    /** The Advanced row's summary: "Defaults" or "2 changed". */
    fun summary(v: TuningValues): String = if (v.changed.isEmpty()) "Defaults" else "${v.changed.size} changed"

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

    fun build(): View {
        val col = ui.page()
        col.addView(ui.body("A few settings that change what you notice on the glasses. Everything else is set to what " +
            "worked in the Device checks. Changes apply on the next question and go into the connection log.", muted = true, sizeSp = 13f))

        col.addView(ui.sectionLabel("In effect"))
        val eg = ui.group()
        val line = ui.text(Tuning.line(p.tuning), Type.BODY_MEDIUM).apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)) }
        inEffect = line
        eg.addView(line)
        col.addView(eg)

        for (g in TuneGroup.values()) {
            val knobs = Knob.inGroup(g)
            if (knobs.isEmpty()) continue
            val box = ui.group()
            knobs.forEach { k -> box.addView(row(k)) }
            col.addView(ui.sectionLabel(g.title))
            col.addView(box)
        }

        col.addView(ui.sectionLabel("Check and reset"))
        val sg = ui.group()
        sg.addView(ui.listRow("Run the Device check with these", null, null, ui.icon(R.drawable.ic_chevron_right, ui.s.onSurfaceVariant)) { a.showDeviceCheck() })
        sg.addView(ui.listRow("Reset to defaults", "Every row back to its default", null, null, danger = true) {
            a.confirm("Reset Fine-tuning?", "Put all ${Knob.rows.size} rows back to their defaults?", "Reset") {
                p.resetTuning()
                a.glasses.addLog("Tuning: all reset; " + Tuning.line(p.tuning))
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
        inEffect?.text = Tuning.line(p.tuning)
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
}
