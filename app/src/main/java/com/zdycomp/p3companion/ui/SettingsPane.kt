package com.zdycomp.p3companion.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zdycomp.p3companion.AdvancedScreen
import com.zdycomp.p3companion.MainActivity
import com.zdycomp.p3companion.SettingGroup
import com.zdycomp.p3companion.SettingRow
import com.zdycomp.p3companion.SettingsSpec
import com.zdycomp.p3companion.SpecViews
import java.util.Locale

/** A top app bar for the Compose screens (the window insets are already applied around the screen). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun P3TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        },
        actions = { actions() },
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

/** 5.0.0 (plan §4.1): Settings, 8 groups and 27 rows from [SettingsSpec.main]. */
@Composable
fun SettingsPane(a: MainActivity, @Suppress("UNUSED_PARAMETER") tick: Int, onBack: () -> Unit) {
    // Built on every draw: a change calls refresh(), which draws again with the new values.
    val groups = SettingsSpec.main(a.prefs, SpecViews.env(a))
    Column(Modifier.fillMaxSize()) {
        P3TopBar("Settings", onBack = onBack)
        SpecList(a, groups, onAction = { false }) {
            item {
                Text(
                    "Not made by or connected to NovaSight, Shenju or LensMoo.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(Space.l),
                )
            }
        }
    }
}

/** 5.0.0 (plan §4.2): Advanced: the last Device check, Test voice, the connection log, then [SettingsSpec.advanced]. */
@Composable
fun AdvancedPane(a: MainActivity, tick: Int) {
    val vm: ShellViewModel = viewModel()
    val adv = a.screenObject(MainActivity.SCREEN_ADVANCED) as AdvancedScreen
    val groups = SettingsSpec.advanced(a.prefs, SpecViews.env(a))
    Column(Modifier.fillMaxSize()) {
        P3TopBar("Advanced", onBack = { a.goBack() })
        SpecList(a, groups, onAction = { action ->
            when (action) {
                SettingsSpec.Action.TEST_VOICE -> { adv.startVoiceTest(); true }
                SettingsSpec.Action.CONNECTION_LOG -> { vm.showLog = !vm.showLog; true }
                else -> false
            }
        }, header = {
            a.prefs.deviceCheckReport?.let { r ->
                item(key = "last_check") {
                    InfoCard("Last Device check", r.lines().firstOrNull { it.contains(" PASS, ") } ?: r.lines().first(),
                        action = "Share report") { a.shareText("P3 Companion device check", AdvancedScreen.redact(r)) }
                }
            }
            val test = adv.testText
            if (adv.running || test != null) item(key = "voice_test") {
                InfoCard(if (adv.running) "Test voice · running" else "Test voice", test ?: "Starting…", mono = true,
                    action = if (!adv.running && test != null) "Share" else null) {
                    a.shareText("P3 Companion voice test", AdvancedScreen.redact(test ?: ""))
                }
            }
            if (vm.showLog) item(key = "log_$tick") {
                val lines = a.glasses.logLines(80)
                InfoCard("Connection log", if (lines.isEmpty()) "Nothing yet." else AdvancedScreen.redact(lines.joinToString("\n")),
                    mono = true, action = "Share log") { a.shareText("P3 glasses log", AdvancedScreen.redact(a.glasses.logText())) }
            }
        })
    }
}

/** A tonal card with a title, selectable text and one optional action. */
@Composable
fun InfoCard(title: String, body: String, mono: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
    ) {
        Column(Modifier.padding(Space.l)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(Space.xs))
            SelectionContainer {
                Text(
                    body,
                    style = if (mono) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = if (mono) Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()) else Modifier,
                )
            }
            if (action != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/**
 * The groups of a [SettingsSpec] list as Material 3 rows inside one rounded card a group. A change goes through
 * [SpecViews.change] (the same guards and effects as the View screen); a link through [onAction] first, then
 * [SpecViews.act].
 */
@Composable
fun SpecList(
    a: MainActivity,
    groups: List<SettingGroup>,
    onAction: (SettingsSpec.Action) -> Boolean,
    header: LazyListScope.() -> Unit = {},
    footer: LazyListScope.() -> Unit = {},
) {
    var choice by remember { mutableStateOf<SettingRow.Choice?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xl)) {
        header()
        groups.forEach { g ->
            item(key = "title_" + g.title) {
                Text(
                    g.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = Space.xxl, end = Space.xxl, top = Space.l, bottom = Space.s),
                )
            }
            item(key = "group_" + g.title) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l),
                ) {
                    g.rows.forEachIndexed { i, row ->
                        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = Space.l), color = MaterialTheme.colorScheme.outlineVariant)
                        SpecRow(a, row, onAction) { choice = it }
                    }
                    g.note?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = Space.l, end = Space.l, bottom = Space.m))
                    }
                }
            }
        }
        footer()
    }
    choice?.let { c ->
        ChoiceDialog(c, onPick = { v -> choice = null; SpecViews.change(a, c.id, v) }, onDismiss = { choice = null })
    }
}

private val clearRow @Composable get() = ListItemDefaults.colors(containerColor = Color.Transparent)

/** A ListItem's supporting text, or none. */
private fun supporting(text: String?): (@Composable () -> Unit)? {
    if (text == null) return null
    val content: @Composable () -> Unit = { Text(text) }
    return content
}

@Composable
private fun SpecRow(a: MainActivity, row: SettingRow, onAction: (SettingsSpec.Action) -> Boolean, openChoice: (SettingRow.Choice) -> Unit) {
    when (row) {
        is SettingRow.Toggle -> ListItem(
            headlineContent = { Text(row.title) },
            supportingContent = supporting(row.summary),
            trailingContent = { Switch(checked = row.checked, onCheckedChange = null, enabled = row.enabled) },
            colors = clearRow,
            modifier = Modifier.toggleable(value = row.checked, enabled = row.enabled, role = Role.Switch) { on ->
                SpecViews.change(a, row.id, on.toString())
            },
        )
        is SettingRow.Choice -> if (row.segmented) {
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
                Text(row.title, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(Space.s))
                Segmented(row.options.map { it.label }, row.options.indexOfFirst { it.value == row.selected }) { i ->
                    SpecViews.change(a, row.id, row.options[i].value)
                }
                row.summary?.let {
                    Spacer(Modifier.height(Space.xs))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else ListItem(
            headlineContent = { Text(row.title) },
            supportingContent = { Text(row.selectedLabel + (row.summary?.let { " · $it" } ?: "")) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
            colors = clearRow,
            modifier = Modifier.clickable { openChoice(row) },
        )
        is SettingRow.Slider -> {
            var value by remember(row.value) { mutableFloatStateOf(row.value) }
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
                Text("${row.title}: " + String.format(Locale.US, "%.2gx", value), style = MaterialTheme.typography.bodyLarge)
                Slider(
                    value = value, onValueChange = { value = it },
                    onValueChangeFinished = { SpecViews.change(a, row.id, value.toString()) },
                    valueRange = row.min..row.max, steps = row.steps,
                )
            }
        }
        is SettingRow.Link -> ListItem(
            headlineContent = { Text(row.title, color = if (row.danger) MaterialTheme.colorScheme.error else Color.Unspecified) },
            supportingContent = supporting(row.summary),
            trailingContent = { if (!row.danger) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
            colors = clearRow,
            modifier = Modifier.clickable { if (!onAction(row.action)) SpecViews.act(a, row.action) },
        )
    }
}

/** A Material 3 segmented button row (one choice). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Segmented(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { i, label ->
            SegmentedButton(
                selected = i == selected,
                onClick = { if (i != selected) onPick(i) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = labels.size),
            ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun ChoiceDialog(row: SettingRow.Choice, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(row.title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(row.options, key = { it.value }) { o ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = o.value == row.selected, role = Role.RadioButton) { onPick(o.value) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = o.value == row.selected, onClick = null)
                        Text(o.label, Modifier.padding(start = Space.l))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
