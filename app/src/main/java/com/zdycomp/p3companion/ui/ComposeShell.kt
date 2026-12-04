package com.zdycomp.p3companion.ui

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import com.zdycomp.p3companion.Assistant
import com.zdycomp.p3companion.MainActivity
import com.zdycomp.p3companion.R
import com.zdycomp.p3companion.Themes
import com.zdycomp.p3companion.UiShell
import com.zdycomp.p3companion.XkGlasses

/**
 * 5.0.0: the Compose shell (plan §3): Material 3, three tabs (Home, Assistant, Gallery) in a NavigationBar, Settings
 * from the top bar, and MainActivity's back stack. Home, Assistant, Settings, Advanced and the Device check are
 * Compose; Gallery, Live view (its TextureView), Setup, About and the full glasses test host their 4.3.0 Views.
 * Created by reflection from [UiShell.create], so the JVM type check never needs Compose.
 */
class ComposeShell(private val a: MainActivity) : UiShell {
    private val st = ShellState()

    override fun install(): View = ComposeView(a).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent { P3App(a, st) }
    }

    override fun show(index: Int) {
        st.index = index
        if (index in TABS) st.lastTab = index
        st.revision++
    }

    override fun refresh() { st.revision++ }

    override fun navVisible(visible: Boolean) { st.navVisible = visible }

    override fun onBack(index: Int): Boolean =
        if (index == MainActivity.TAB_SETTINGS) { a.show(st.lastTab); true } else false

    override fun bottomPx(): Int = st.bottomPx

    companion object {
        val TABS = listOf(MainActivity.TAB_HOME, MainActivity.TAB_ASSISTANT, MainActivity.TAB_GALLERY)
    }
}

private data class Tab(val index: Int, val label: String, val icon: Int)

private val TAB_ITEMS = listOf(
    Tab(MainActivity.TAB_HOME, "Home", R.drawable.ic_glasses_tab),
    Tab(MainActivity.TAB_ASSISTANT, "Assistant", R.drawable.ic_auto_awesome),
    Tab(MainActivity.TAB_GALLERY, "Gallery", R.drawable.ic_photo_library),
)

@Composable
fun P3App(a: MainActivity, st: ShellState) {
    val rev = st.revision
    val tick = st.tick
    val index = st.index
    val prefs = a.prefs
    val dark = Themes.isDark(a, prefs.theme)
    val fallback = remember(rev) { Themes.scheme(a, prefs) }

    // The glasses and the assistant change many times a second at most: the Compose screens draw again, nothing more.
    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val gl = XkGlasses.Listener { main.post { st.tick++ } }
        val al = Assistant.Listener { main.post { st.tick++ } }
        a.glasses.addListener(gl)
        a.assistant.addListener(al)
        onDispose {
            a.glasses.removeListener(gl)
            a.assistant.removeListener(al)
        }
    }

    P3Theme(dark = dark, dynamic = prefs.dynamicColor, pureBlack = prefs.amoled, fallback = fallback) {
        val showBar = st.navVisible && index in ComposeShell.TABS
        val density = LocalDensity.current
        val navInset = WindowInsets.navigationBars.getBottom(density)
        SideEffect { if (!showBar) st.bottomPx = navInset }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            bottomBar = {
                if (showBar) {
                    NavigationBar(Modifier.onGloballyPositioned { st.bottomPx = it.size.height }) {
                        TAB_ITEMS.forEach { t ->
                            NavigationBarItem(
                                selected = index == t.index,
                                onClick = { if (index != t.index) a.show(t.index) },
                                icon = { Icon(painterResource(t.icon), contentDescription = null) },
                                label = { Text(t.label) },
                            )
                        }
                    }
                }
            },
        ) { pad ->
            Box(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding()) {
                when (index) {
                    MainActivity.TAB_HOME -> HomePane(a, tick)
                    MainActivity.TAB_ASSISTANT -> AssistantPane(a, tick, rev)
                    MainActivity.TAB_SETTINGS -> SettingsPane(a, tick) { a.show(st.lastTab) }
                    MainActivity.SCREEN_ADVANCED -> AdvancedPane(a, tick)
                    MainActivity.SCREEN_DEVICE_CHECK -> DeviceCheckPane(a, tick)
                    else -> HostedScreen(a, index, rev)
                }
            }
        }
    }
}

/** A 4.3.0 View screen inside Compose (Gallery, Live view with its TextureView, Setup, About, the full test). */
@Composable
private fun HostedScreen(a: MainActivity, index: Int, rev: Int) {
    key(index, rev) {
        AndroidView(factory = { a.buildScreen(index) }, modifier = Modifier.fillMaxSize())
    }
}
