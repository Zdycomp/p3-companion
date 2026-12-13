package com.zdycomp.p3companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 4.5.0 (EXTERNAL-RESEARCH #6): on Android 8 and later a media key goes to the app whose media session played last; when
 * that session is inactive (the app in the background, after voice chat) the key goes to the session's media-button
 * receiver, and with none Android drops it. This is that receiver: it hands the key to [HardwareKeys], and keeps the
 * glasses' link service running when the glasses should stay connected. Fine-tuning › Buttons › "Catch taps while the
 * app is in the background" turns it off.
 */
class MediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MEDIA_BUTTON) return
        val p = Prefs(c)
        if (!Tuning.on(Knob.B7)) return
        // Only while the glasses are the app's and should stay connected (the same rule as the wake receiver).
        if (p.userKey == null || p.glassesAddress == null || p.userStopped || !p.keepConnectedInBackground) return
        GlassesService.start(c)
        HardwareKeys.fromReceiver(c, i)
    }
}
