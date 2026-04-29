package com.example.intercom

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * Provides the per-row RemoteViews for the widget's online-devices ListView.
 * The data source is just SignalingClient.currentUserList — fetched fresh
 * on each onDataSetChanged().
 */
class DeviceListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        DeviceListFactory(applicationContext)
}

class DeviceListFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {

    private var peers: List<String> = emptyList()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        peers = SignalingClient.currentUserList.filter { it != SignalingClient.username }
    }

    override fun onDestroy() {}

    override fun getCount(): Int = peers.size

    override fun getViewAt(position: Int): RemoteViews {
        val peer = peers.getOrNull(position) ?: return RemoteViews(
            context.packageName, R.layout.widget_device_item
        )
        val views = RemoteViews(context.packageName, R.layout.widget_device_item)
        views.setTextViewText(R.id.deviceRowName, displayName(peer))
        views.setTextViewText(R.id.deviceRowInitial, peer.firstOrNull()?.uppercase() ?: "?")
        // Each row's tap merges this fillIn intent with the template the
        // provider installed via setPendingIntentTemplate.
        views.setOnClickFillInIntent(
            R.id.deviceRowRoot,
            Intent().putExtra(CallActivity.EXTRA_PEER, peer)
        )
        return views
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 1
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = false

    private fun displayName(raw: String): String =
        raw.split('_', '-', ' ')
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
}
