package com.zdycomp.p3companion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.zdycomp.p3companion.AdvancedScreen
import com.zdycomp.p3companion.DeviceCheck
import com.zdycomp.p3companion.DeviceCheckRun
import com.zdycomp.p3companion.DeviceCheckScreen
import com.zdycomp.p3companion.MainActivity

/**
 * 5.0.0 (plan §0.2): the Device check in Compose: the same run as the View screen ([DeviceCheckScreen.run]), so
 * leaving the app (P1, P16) and Back behave the same.
 */
@Composable
fun DeviceCheckPane(a: MainActivity, @Suppress("UNUSED_PARAMETER") tick: Int) {
    val screen = a.screenObject(MainActivity.SCREEN_DEVICE_CHECK) as DeviceCheckScreen
    val run = screen.run
    Column(Modifier.fillMaxSize()) {
        P3TopBar("Device check", onBack = { if (!screen.onBack()) a.goBack() })
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            when {
                run == null -> {
                    item {
                        val left = DeviceCheck.leftOut(a.prefs.deviceCheckSkips)
                        ActionCard(
                            title = "Prove what works on your glasses",
                            body = "About 15 minutes with the glasses on and connected. Each step is spoken and shown: do what it says, " +
                                "then mark Pass, Fail or Skip. Some steps measure the result and suggest the answer. One report at the end." +
                                if (left.isNotEmpty()) "\n\nLeft out (skipped twice for a missing setup): " + left.joinToString() else "",
                            button = "Start the Device check",
                        ) { screen.start() }
                    }
                    a.prefs.deviceCheckReport?.let { r -> item { Report(a, r) } }
                }
                run.finished -> {
                    item { Done(a, screen, run) }
                    run.report?.let { r -> item { Report(a, r) } }
                }
                else -> item { Step(a, run) }
            }
        }
    }
}

@Composable
private fun Step(a: MainActivity, r: DeviceCheckRun) {
    val s = r.current
    val total = r.steps.size.coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
        LinearProgressIndicator(progress = { r.index.coerceAtLeast(0).toFloat() / total }, modifier = Modifier.fillMaxWidth())
        Text("Step ${r.index + 1} of ${r.steps.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (s == null) { Text("Finishing…"); return@Column }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text("${s.id} · ${s.title}", style = MaterialTheme.typography.titleLarge)
                Text(s.prompt, style = MaterialTheme.typography.bodyLarge)
                Text("Passes when: ${s.passWhen}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val off = s.experiments.filter { !a.prefs.experiment(it) }
                if (off.isNotEmpty()) {
                    Text("Off now: " + off.joinToString { it.label }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
                    FilledTonalButton(onClick = { r.turnOn() }) { Text("Turn on for this check") }
                }
                r.notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                val sug = r.suggested?.verdict
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    if (sug == DeviceCheck.Verdict.FAIL) {
                        OutlinedButton(onClick = { r.mark(DeviceCheck.Verdict.PASS) }) { Text("Pass") }
                        Button(onClick = { r.mark(DeviceCheck.Verdict.FAIL) }) { Text("Fail") }
                    } else {
                        Button(onClick = { r.mark(DeviceCheck.Verdict.PASS) }) { Text("Pass") }
                        OutlinedButton(onClick = { r.mark(DeviceCheck.Verdict.FAIL) }) { Text("Fail") }
                    }
                    TextButton(onClick = { r.mark(DeviceCheck.Verdict.SKIPPED) }) { Text("Skip") }
                }
            }
        }
        TextButton(onClick = { r.stop(); a.refresh() }) { Text("Stop the check") }
        if (r.results.isNotEmpty()) {
            Text("So far", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            r.results.forEach { Text(DeviceCheck.line(it), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Done(a: MainActivity, screen: DeviceCheckScreen, r: DeviceCheckRun) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("Done: " + DeviceCheck.summary(r.results), style = MaterialTheme.typography.titleMedium)
            val fix = DeviceCheck.fixFirst(r.results)
            if (fix.isNotEmpty()) Text("Fix first:\n" + fix.joinToString("\n") { "• $it" }, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(Space.xs))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Button(onClick = { a.shareText("P3 Companion device check", AdvancedScreen.redact(r.report ?: "")) }) { Text("Share report") }
                TextButton(onClick = { screen.reset() }) { Text("Run again") }
            }
        }
    }
}

@Composable
private fun Report(a: MainActivity, text: String) {
    InfoCard("Report", AdvancedScreen.redact(text.lines().take(60).joinToString("\n")), mono = true, action = "Share report") {
        a.shareText("P3 Companion device check", AdvancedScreen.redact(text))
    }
}
