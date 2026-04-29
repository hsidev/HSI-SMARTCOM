package com.example.intercom

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/** Handles the "Reject" action button on the incoming-call notification. */
class IntercomCallReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_REJECT = "com.example.intercom.action.REJECT"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REJECT) return
        val peer = intent.getStringExtra("peer") ?: return

        SignalingClient.send(JSONObject().apply {
            put("type", "reject")
            put("to", peer)
        })
        IntercomService.pendingOffer = null

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(IntercomService.NOTIF_INCOMING)
    }
}
