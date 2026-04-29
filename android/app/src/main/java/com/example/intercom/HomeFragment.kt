package com.example.intercom

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.example.intercom.databinding.FragmentHomeBinding
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class HomeFragment : Fragment(), SignalingClient.Listener {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    private val broadcastListener: (BroadcastSession.State, Int) -> Unit = { state, connected ->
        if (isAdded) requireActivity().runOnUiThread {
            val b = _binding ?: return@runOnUiThread
            b.broadcastStatus.text = when (state) {
                BroadcastSession.State.ACTIVE ->
                    if (connected == 0) "Connecting…"
                    else "Live to $connected ${if (connected == 1) "device" else "devices"}"
                else -> ""
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        BroadcastSession.init(requireContext())
        renderGreeting()
        renderUsers(SignalingClient.currentUserList)
        renderRecents()
        wireBroadcastButtons()
    }

    private fun wireBroadcastButtons() {
        binding.broadcastButton.setOnTouchListener { v, ev ->
            handlePttTouch(v, ev, emergency = false)
        }
        binding.emergencyButton.setOnTouchListener { v, ev ->
            handlePttTouch(v, ev, emergency = true)
        }
    }

    private fun handlePttTouch(v: View, ev: MotionEvent, emergency: Boolean): Boolean {
        when (ev.action) {
            MotionEvent.ACTION_DOWN -> {
                if (BroadcastSession.state == BroadcastSession.State.ACTIVE) return true
                val peers = SignalingClient.currentUserList.filter { it != SignalingClient.username }
                if (peers.isEmpty()) {
                    Toast.makeText(context, "No devices online", Toast.LENGTH_SHORT).show()
                    return true
                }
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                v.animate().scaleX(1.1f).scaleY(1.1f).setDuration(120).start()
                BroadcastSession.start(peers, emergency)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (BroadcastSession.state == BroadcastSession.State.ACTIVE) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    BroadcastSession.stop()
                }
                v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        SignalingClient.addListener(this)
        BroadcastSession.addListener(broadcastListener)
        renderGreeting()
        renderUsers(SignalingClient.currentUserList)
        renderRecents()
    }

    override fun onPause() {
        super.onPause()
        SignalingClient.removeListener(this)
        BroadcastSession.removeListener(broadcastListener)
        // If the user backgrounds the app mid-broadcast, end it cleanly.
        if (BroadcastSession.state == BroadcastSession.State.ACTIVE) BroadcastSession.stop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // === SignalingClient.Listener ===
    override fun onConnecting() = post { renderGreeting() }
    override fun onRegistered() = post { renderGreeting() }
    override fun onDisconnected() = post { renderGreeting() }
    override fun onError(message: String) = Unit
    override fun onUserList(list: List<String>) = post { renderUsers(list) }
    override fun onMessage(msg: JSONObject) = Unit

    private fun renderGreeting() {
        val name = SignalingClient.username.ifBlank {
            requireContext().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
                .getString(Prefs.KEY_USERNAME, "")?.ifBlank { "there" } ?: "there"
        }
        binding.greetingText.text = "Hello, ${name.replaceFirstChar { it.uppercase() }}"
    }

    private fun renderUsers(list: List<String>) {
        val b = _binding ?: return
        val peers = list.filter { it != SignalingClient.username }
        b.activeDevicesGrid.removeAllViews()
        b.activeEmpty.visibility = if (peers.isEmpty()) View.VISIBLE else View.GONE

        val inflater = layoutInflater
        val gap = dp(10)
        peers.chunked(2).forEachIndexed { rowIndex, chunk ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (rowIndex > 0) topMargin = gap }
            }
            for (i in 0..1) {
                val name = chunk.getOrNull(i)
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                if (i == 1) lp.marginStart = gap
                if (name == null) {
                    row.addView(View(requireContext()), lp)
                } else {
                    val tile = inflater.inflate(R.layout.item_active_device, row, false)
                    tile.findViewById<TextView>(R.id.deviceName).text = displayName(name)
                    tile.findViewById<TextView>(R.id.deviceSubtitle).text =
                        if (looksLikeDoor(name)) "Door station · Online" else "Indoor unit · Online"
                    tile.setOnClickListener {
                        val type = lastUsedCallType()
                        startActivity(Intent(requireContext(), CallActivity::class.java).apply {
                            putExtra(CallActivity.EXTRA_PEER, name)
                            putExtra(CallActivity.EXTRA_IS_CALLER, true)
                            putExtra(CallActivity.EXTRA_CALL_TYPE, type.wireValue)
                        })
                    }
                    row.addView(tile, lp)
                }
            }
            b.activeDevicesGrid.addView(row)
        }
    }

    private fun renderRecents() {
        val b = _binding ?: return
        val recents = CallLog.entries.take(4)
        b.recentList.removeAllViews()
        if (recents.isEmpty()) {
            b.recentList.visibility = View.GONE
            b.recentEmpty.visibility = View.VISIBLE
            return
        }
        b.recentList.visibility = View.VISIBLE
        b.recentEmpty.visibility = View.GONE

        recents.forEachIndexed { i, entry ->
            val view = layoutInflater.inflate(R.layout.item_recent_call, b.recentList, false)
            val isMissed = entry.direction == CallLog.Direction.MISSED
            val name = view.findViewById<TextView>(R.id.recentName)
            name.text = entry.peer
            if (isMissed) name.setTextColor(
                resources.getColor(R.color.warn, requireContext().theme)
            )
            view.findViewById<TextView>(R.id.recentMeta).text = formatRecentMeta(entry)
            view.findViewById<ImageView>(R.id.recentDirIcon).setImageResource(
                when (entry.direction) {
                    CallLog.Direction.OUTGOING -> R.drawable.ic_call_made
                    CallLog.Direction.INCOMING -> R.drawable.ic_call_received
                    CallLog.Direction.MISSED -> R.drawable.ic_call_missed
                }
            )
            view.findViewById<View>(R.id.recentCallButton).setOnClickListener {
                val type = lastUsedCallType()
                startActivity(Intent(requireContext(), CallActivity::class.java).apply {
                    putExtra(CallActivity.EXTRA_PEER, entry.peer)
                    putExtra(CallActivity.EXTRA_IS_CALLER, true)
                    putExtra(CallActivity.EXTRA_CALL_TYPE, type.wireValue)
                })
            }
            // Subtle divider between rows
            if (i < recents.size - 1) {
                val divider = View(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                    ).apply {
                        marginStart = dp(58); marginEnd = dp(14)
                    }
                    setBackgroundColor(
                        resources.getColor(R.color.outline_variant, requireContext().theme)
                    )
                }
                b.recentList.addView(view)
                b.recentList.addView(divider)
            } else {
                b.recentList.addView(view)
            }
        }
    }

    private fun formatRecentMeta(e: CallLog.Entry): String {
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = e.timestampMs }
        val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
                      now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
        val diffDays = (now.timeInMillis - then.timeInMillis) / (24L * 60 * 60 * 1000)
        val day = when {
            sameDay -> "Today"
            diffDays in 0..1 -> "Yesterday"
            else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(e.timestampMs))
        }
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(e.timestampMs))
        return "$day, $time"
    }

    private fun looksLikeDoor(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("door") || n.contains("gate") || n.contains("entry")
    }

    private fun displayName(raw: String): String =
        raw.split('_', '-', ' ')
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    private fun lastUsedCallType(): CallType {
        val raw = requireContext().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            .getString(Prefs.KEY_LAST_CALL_TYPE, null)
        return CallType.fromWire(raw)
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun post(block: () -> Unit) {
        if (isAdded) requireActivity().runOnUiThread(block)
    }
}
