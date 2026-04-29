package com.example.intercom

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.RemoteViews

class IntercomWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { render(context, appWidgetManager, it) }
    }

    companion object {
        /** Repaint every installed instance — call from IntercomService when state changes. */
        fun refreshAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(
                ComponentName(context, IntercomWidgetProvider::class.java)
            )
            ids.forEach {
                render(context, mgr, it)
                mgr.notifyAppWidgetViewDataChanged(it, R.id.widgetDeviceList)
            }
        }

        private fun render(context: Context, mgr: AppWidgetManager, id: Int) {
            try {
                renderInternal(context, mgr, id)
            } catch (t: Throwable) {
                Log.e("IntercomWidget", "render failed", t)
            }
        }

        private fun renderInternal(context: Context, mgr: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_intercom)

            val isBroadcasting = BroadcastSession.state == BroadcastSession.State.ACTIVE
            val isEmergency = BroadcastSession.emergency
            val registered = SignalingClient.isRegistered
            val peerCount = SignalingClient.currentUserList
                .count { it != SignalingClient.username }

            // Status pill
            val (statusText, dotRes) = when {
                isBroadcasting && isEmergency -> "EMERGENCY LIVE" to R.drawable.dot_online
                isBroadcasting -> "BROADCASTING" to R.drawable.dot_online
                registered -> {
                    val label = if (peerCount == 1) "1 peer" else "$peerCount peers"
                    "ONLINE · $label" to R.drawable.dot_online
                }
                else -> "OFFLINE" to R.drawable.dot_offline
            }
            views.setTextViewText(R.id.widgetStatusText, statusText)
            views.setImageViewResource(R.id.widgetStatusDot, dotRes)

            views.setTextViewText(
                R.id.widgetBroadcastLabel,
                if (isBroadcasting && !isEmergency) "● Live" else "Broadcast"
            )
            views.setTextViewText(
                R.id.widgetEmergencyLabel,
                if (isBroadcasting && isEmergency) "● Live" else "Emergency"
            )

            // Tapping the header opens the app
            val openPI = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                immutableFlags()
            )
            views.setOnClickPendingIntent(R.id.widgetHeader, openPI)

            // Broadcast / Emergency buttons fire timed broadcasts via the receiver
            val broadcastPI = PendingIntent.getBroadcast(
                context, 1,
                Intent(context, WidgetActionReceiver::class.java).apply {
                    action = WidgetActionReceiver.ACTION_BROADCAST
                },
                immutableFlags()
            )
            views.setOnClickPendingIntent(R.id.widgetBroadcastButton, broadcastPI)

            val emergencyPI = PendingIntent.getBroadcast(
                context, 2,
                Intent(context, WidgetActionReceiver::class.java).apply {
                    action = WidgetActionReceiver.ACTION_EMERGENCY
                },
                immutableFlags()
            )
            views.setOnClickPendingIntent(R.id.widgetEmergencyButton, emergencyPI)

            // Devices list adapter — DeviceListService produces the per-row views.
            // Data uri must be unique per widget id so the list refreshes.
            val listIntent = Intent(context, DeviceListService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            views.setRemoteAdapter(R.id.widgetDeviceList, listIntent)
            views.setEmptyView(R.id.widgetDeviceList, R.id.widgetDeviceListEmpty)

            // Template PendingIntent — each row's fillIn intent merges in to call
            // the specific peer. Mutable because the row supplies the EXTRA_PEER.
            val callTemplate = Intent(context, CallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(CallActivity.EXTRA_IS_CALLER, true)
                putExtra(CallActivity.EXTRA_CALL_TYPE, lastCallType(context).wireValue)
            }
            val callTemplatePI = PendingIntent.getActivity(
                context, 3, callTemplate, mutableFlags()
            )
            views.setPendingIntentTemplate(R.id.widgetDeviceList, callTemplatePI)

            mgr.updateAppWidget(id, views)
        }

        private fun lastCallType(context: Context): CallType {
            val raw = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
                .getString(Prefs.KEY_LAST_CALL_TYPE, null)
            return CallType.fromWire(raw)
        }

        private fun immutableFlags(): Int =
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun mutableFlags(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
    }
}
