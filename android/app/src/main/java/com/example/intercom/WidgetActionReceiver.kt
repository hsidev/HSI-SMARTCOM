package com.example.intercom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Handles taps on the Broadcast / Emergency widget buttons. Routes them
 * through IntercomService (which owns the timer + audio routing) so the
 * action survives even if the receiver process is reaped.
 */
class WidgetActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_BROADCAST = "com.example.intercom.action.WIDGET_BROADCAST"
        const val ACTION_EMERGENCY = "com.example.intercom.action.WIDGET_EMERGENCY"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val emergency = intent.action == ACTION_EMERGENCY

        // Toggle off if a broadcast is already running.
        if (BroadcastSession.state == BroadcastSession.State.ACTIVE) {
            context.startService(
                Intent(context, IntercomService::class.java).apply {
                    action = IntercomService.ACTION_STOP_TIMED_BROADCAST
                }
            )
            return
        }

        if (!SignalingClient.isRegistered) {
            // Not connected → open the app so the user can sign in.
            Toast.makeText(context, "Not connected", Toast.LENGTH_SHORT).show()
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }

        val peers = SignalingClient.currentUserList.filter { it != SignalingClient.username }
        if (peers.isEmpty()) {
            Toast.makeText(context, "No devices online", Toast.LENGTH_SHORT).show()
            return
        }

        context.startService(
            Intent(context, IntercomService::class.java).apply {
                action = IntercomService.ACTION_TIMED_BROADCAST
                putExtra(IntercomService.EXTRA_BROADCAST_EMERGENCY, emergency)
                putExtra(
                    IntercomService.EXTRA_BROADCAST_DURATION_MS,
                    if (emergency) 5_000L else 3_000L
                )
            }
        )
    }
}
