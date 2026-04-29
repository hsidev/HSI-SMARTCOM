package com.example.intercom

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.intercom.databinding.ActivityEmergencyBroadcastBinding

/**
 * Full-screen red alert shown while an emergency broadcast is being received.
 * Audio is engaged + plays in the IntercomService — this activity is purely
 * visual. The "Got it" button only dismisses the alert UI; audio keeps
 * playing until the sender stops or the IntercomService receives broadcast-end.
 */
class EmergencyBroadcastActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FROM = "from"
        const val ACTION_DISMISS = "com.example.intercom.action.EMERGENCY_DISMISS"
    }

    private lateinit var binding: ActivityEmergencyBroadcastBinding

    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == ACTION_DISMISS) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
                ?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        binding = ActivityEmergencyBroadcastBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.emergencyFrom.text = intent.getStringExtra(EXTRA_FROM) ?: "Unknown device"
        binding.dismissButton.setOnClickListener { finish() }

        animateRing(binding.alertRing1, 0L)
        animateRing(binding.alertRing2, 1000L)

        val filter = IntentFilter(ACTION_DISMISS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(dismissReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(dismissReceiver, filter)
        }
    }

    private fun animateRing(view: android.view.View, delay: Long) {
        val anim = ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.5f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.5f),
            PropertyValuesHolder.ofFloat("alpha", 0.7f, 0f),
        )
        anim.duration = 2000
        anim.repeatCount = ObjectAnimator.INFINITE
        anim.startDelay = delay
        anim.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(dismissReceiver) } catch (_: Exception) {}
    }
}
