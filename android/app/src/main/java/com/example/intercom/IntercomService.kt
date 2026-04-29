package com.example.intercom

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SessionDescription

/**
 * Foreground service that owns the SignalingClient connection. Survives
 * activity lifecycle and Doze (when battery optimization is disabled), so
 * incoming calls reach the device even with the screen off.
 *
 * - Persistent low-priority "online" notification while connected.
 * - High-priority full-screen notification with Answer/Reject actions on
 *   incoming offer.
 */
class IntercomService : Service(), SignalingClient.Listener {

    companion object {
        private const val TAG = "IntercomService"

        const val ACTION_START = "com.example.intercom.action.START"
        const val ACTION_STOP  = "com.example.intercom.action.STOP"
        const val ACTION_TIMED_BROADCAST = "com.example.intercom.action.TIMED_BROADCAST"
        const val ACTION_STOP_TIMED_BROADCAST = "com.example.intercom.action.STOP_TIMED_BROADCAST"
        const val EXTRA_URL    = "url"
        const val EXTRA_USER   = "user"
        const val EXTRA_BROADCAST_EMERGENCY = "broadcastEmergency"
        const val EXTRA_BROADCAST_DURATION_MS = "broadcastDurationMs"

        private const val CHANNEL_ONGOING = "intercom_ongoing"
        private const val CHANNEL_INCOMING = "intercom_incoming"
        private const val CHANNEL_BROADCAST = "intercom_broadcast"
        const val NOTIF_ONGOING = 1
        const val NOTIF_INCOMING = 2
        const val NOTIF_BROADCAST = 3

        // Buffer the offer JSON between notification post and CallActivity launch
        @Volatile var pendingOffer: JSONObject? = null

        fun start(ctx: Context, url: String, user: String) {
            val intent = Intent(ctx, IntercomService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_USER, user)
            }
            ctx.startForegroundService(intent)
        }

        fun stop(ctx: Context) {
            val intent = Intent(ctx, IntercomService::class.java).apply { action = ACTION_STOP }
            ctx.startService(intent)
        }
    }

    private var serverUrl: String = ""
    private var username: String = ""
    private var statusText: String = "Starting..."

    // Incoming-broadcast (receiver) state
    private var bcastPc: PeerConnection? = null
    private var bcastFrom: String? = null
    private var bcastIsEmergency: Boolean = false
    private var bcastFactory: PeerConnectionFactory? = null
    private var bcastEgl: EglBase? = null
    private var savedAudioMode: Int = AudioManager.MODE_NORMAL
    private var savedSpeakerOn: Boolean = false
    private var savedCallVolume: Int? = null

    // Timed-broadcast (widget-initiated) state
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val timedStop = Runnable {
        if (BroadcastSession.state == BroadcastSession.State.ACTIVE) BroadcastSession.stop()
    }
    private val broadcastSessionListener: (BroadcastSession.State, Int) -> Unit =
        { _, _ -> IntercomWidgetProvider.refreshAll(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        SignalingClient.addListener(this)
        BroadcastSession.init(this)
        BroadcastSession.addListener(broadcastSessionListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SignalingClient.close()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TIMED_BROADCAST) {
            val emergency = intent.getBooleanExtra(EXTRA_BROADCAST_EMERGENCY, false)
            val durationMs = intent.getLongExtra(EXTRA_BROADCAST_DURATION_MS, 3_000L)
            startTimedBroadcast(emergency, durationMs)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP_TIMED_BROADCAST) {
            stopTimedBroadcast()
            return START_NOT_STICKY
        }

        serverUrl = intent?.getStringExtra(EXTRA_URL).orEmpty()
        username  = intent?.getStringExtra(EXTRA_USER).orEmpty()
        if (serverUrl.isBlank() || username.isBlank()) {
            // Restarted by the system without extras — pull from prefs
            val prefs = getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            if (serverUrl.isBlank()) serverUrl = prefs.getString(Prefs.KEY_SERVER_URL, "").orEmpty()
            if (username.isBlank())  username  = prefs.getString(Prefs.KEY_USERNAME, "").orEmpty()
        }
        if (serverUrl.isBlank() || username.isBlank()) {
            Log.w(TAG, "Missing url/user — stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        statusText = "Connecting to $serverUrl..."
        startForeground(NOTIF_ONGOING, buildOngoingNotification())
        SignalingClient.connect(serverUrl, username)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        SignalingClient.removeListener(this)
        BroadcastSession.removeListener(broadcastSessionListener)
        mainHandler.removeCallbacks(timedStop)
    }

    private fun startTimedBroadcast(emergency: Boolean, durationMs: Long) {
        if (!SignalingClient.isRegistered) return
        val peers = SignalingClient.currentUserList.filter { it != SignalingClient.username }
        if (peers.isEmpty()) return
        BroadcastSession.start(peers, emergency)
        mainHandler.removeCallbacks(timedStop)
        mainHandler.postDelayed(timedStop, durationMs)
    }

    private fun stopTimedBroadcast() {
        mainHandler.removeCallbacks(timedStop)
        if (BroadcastSession.state == BroadcastSession.State.ACTIVE) BroadcastSession.stop()
    }

    // === SignalingClient.Listener ===

    override fun onConnecting() {
        updateOngoing("Connecting to $serverUrl...")
        IntercomWidgetProvider.refreshAll(this)
    }
    override fun onRegistered() {
        updateOngoing("Online as $username")
        IntercomWidgetProvider.refreshAll(this)
    }
    override fun onError(message: String) {
        updateOngoing("Error: $message")
        IntercomWidgetProvider.refreshAll(this)
    }
    override fun onDisconnected() {
        updateOngoing("Reconnecting...")
        IntercomWidgetProvider.refreshAll(this)
    }
    override fun onUserList(list: List<String>) {
        IntercomWidgetProvider.refreshAll(this)
    }

    override fun onMessage(msg: JSONObject) {
        when (msg.optString("type")) {
            "offer" -> {
                val from = msg.optString("from")
                val callType = CallType.fromWire(msg.optString("callType"))
                pendingOffer = msg
                postIncomingNotification(from, callType, autoAnswer = isAutoAnswerEnabled())
            }
            "bye", "reject" -> cancelIncoming()

            "broadcast-offer" -> handleBroadcastOffer(msg)
            "broadcast-ice" -> handleBroadcastIce(msg)
            "broadcast-end" -> stopIncomingBroadcast()
        }
    }

    private fun isMuteBroadcastsEnabled(): Boolean =
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            .getBoolean(Prefs.KEY_MUTE_BROADCASTS, false)

    private fun handleBroadcastOffer(msg: JSONObject) {
        val from = msg.optString("from")
        val sdpStr = msg.optString("sdp")
        val emergency = msg.optBoolean("emergency", false)
        if (from.isBlank() || sdpStr.isBlank()) return
        // Already receiving from someone? Ignore the second one.
        if (bcastPc != null) return
        // Mute toggle gates only non-emergency broadcasts.
        if (!emergency && isMuteBroadcastsEnabled()) return

        bcastFrom = from
        bcastIsEmergency = emergency

        ensureBroadcastFactory()
        val factory = bcastFactory ?: return

        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy =
                PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }
        val pc = factory.createPeerConnection(rtcConfig, broadcastObserver(from)) ?: return
        bcastPc = pc

        engageBroadcastAudio(emergency)

        pc.setRemoteDescription(
            SdpObserverAdapter(),
            SessionDescription(SessionDescription.Type.OFFER, sdpStr)
        )
        pc.createAnswer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                pc.setLocalDescription(SdpObserverAdapter(), sdp)
                SignalingClient.send(JSONObject().apply {
                    put("type", "broadcast-answer")
                    put("to", from)
                    put("sdp", sdp.description)
                })
            }
        }, MediaConstraints())

        if (emergency) {
            startEmergencyVibration()
            launchEmergencyActivity(from)
        } else {
            postBroadcastNotification(from)
        }
    }

    private fun handleBroadcastIce(msg: JSONObject) {
        val pc = bcastPc ?: return
        val candidate = IceCandidate(
            msg.optString("sdpMid"),
            msg.optInt("sdpMLineIndex"),
            msg.optString("candidate")
        )
        pc.addIceCandidate(candidate)
    }

    private fun stopIncomingBroadcast() {
        // Snapshot + null out FIRST. PeerConnection.close() fires
        // onIceConnectionChange(CLOSED) synchronously, which would recurse
        // back into this method without the early-return guard below.
        val pc = bcastPc ?: return
        bcastPc = null
        val wasEmergency = bcastIsEmergency
        bcastIsEmergency = false
        bcastFrom = null

        try { pc.close() } catch (_: Exception) {}

        if (wasEmergency) {
            stopEmergencyVibration()
            // Tell the emergency activity to finish itself
            sendBroadcast(Intent(EmergencyBroadcastActivity.ACTION_DISMISS).apply {
                setPackage(packageName)
            })
        }
        disengageBroadcastAudio()
        cancelBroadcastNotification()
    }

    private fun broadcastObserver(peer: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
            if (s == PeerConnection.IceConnectionState.FAILED ||
                s == PeerConnection.IceConnectionState.CLOSED
            ) stopIncomingBroadcast()
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(c: IceCandidate) {
            SignalingClient.send(JSONObject().apply {
                put("type", "broadcast-ice")
                put("to", peer)
                put("sdpMid", c.sdpMid)
                put("sdpMLineIndex", c.sdpMLineIndex)
                put("candidate", c.sdp)
            })
        }
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
        override fun onAddStream(s: org.webrtc.MediaStream?) {}
        override fun onRemoveStream(s: org.webrtc.MediaStream?) {}
        override fun onDataChannel(c: org.webrtc.DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onTrack(t: org.webrtc.RtpTransceiver) {}
        override fun onAddTrack(r: org.webrtc.RtpReceiver?, s: Array<out org.webrtc.MediaStream>?) {}
    }

    private fun ensureBroadcastFactory() {
        if (bcastFactory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        bcastEgl = EglBase.create()
        bcastFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(
                DefaultVideoEncoderFactory(bcastEgl!!.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(bcastEgl!!.eglBaseContext))
            .createPeerConnectionFactory()
    }

    private fun engageBroadcastAudio(emergency: Boolean) {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        savedAudioMode = am.mode
        savedSpeakerOn = am.isSpeakerphoneOn
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = true
        if (emergency) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            savedCallVolume = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0)
        }
    }

    private fun disengageBroadcastAudio() {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        savedCallVolume?.let {
            try { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, it, 0) } catch (_: Exception) {}
            savedCallVolume = null
        }
        am.isSpeakerphoneOn = savedSpeakerOn
        am.mode = savedAudioMode
    }

    private fun startEmergencyVibration() {
        val vib = getVibrator() ?: return
        val pattern = longArrayOf(0, 600, 250, 600, 250)
        vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
    }

    private fun stopEmergencyVibration() {
        try { getVibrator()?.cancel() } catch (_: Exception) {}
    }

    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun launchEmergencyActivity(from: String) {
        // Attempt direct launch; if the OS blocks it (background-launch
        // restrictions), the notification's full-screen intent below catches it.
        val act = Intent(this, EmergencyBroadcastActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EmergencyBroadcastActivity.EXTRA_FROM, from)
        }
        try { startActivity(act) } catch (_: Exception) {}

        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val pi = PendingIntent.getActivity(
            this, 7, act,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_INCOMING)
            .setContentTitle("Emergency broadcast")
            .setContentText("$from is broadcasting")
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
        nm.notify(NOTIF_BROADCAST, n)
    }

    private fun postBroadcastNotification(from: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val n = NotificationCompat.Builder(this, CHANNEL_BROADCAST)
            .setContentTitle("$from is broadcasting")
            .setContentText("Live audio")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .build()
        nm.notify(NOTIF_BROADCAST, n)
    }

    private fun cancelBroadcastNotification() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_BROADCAST)
    }

    private fun isAutoAnswerEnabled(): Boolean =
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            .getBoolean(Prefs.KEY_AUTO_ANSWER, false)

    private fun postIncomingNotification(from: String, callType: CallType, autoAnswer: Boolean) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        // Tap-to-answer (notification body or Answer action) → autoAccept = true
        val answerIntent = Intent(this, CallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(CallActivity.EXTRA_PEER, from)
            putExtra(CallActivity.EXTRA_IS_CALLER, false)
            putExtra(CallActivity.EXTRA_CALL_TYPE, callType.wireValue)
            putExtra(CallActivity.EXTRA_AUTO_ACCEPT, true)
        }
        val answerPI = PendingIntent.getActivity(
            this, 0, answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Lock-screen full-screen ringer.
        //  - Normal mode: launches RINGING UI (autoAccept=false) so the user
        //    explicitly answers in-app over the lock screen.
        //  - Auto-answer mode: launches straight into ACTIVE (autoAccept=true)
        //    — this is also the path that bypasses Android 12+ background
        //    activity-launch restrictions.
        val ringingIntent = Intent(this, CallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(CallActivity.EXTRA_PEER, from)
            putExtra(CallActivity.EXTRA_IS_CALLER, false)
            putExtra(CallActivity.EXTRA_CALL_TYPE, callType.wireValue)
            putExtra(CallActivity.EXTRA_AUTO_ACCEPT, autoAnswer)
        }
        val ringingPI = PendingIntent.getActivity(
            this, 3, ringingIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val rejectIntent = Intent(this, IntercomCallReceiver::class.java).apply {
            action = IntercomCallReceiver.ACTION_REJECT
            putExtra("peer", from)
        }
        val rejectPI = PendingIntent.getBroadcast(
            this, 1, rejectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val typeLabel = if (callType.includesVideo) "Video call" else "Audio call"
        val n = NotificationCompat.Builder(this, CHANNEL_INCOMING)
            .setContentTitle("Incoming $typeLabel")
            .setContentText("$from is calling")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(true)
            .setFullScreenIntent(ringingPI, true)
            .setContentIntent(answerPI)
            .addAction(android.R.drawable.sym_call_outgoing, "Answer", answerPI)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Reject", rejectPI)
            .build()
        nm.notify(NOTIF_INCOMING, n)
    }

    private fun cancelIncoming() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_INCOMING)
    }

    private fun updateOngoing(text: String) {
        statusText = text
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ONGOING, buildOngoingNotification())
    }

    private fun buildOngoingNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, IntercomService::class.java).apply { action = ACTION_STOP }
        val stopPI = PendingIntent.getService(
            this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Disconnect", stopPI)
            .build()
    }

    private fun createChannels() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        val ongoing = NotificationChannel(
            CHANNEL_ONGOING, "Intercom status", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Persistent connection status" }

        val incoming = NotificationChannel(
            CHANNEL_INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Ringer for incoming intercom calls"
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 1000, 800, 1000)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val broadcast = NotificationChannel(
            CHANNEL_BROADCAST, "Broadcasts", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Live broadcasts received from other devices" }

        nm.createNotificationChannel(ongoing)
        nm.createNotificationChannel(incoming)
        nm.createNotificationChannel(broadcast)
    }
}
