package com.example.intercom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts the IntercomService after device boot, if the user has
 * previously connected (i.e. URL + username are saved in prefs).
 *
 * BOOT_COMPLETED is one of the broadcasts allowed to start a foreground
 * service from the background, so this is permitted.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON") return

        val prefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        val url = prefs.getString(Prefs.KEY_SERVER_URL, null)
        val user = prefs.getString(Prefs.KEY_USERNAME, null)
        val autoStart = prefs.getBoolean(Prefs.KEY_AUTO_START, false)
        if (autoStart && !url.isNullOrBlank() && !user.isNullOrBlank()) {
            IntercomService.start(context, url, user)
        }
    }
}
