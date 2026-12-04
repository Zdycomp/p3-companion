package com.zdycomp.p3companion

import android.view.View

/**
 * 5.0.0: what draws the app. The Compose shell (`ui.ComposeShell`, Jetpack Compose with Material 3) draws Home,
 * Assistant, Settings, Advanced and the Device check itself and hosts the other screens' Views; MainActivity keeps the
 * logic (glasses, keys, permissions, the back stack) and tells the shell what to show. Without the shell the 4.3.0
 * View UI is drawn as before.
 */
interface UiShell {
    /** The view that holds the whole UI (put under the lock cover and the snackbar). */
    fun install(): View

    /** The screen [index] (MainActivity.TAB_* or SCREEN_*) is on show now, or was rebuilt. */
    fun show(index: Int)

    /** Something the screens show changed. */
    fun refresh()

    /** Live view's full screen hides the navigation bar. */
    fun navVisible(visible: Boolean)

    /** True when the shell handled Back for [index] (Settings goes back to the tab it was opened from). */
    fun onBack(index: Int): Boolean

    /** Where the snackbar sits: the navigation bar's height or the system bar's, in pixels. */
    fun bottomPx(): Int

    companion object {
        /** The Compose shell when the app is built with it (it isn't in the JVM type check). */
        fun create(a: MainActivity): UiShell? = runCatching {
            Class.forName("com.zdycomp.p3companion.ui.ComposeShell").getConstructor(MainActivity::class.java).newInstance(a) as UiShell
        }.getOrNull()
    }
}
