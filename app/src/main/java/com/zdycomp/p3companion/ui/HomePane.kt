package com.zdycomp.p3companion.ui

import android.graphics.Bitmap
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.zdycomp.p3companion.MainActivity
import com.zdycomp.p3companion.R
import com.zdycomp.p3companion.Route
import com.zdycomp.p3companion.XkGlasses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 5.0.0 (plan §3.2): Home: the glasses' status with the one button that matters now, then taking a photo, live view
 * and talking. Pairing and the glasses key are Setup (the 4.3.0 Glasses screen, hosted).
 */
@Composable
fun HomePane(a: MainActivity, @Suppress("UNUSED_PARAMETER") tick: Int) {
    val g = a.glasses
    val p = a.prefs
    val connected = g.state == XkGlasses.State.READY || g.state == XkGlasses.State.BUSY
    val needsSetup = p.glassesAddress == null || p.userKey == null
    Column(Modifier.fillMaxSize()) {
        P3TopBar("P3 Companion", actions = {
            IconButton(onClick = { a.show(MainActivity.TAB_SETTINGS) }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
        })
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            item { StatusCard(a, connected) }
            if (needsSetup) item {
                ActionCard(
                    title = if (p.glassesAddress == null) "Set up your glasses" else "Add your glasses key",
                    body = if (p.glassesAddress == null) "Pair the glasses with this phone; it takes a minute."
                    else "The key unlocks photos and live view. Setup finds it for you.",
                    button = "Set up",
                ) { a.show(Route.SETUP) }
            }
            if (connected) item { CaptureCard(a) }
            item { TalkCard(a) }
            g.lastMessage?.takeIf { g.lastError == null }?.let { msg -> item { InfoLine(msg) } }
        }
    }
}

@Composable
private fun StatusCard(a: MainActivity, connected: Boolean) {
    val g = a.glasses
    val p = a.prefs
    val cs = MaterialTheme.colorScheme
    val state = when (g.state) {
        XkGlasses.State.READY -> "Connected"
        XkGlasses.State.BUSY -> "Connected · busy"
        XkGlasses.State.CONNECTING -> "Connecting…"
        else -> if (g.pausedForBackground) "Paused" else "Not connected"
    }
    val battery = g.battery?.takeIf { connected }?.let { " · $it%" + if (g.charging == true) " charging" else "" } ?: ""
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (connected) cs.primaryContainer else cs.surfaceContainerHigh,
            contentColor = if (connected) cs.onPrimaryContainer else cs.onSurface,
        ),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Space.l), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(if (connected) cs.primary else cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_glasses_tab), contentDescription = null,
                    tint = if (connected) cs.onPrimary else cs.onSurfaceVariant)
            }
            Spacer(Modifier.width(Space.l))
            Column(Modifier.weight(1f)) {
                Text(p.glassesName ?: g.deviceName ?: "Your glasses", style = MaterialTheme.typography.titleLarge)
                Text(state + battery, style = MaterialTheme.typography.bodyMedium)
                g.lastError?.takeIf { !connected }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 3)
                }
            }
        }
        Row(Modifier.padding(start = Space.l, end = Space.l, bottom = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            val saved = p.glassesAddress
            when {
                g.state == XkGlasses.State.CONNECTING -> OutlinedButton(onClick = { g.disconnect() }) { Text("Cancel") }
                connected -> TextButton(onClick = { g.disconnect() }) { Text("Disconnect") }
                saved != null -> Button(onClick = { a.withBluetooth { g.connect(saved, p.glassesName) } }) { Text("Connect") }
                else -> Button(onClick = { a.show(Route.SETUP) }) { Text("Pair glasses") }
            }
            if (!connected && g.lastError != null) TextButton(onClick = { a.show(Route.ADVANCED) }) { Text("Details") }
        }
    }
}

@Composable
private fun CaptureCard(a: MainActivity) {
    val g = a.glasses
    val p = a.prefs
    val ready = g.state == XkGlasses.State.READY
    var count by remember { mutableIntStateOf(0) }
    // The self-timer counts down here and takes the photo at 0 (stops if the glasses aren't ready).
    LaunchedEffect(count) {
        if (count <= 0) return@LaunchedEffect
        delay(1_000)
        if (g.state != XkGlasses.State.READY) { count = 0; a.snack("The glasses aren't ready, so the self-timer stopped."); return@LaunchedEffect }
        if (count == 1) { count = 0; g.takePhoto() } else count--
    }
    val last = g.lastPhoto
    val thumb by produceState<Bitmap?>(null, last) {
        value = last?.let { uri ->
            withContext(Dispatchers.IO) { runCatching { a.contentResolver.loadThumbnail(uri, Size(320, 320), null) }.getOrNull() }
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Space.l)) {
            Text("Camera", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Space.m))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .then(if (last != null) Modifier.clickable { a.openMedia(last, "image/jpeg") } else Modifier)
                        .semantics { contentDescription = if (last != null) "Open the last photo" else "No photo yet" },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = thumb
                    if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Icon(painterResource(R.drawable.ic_photo), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(Space.l))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Button(
                        onClick = {
                            when {
                                count > 0 -> { count = 0; a.snack("Self-timer cancelled.") }
                                p.selfTimer > 0 -> count = p.selfTimer
                                else -> g.takePhoto()
                            }
                        },
                        enabled = ready || count > 0,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(painterResource(R.drawable.ic_photo_camera), contentDescription = null)
                        Spacer(Modifier.width(Space.s))
                        Text(if (count > 0) "Cancel ($count)" else if (p.selfTimer > 0) "Photo in ${p.selfTimer} s" else "Take photo")
                    }
                    FilledTonalButton(onClick = { a.showLiveView() }, modifier = Modifier.fillMaxWidth()) {
                        Icon(painterResource(R.drawable.ic_videocam), contentDescription = null)
                        Spacer(Modifier.width(Space.s))
                        Text("Live view")
                    }
                }
            }
        }
    }
}

@Composable
private fun TalkCard(a: MainActivity) {
    val hasKey = a.assistant.hasKey()
    ActionCard(
        title = "Ask about what you see",
        body = if (hasKey) "Tap the glasses or the button and talk. Double tap asks what you're looking at."
        else "Add a free Gemini key to talk to the assistant. Photos and live view work without one.",
        button = if (hasKey) "Talk" else "AI setup",
    ) {
        if (hasKey) { a.show(MainActivity.TAB_ASSISTANT); a.withMic { a.assistant.voiceChat() } } else a.showAiSetup()
    }
}

@Composable
fun ActionCard(title: String, body: String, button: String, onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Space.l)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Space.xs))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(Space.m))
            FilledTonalButton(onClick = onClick) { Text(button) }
        }
    }
}

@Composable
private fun InfoLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Space.s))
}
