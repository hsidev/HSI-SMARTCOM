package com.example.intercom

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.example.intercom.databinding.FragmentSettingsBinding
import com.google.android.material.button.MaterialButton
import org.json.JSONObject

class SettingsFragment : Fragment(), SignalingClient.Listener {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val prefs: SharedPreferences by lazy {
        requireContext().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
    }
    private var discovery: SignalingDiscovery? = null
    private var discoveredUrl: String? = null
    private var userEditedServer = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.serverInput.setText(prefs.getString(Prefs.KEY_SERVER_URL, ""))
        binding.usernameInput.setText(prefs.getString(Prefs.KEY_USERNAME, ""))

        binding.serverInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) userEditedServer = true
        }
        binding.usernameInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!SignalingClient.isRegistered) {
                    val name = s?.toString().orEmpty()
                    _binding?.profileInitial?.text = name.firstOrNull()?.uppercase() ?: "?"
                    _binding?.profileName?.text =
                        if (name.isBlank()) "Not connected" else name
                }
            }
        })
        binding.discoveryStatus.setOnClickListener {
            discoveredUrl?.let {
                binding.serverInput.setText(it)
                userEditedServer = true
            }
        }
        binding.connectButton.setOnClickListener {
            if (SignalingClient.isRegistered) disconnect() else connect()
        }

        // Auto-answer toggle: off by default, confirms on first enable.
        binding.autoAnswerSwitch.isChecked = prefs.getBoolean(Prefs.KEY_AUTO_ANSWER, false)
        binding.autoAnswerSwitch.setOnCheckedChangeListener(autoAnswerListener)

        // Mute regular broadcasts: simple boolean toggle, no confirmation.
        binding.muteBroadcastsSwitch.isChecked = prefs.getBoolean(Prefs.KEY_MUTE_BROADCASTS, false)
        binding.muteBroadcastsSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Prefs.KEY_MUTE_BROADCASTS, checked).apply()
        }

        applyConnectedState(SignalingClient.isRegistered)
    }

    private val autoAnswerListener = android.widget.CompoundButton.OnCheckedChangeListener { sw, checked ->
        if (!checked) {
            prefs.edit().putBoolean(Prefs.KEY_AUTO_ANSWER, false).apply()
            return@OnCheckedChangeListener
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Enable auto-answer?")
            .setMessage(
                "Incoming calls will be answered automatically. The microphone " +
                "(and camera, for video calls) will engage without confirmation."
            )
            .setPositiveButton("Enable") { _, _ ->
                prefs.edit().putBoolean(Prefs.KEY_AUTO_ANSWER, true).apply()
            }
            .setNegativeButton("Cancel") { _, _ -> rollback(sw) }
            .setOnCancelListener { rollback(sw) }
            .show()
    }

    private fun rollback(sw: android.widget.CompoundButton) {
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = false
        sw.setOnCheckedChangeListener(autoAnswerListener)
    }

    override fun onResume() {
        super.onResume()
        SignalingClient.addListener(this)
        applyConnectedState(SignalingClient.isRegistered)
        if (!SignalingClient.isRegistered) startDiscovery()
    }

    override fun onPause() {
        super.onPause()
        SignalingClient.removeListener(this)
        stopDiscovery()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun startDiscovery() {
        if (discovery != null) return
        binding.discoveryStatus.visibility = View.VISIBLE
        binding.discoveryStatus.text = "Searching for server..."
        discovery = SignalingDiscovery(requireContext().applicationContext).also { d ->
            d.start { url, name ->
                if (!isAdded) return@start
                requireActivity().runOnUiThread {
                    val b = _binding ?: return@runOnUiThread
                    discoveredUrl = url
                    b.discoveryStatus.text = "Found \"$name\" — tap to use ($url)"
                    val current = b.serverInput.text?.toString().orEmpty()
                    if (!userEditedServer && current.isBlank()) {
                        b.serverInput.setText(url)
                    }
                }
            }
        }
    }

    private fun stopDiscovery() {
        discovery?.stop()
        discovery = null
    }

    private fun connect() {
        val serverUrl = binding.serverInput.text?.toString().orEmpty().trim()
            .ifBlank { discoveredUrl ?: "" }
        val username = binding.usernameInput.text?.toString().orEmpty().trim()
        if (serverUrl.isBlank()) {
            Toast.makeText(context, "Enter or detect a server URL", Toast.LENGTH_SHORT).show()
            return
        }
        if (username.isEmpty()) {
            Toast.makeText(context, "Enter a username", Toast.LENGTH_SHORT).show()
            return
        }
        prefs.edit()
            .putString(Prefs.KEY_SERVER_URL, serverUrl)
            .putString(Prefs.KEY_USERNAME, username)
            .putBoolean(Prefs.KEY_AUTO_START, true)
            .apply()
        stopDiscovery()
        binding.discoveryStatus.visibility = View.GONE
        IntercomService.start(requireContext(), serverUrl, username)
        promptBatteryOptimizationIfNeeded()
        promptFullScreenIntentIfNeeded()
    }

    private fun disconnect() {
        prefs.edit().putBoolean(Prefs.KEY_AUTO_START, false).apply()
        IntercomService.stop(requireContext())
        startDiscovery()
    }

    private fun applyConnectedState(connected: Boolean) {
        val b = _binding ?: return
        b.serverField.isEnabled = !connected
        b.usernameField.isEnabled = !connected
        b.serverInput.isEnabled = !connected
        b.usernameInput.isEnabled = !connected
        if (connected) b.discoveryStatus.visibility = View.GONE

        // Profile header
        val name = SignalingClient.username.ifBlank {
            b.usernameInput.text?.toString().orEmpty()
        }
        b.profileInitial.text = name.firstOrNull()?.uppercase() ?: "?"
        if (connected) {
            b.profileName.text = name
            b.profileSubtitle.text = "Connected to ${b.serverInput.text}"
            b.profileStatusPill.visibility = View.VISIBLE
        } else {
            b.profileName.text = if (name.isBlank()) "Not connected" else name
            b.profileSubtitle.text =
                if (name.isBlank()) "Set up your connection below" else "Disconnected"
            b.profileStatusPill.visibility = View.GONE
        }

        // Swap the connect button between filled-primary (Connect) and outlined-warn (Disconnect)
        styleConnectButton(b.connectButton, connected)
    }

    private fun styleConnectButton(btn: MaterialButton, connected: Boolean) {
        val ctx = requireContext()
        if (connected) {
            btn.text = "Disconnect"
            val warn = ContextCompat.getColor(ctx, R.color.warn)
            btn.backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            btn.setTextColor(warn)
            btn.strokeColor = ColorStateList.valueOf(warn)
            btn.strokeWidth = (1.5f * ctx.resources.displayMetrics.density).toInt()
            btn.iconTint = ColorStateList.valueOf(warn)
        } else {
            btn.text = "Connect"
            val primary = ContextCompat.getColor(ctx, R.color.seed)
            btn.backgroundTintList = ColorStateList.valueOf(primary)
            btn.setTextColor(ContextCompat.getColor(ctx, android.R.color.white))
            btn.strokeWidth = 0
        }
    }

    // === SignalingClient.Listener ===
    override fun onConnecting() = post { applyConnectedState(false) }
    override fun onRegistered() = post { applyConnectedState(true) }
    override fun onDisconnected() = post { applyConnectedState(false) }
    override fun onError(message: String) = post {
        if (isAdded) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    override fun onUserList(list: List<String>) = Unit
    override fun onMessage(msg: JSONObject) = Unit

    private fun post(block: () -> Unit) {
        if (isAdded) requireActivity().runOnUiThread(block)
    }

    private fun promptBatteryOptimizationIfNeeded() {
        if (prefs.getBoolean(Prefs.KEY_BATT_OPT_PROMPTED, false)) return
        val ctx = requireContext()
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(ctx.packageName)) return
        prefs.edit().putBoolean(Prefs.KEY_BATT_OPT_PROMPTED, true).apply()
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${ctx.packageName}")
            })
        } catch (_: Exception) {}
    }

    private fun promptFullScreenIntentIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val ctx = requireContext()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.canUseFullScreenIntent()) return
        Toast.makeText(
            ctx,
            "Allow full-screen notifications so calls can ring while locked",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = Uri.parse("package:${ctx.packageName}")
            })
        } catch (_: Exception) {}
    }
}
