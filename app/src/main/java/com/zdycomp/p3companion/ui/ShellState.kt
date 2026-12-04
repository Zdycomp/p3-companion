package com.zdycomp.p3companion.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/** What the Compose shell shows; MainActivity changes it through [ComposeShell]. */
class ShellState {
    /** MainActivity.TAB_* or SCREEN_*. */
    var index by mutableIntStateOf(0)
    /** Bumped by every show() and refresh(): hosted View screens are built again. */
    var revision by mutableIntStateOf(0)
    /** Bumped when the glasses or the assistant change: the Compose screens draw again (hosted Views don't). */
    var tick by mutableIntStateOf(0)
    var navVisible by mutableStateOf(true)
    /** The tab Settings goes back to. */
    var lastTab by mutableIntStateOf(0)
    /** For the snackbar: the navigation bar's (or the system bar's) height in pixels. */
    @Volatile var bottomPx = 0
}

/** 5.0.0: what the Compose screens keep across a theme change (the activity is recreated then). */
class ShellViewModel : ViewModel() {
    var photoQuestion by mutableStateOf("")
    var captureFirst by mutableStateOf(false)
    var showLog by mutableStateOf(false)
}
