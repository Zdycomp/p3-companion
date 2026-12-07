package com.zdycomp.p3companion

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri

/**
 * 4.3.0: where the app can go. The View screens (4.3.0) and the Compose destinations (5.0.0) both map these.
 * Plain Kotlin, so the routing rules are JVM-tested.
 */
enum class Route(val label: String, val tab: Boolean) {
    HOME("Home", true),
    ASSISTANT("Assistant", true),
    GALLERY("Gallery", true),
    SETTINGS("Settings", false),
    ADVANCED("Advanced", false),
    LIVE("Live view", false),
    SETUP("Setup", false),
    ABOUT("About", false),
    DEVICE_CHECK("Device check", false),
    FULL_TEST("Full glasses test", false);

    companion object {
        /** The bottom navigation, in order. */
        val TABS = values().filter { it.tab }

        /** A spoken or Gemini screen name ("home", "glasses", "assistant"…), or null when it names none. */
        fun byName(name: String?): Route? = when (name?.trim()?.uppercase()) {
            null, "" -> null
            "HOME", "GLASSES", "MAIN" -> HOME
            "ASSISTANT", "AI", "CHAT", "VOICE" -> ASSISTANT
            "GALLERY", "PHOTOS", "PICTURES" -> GALLERY
            "SETTINGS" -> SETTINGS
            "ADVANCED", "DIAGNOSTICS" -> ADVANCED
            "LIVE", "LIVE_VIEW", "LIVE VIEW" -> LIVE
            "SETUP", "SET UP", "PAIR" -> SETUP
            "ABOUT", "WHATS_NEW", "WHAT'S NEW" -> ABOUT
            "DEVICE_CHECK", "DEVICE CHECK", "CHECK" -> DEVICE_CHECK
            else -> null
        }
    }
}

/** A small back stack of [Route]s: tabs replace each other, other routes push. Main thread only. */
class RouteStack(start: Route = Route.HOME) {
    private val stack = ArrayList<Route>().apply { add(start) }

    val current: Route get() = stack.last()
    val size: Int get() = stack.size

    /** The tab the current route belongs to (for the navigation bar). */
    val tab: Route get() = stack.lastOrNull { it.tab } ?: Route.HOME

    fun go(r: Route) {
        if (r == current) return
        if (r.tab) { stack.clear(); stack.add(r); return }
        stack.remove(r)
        stack.add(r)
    }

    /** True when something was popped; false at a tab's root (the system then leaves the app). */
    fun back(): Boolean {
        if (stack.size <= 1) {
            if (current != Route.HOME) { stack[0] = Route.HOME; return true }
            return false
        }
        stack.removeAt(stack.size - 1)
        return true
    }

    fun snapshot(): List<Route> = stack.toList()
}

/**
 * 4.3.0: everything the command and feature runners ([CommandRunner], [FeatureRunner]), the Device check and Test
 * voice need from the screen that hosts them. The View [MainActivity] implements it in 4.3.0; the Compose one in 5.0.0.
 */
interface AppHost {
    val context: Context
    val prefs: Prefs
    val glasses: XkGlasses
    val assistant: Assistant
    val recorder: VoiceRecorder
    val features: FeatureRunner

    /** The route on show. */
    val route: Route

    /** Live view is on screen and showing video. */
    val liveOpen: Boolean get() = route == Route.LIVE

    fun show(route: Route)
    fun goBack()
    /** Something the screens show changed (a setting by voice). */
    fun refresh()
    /** Theme or text settings changed: rebuild the whole UI. */
    fun recreateUi()

    fun snack(message: String)
    fun toast(message: String)

    fun withMic(forRecording: Boolean = false, action: () -> Unit)
    fun withLocation(action: () -> Unit)
    fun withBluetooth(action: () -> Unit)
    fun whenConnected(what: String, then: () -> Unit)

    fun launch(intent: Intent)
    fun openMedia(uri: Uri, mime: String)
    fun requestDelete(uris: List<Uri>, then: () -> Unit)
    /** A Gemini feature was used with no key: the AI setup button, and the prompt spoken once. */
    fun keyNudge(voice: Boolean)
    fun burstPhoto()

    /** Live view's newest picture as a JPEG (null when live view isn't showing video). */
    fun liveFrameJpeg(): ByteArray?
    fun liveFrameBitmap(): Bitmap?
    /** Saves live view's newest picture; false when live view isn't open. */
    fun liveSnapshot(): Boolean
    fun liveSharpSnapshot(): Boolean
    /** Saves the last 30 seconds of live view; false when live view isn't open. */
    fun liveSaveClip(done: (String) -> Unit): Boolean

    /**
     * 4.4.1 (Device check P10): the pictures live view has shown on screen so far and whether live sharpening runs,
     * or null when live view isn't on screen.
     */
    fun liveShown(): Pair<Long, Boolean>? = null
}
