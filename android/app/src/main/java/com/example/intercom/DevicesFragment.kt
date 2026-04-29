package com.example.intercom

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.example.intercom.databinding.FragmentDevicesBinding
import org.json.JSONObject

class DevicesFragment : Fragment(), SignalingClient.Listener {

    private enum class Filter { ALL, DOORS, INDOOR }

    private var _binding: FragmentDevicesBinding? = null
    private val binding get() = _binding!!

    private val users = mutableListOf<String>()
    private lateinit var adapter: DeviceAdapter
    private var filter: Filter = Filter.ALL

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDevicesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = DeviceAdapter(requireContext(), users)
        binding.deviceList.adapter = adapter
        binding.deviceList.setOnItemClickListener { _, _, pos, _ ->
            startCall(users[pos], lastUsedCallType())
        }

        binding.filterAll.setOnClickListener { selectFilter(Filter.ALL) }
        binding.filterDoors.setOnClickListener { selectFilter(Filter.DOORS) }
        binding.filterIndoor.setOnClickListener { selectFilter(Filter.INDOOR) }

        applyFilter()
    }

    override fun onResume() {
        super.onResume()
        SignalingClient.addListener(this)
        applyFilter()
    }

    override fun onPause() {
        super.onPause()
        SignalingClient.removeListener(this)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun selectFilter(target: Filter) {
        filter = target
        val b = _binding ?: return
        val all = listOf(b.filterAll, b.filterDoors, b.filterIndoor)
        val active = when (target) {
            Filter.ALL -> b.filterAll
            Filter.DOORS -> b.filterDoors
            Filter.INDOOR -> b.filterIndoor
        }
        all.forEach {
            val isActive = it === active
            it.setBackgroundResource(if (isActive) R.drawable.bg_segmented_active else 0)
            it.setTextColor(
                resources.getColor(
                    if (isActive) R.color.surface else R.color.on_surface_variant,
                    requireContext().theme
                )
            )
        }
        applyFilter()
    }

    private fun applyFilter() {
        val b = _binding ?: return
        val peers = SignalingClient.currentUserList.filter { it != SignalingClient.username }
        val filtered = when (filter) {
            Filter.ALL -> peers
            Filter.DOORS -> peers.filter { looksLikeDoor(it) }
            Filter.INDOOR -> peers.filter { !looksLikeDoor(it) }
        }
        users.clear()
        users.addAll(filtered)
        adapter.notifyDataSetChanged()
        b.devicesEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        b.deviceList.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE

        val online = peers.size + if (SignalingClient.isRegistered) 1 else 0
        val total = peers.size + if (SignalingClient.isRegistered) 1 else 0
        b.devicesSubtitle.text = "$total paired · $online online"
    }

    private fun looksLikeDoor(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("door") || n.contains("gate") || n.contains("entry")
    }

    private fun startCall(target: String, type: CallType) {
        if (target == SignalingClient.username) return
        requireContext().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            .edit().putString(Prefs.KEY_LAST_CALL_TYPE, type.wireValue).apply()
        startActivity(Intent(requireContext(), CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER, target)
            putExtra(CallActivity.EXTRA_IS_CALLER, true)
            putExtra(CallActivity.EXTRA_CALL_TYPE, type.wireValue)
        })
    }

    private fun lastUsedCallType(): CallType {
        val raw = requireContext().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            .getString(Prefs.KEY_LAST_CALL_TYPE, null)
        return CallType.fromWire(raw)
    }

    private fun displayName(raw: String): String =
        raw.split('_', '-', ' ')
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    // === SignalingClient.Listener ===
    override fun onUserList(list: List<String>) = post { applyFilter() }
    override fun onRegistered() = post { applyFilter() }
    override fun onDisconnected() = post { applyFilter() }
    override fun onMessage(msg: JSONObject) = Unit
    override fun onConnecting() = Unit
    override fun onError(message: String) = Unit

    private fun post(block: () -> Unit) {
        if (isAdded) requireActivity().runOnUiThread(block)
    }

    private inner class DeviceAdapter(context: Context, val items: MutableList<String>) :
        ArrayAdapter<String>(context, 0, items) {
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context)
                .inflate(R.layout.item_directory_device, parent, false)
            val name = items[pos]
            val isDoor = looksLikeDoor(name)
            view.findViewById<TextView>(R.id.dirDeviceName).text = displayName(name)
            view.findViewById<TextView>(R.id.dirDeviceType).text =
                if (isDoor) "Door Station" else "Indoor Unit"
            view.findViewById<View>(R.id.dirAudioButton)
                .setOnClickListener { startCall(name, CallType.AUDIO) }
            view.findViewById<View>(R.id.dirVideoButton)
                .setOnClickListener { startCall(name, CallType.VIDEO) }
            return view
        }
    }
}
