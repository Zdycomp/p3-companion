package com.zdycomp.p3companion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.util.Size
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zdycomp.p3companion.AiSetup
import com.zdycomp.p3companion.AiWire
import com.zdycomp.p3companion.Assistant
import com.zdycomp.p3companion.AssistantScreen
import com.zdycomp.p3companion.MainActivity
import com.zdycomp.p3companion.R
import com.zdycomp.p3companion.XkGlasses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 5.0.0 (plan §3.2): the Assistant: Talk (one big mic button, hands-free voice chat), Translate and Photo, with the
 * conversation underneath, newest first. With no AI key, the AI setup card (its 4.3.0 View) comes first.
 */
@Composable
fun AssistantPane(a: MainActivity, @Suppress("UNUSED_PARAMETER") tick: Int, rev: Int) {
    val asst = a.assistant
    val p = a.prefs
    val old = a.screenObject(MainActivity.TAB_ASSISTANT) as AssistantScreen
    val section = old.section
    val setup = !asst.hasKey() || old.showSetup
    Column(Modifier.fillMaxSize()) {
        P3TopBar("Assistant", actions = {
            TextButton(onClick = { old.showSetup = !old.showSetup; a.refresh() }) { Text(if (old.showSetup) "Done" else "AI setup") }
            IconButton(onClick = { a.show(MainActivity.TAB_SETTINGS) }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
        })
        val lines = if (section == AssistantScreen.SECTION_TRANSLATE) asst.translations.toList() else asst.chat.toList()
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            if (setup) item(key = "setup") {
                key(rev) {
                    AndroidView(factory = { AiSetup.card(a) }, modifier = Modifier.fillMaxWidth())
                }
            } else item(key = "provider") {
                Text("${p.aiProvider.label} · ${p.aiModel(p.aiProvider)} · answers in ${p.replyLanguage}",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(key = "sections") {
                Segmented(listOf("Talk", "Translate", "Photo"), section) { i -> old.section = i; a.refresh() }
            }
            item(key = "controls") {
                when (section) {
                    AssistantScreen.SECTION_PHOTO -> PhotoAsk(a)
                    AssistantScreen.SECTION_TRANSLATE -> VoiceControls(a, Assistant.Mode.TRANSLATE)
                    else -> VoiceControls(a, Assistant.Mode.CHAT)
                }
            }
            if (lines.isEmpty()) item(key = "empty") {
                Text(
                    if (section == AssistantScreen.SECTION_TRANSLATE) "Translations show up here." else "Your conversation shows up here.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(Space.l),
                )
            } else {
                val shown = lines.asReversed().take(30)
                shown.forEachIndexed { i, line ->
                    item(key = "line_${lines.size - i}") { Bubble(a, line, section == AssistantScreen.SECTION_TRANSLATE) }
                }
            }
        }
    }
}

@Composable
private fun VoiceControls(a: MainActivity, mode: Assistant.Mode) {
    val asst = a.assistant
    val p = a.prefs
    val cs = MaterialTheme.colorScheme
    val mine = asst.mode == mode
    val idle = asst.phase == Assistant.Phase.IDLE || !mine
    val hold = p.holdToTalk
    val listening = mine && asst.phase == Assistant.Phase.LISTENING
    val status = when {
        asst.phase == Assistant.Phase.IDLE -> if (mode == Assistant.Mode.CHAT) (if (hold) "Hold to talk" else "Tap to talk")
            else (if (hold) "Hold and speak ${p.translateFrom}" else "Tap and speak ${p.translateFrom}")
        !mine -> "Tap to stop"
        listening -> if (hold) "Listening… let go when you're done" else "Listening… tap when you're done"
        asst.phase == Assistant.Phase.THINKING -> "Thinking… tap to cancel"
        else -> "Speaking… tap to stop"
    }
    var level by remember { mutableFloatStateOf(0f) }
    DisposableEffect(listening) {
        if (listening) asst.levelListener = { db -> level = ((db + 60.0) / 60.0).toFloat().coerceIn(0f, 1f) }
        onDispose { if (listening) asst.levelListener = null }
    }
    fun start(holding: Boolean) = a.withMic { if (mode == Assistant.Mode.CHAT) asst.voiceChat(hold = holding) else asst.translate(hold = holding) }
    fun tap() {
        if (asst.phase != Assistant.Phase.IDLE) { if (asst.mode == mode) asst.tapWhileBusy() else asst.stop(); return }
        start(false)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(88.dp).clip(CircleShape).background(if (idle) cs.primary else cs.error)
                .semantics {
                    role = Role.Button
                    contentDescription = status
                    onClick(label = status) { tap(); true }
                }
                .pointerInput(hold, idle, mode) {
                    detectTapGestures(
                        onPress = {
                            if (hold && idle) {
                                start(true)
                                tryAwaitRelease()
                                asst.releaseHold()
                            }
                        },
                        onTap = { if (!(hold && idle)) tap() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(if (idle) R.drawable.ic_mic else R.drawable.ic_stop), contentDescription = null,
                tint = if (idle) cs.onPrimary else cs.onError, modifier = Modifier.size(36.dp))
        }
        Spacer(Modifier.height(Space.s))
        Text(status, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        if (listening) {
            Spacer(Modifier.height(Space.s))
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth(0.6f))
            Text(asst.partial ?: "Go ahead, I'm listening…", style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic),
                color = cs.onSurfaceVariant, modifier = Modifier.padding(top = Space.m))
        }
        val mic = asst.micInUse
        if (mine && asst.phase != Assistant.Phase.IDLE && mic != null) {
            Text("Mic: the $mic" + if (asst.throughGlasses) " · through the glasses" else "", style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant)
        }
        if (mode == Assistant.Mode.CHAT) {
            Spacer(Modifier.height(Space.s))
            val on = asst.voiceChatOn
            OutlinedButton(onClick = { if (on) asst.endVoiceChat("you ended it") else a.withMic { asst.startVoiceChat() } }) {
                Text(if (on) "End hands-free voice chat" else "Hands-free voice chat")
            }
            asst.voiceChatStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.primary) }
        }
        asst.lastVoiceError?.let {
            Text("Last problem: $it", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = Space.s))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoAsk(a: MainActivity) {
    val vm: ShellViewModel = viewModel()
    val asst = a.assistant
    val g = a.glasses
    val uri = asst.photoUri
    val ready = g.state == XkGlasses.State.READY
    val thumb by produceState<Bitmap?>(null, uri) {
        value = uri?.let { u -> withContext(Dispatchers.IO) { runCatching { a.contentResolver.loadThumbnail(u, Size(640, 640), null) }.getOrNull() } }
    }
    fun ask(q: String) {
        val text = q.trim()
        if (text.isEmpty()) { a.toast("Type a question or tap one of the quick questions."); return }
        if (vm.captureFirst) asst.captureAndAsk(text)
        else {
            val u = asst.photoUri ?: run { a.toast("Choose a photo first."); return }
            asst.askPhoto(u, text)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            ListItem(
                headlineContent = { Text("Take a new photo first") },
                supportingContent = { Text(if (ready) "Each question takes a photo with the glasses, then asks about it." else "Connect the glasses to use this.") },
                trailingContent = { Switch(checked = vm.captureFirst, onCheckedChange = { vm.captureFirst = it }, enabled = ready) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            if (!vm.captureFirst) {
                val bmp = thumb
                if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = "Chosen photo", contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(16.dp)))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    OutlinedButton(onClick = { a.pickPhotoForAssistant() }) { Text("Choose a photo") }
                    val last = g.lastPhoto
                    if (last != null && last != uri) OutlinedButton(onClick = { asst.photoUri = last; a.refresh() }) { Text("Last photo") }
                }
            }
            OutlinedTextField(
                value = vm.photoQuestion, onValueChange = { vm.photoQuestion = it },
                label = { Text("Your question") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { ask(vm.photoQuestion) }, modifier = Modifier.fillMaxWidth()) { Text("Ask") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                a.prefs.photoPresets.forEach { (label, template) ->
                    AssistChip(onClick = { ask(AiWire.fillLanguage(template, a.prefs.replyLanguage)) }, label = { Text(label) })
                }
            }
        }
    }
}

@Composable
private fun Bubble(a: MainActivity, line: Assistant.Line, translate: Boolean) {
    val cs = MaterialTheme.colorScheme
    when (line.who) {
        Assistant.Who.NOTE -> { Text(line.text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l)); return }
        Assistant.Who.ERROR -> { Text(line.text, style = MaterialTheme.typography.bodyMedium, color = cs.error,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l)); return }
        else -> {}
    }
    val you = line.who == Assistant.Who.YOU
    val p = a.prefs
    val who = when {
        translate -> if (you) p.translateFrom else p.translateTo
        you -> "You"
        else -> "Assistant"
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (you) Alignment.End else Alignment.Start) {
        Text(who, style = MaterialTheme.typography.labelMedium, color = if (you) cs.onSurfaceVariant else cs.primary,
            modifier = Modifier.padding(horizontal = Space.m))
        Surface(
            color = if (you) cs.primaryContainer else cs.surfaceContainerHigh,
            contentColor = if (you) cs.onPrimaryContainer else cs.onSurface,
            shape = if (you) RoundedCornerShape(20.dp, 20.dp, 4.dp, 20.dp) else RoundedCornerShape(20.dp, 20.dp, 20.dp, 4.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            SelectionContainer {
                Text(line.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
            }
        }
        if (!you) Row {
            IconButton(onClick = {
                a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Answer", line.text))
                a.toast("Copied.")
            }) { Icon(painterResource(R.drawable.ic_copy), contentDescription = "Copy answer") }
            IconButton(onClick = { a.assistant.readAloud(line.text) }) { Icon(painterResource(R.drawable.ic_volume_up), contentDescription = "Read aloud") }
        }
    }
}
