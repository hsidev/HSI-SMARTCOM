package com.example.intercom

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.example.intercom.databinding.ActivityCallBinding
import org.json.JSONObject
import org.webrtc.*

class CallActivity : AppCompatActivity(), SignalingClient.Listener {

    companion object {
        private const val TAG = "CallActivity"
        const val EXTRA_PEER = "peer"
        const val EXTRA_IS_CALLER = "isCaller"
        const val EXTRA_CALL_TYPE = "callType"
        const val EXTRA_AUTO_ACCEPT = "autoAccept"
    }

    private enum class Phase { RINGING, ACTIVE }

    private lateinit var binding: ActivityCallBinding
    private lateinit var rtc: WebRTCClient
    private lateinit var eglBase: EglBase
    private lateinit var audioManager: AudioManager

    private var peer: String = ""
    private var isCaller: Boolean = false
    private var callType: CallType = CallType.VIDEO
    private var autoAccept: Boolean = false

    private var phase: Phase = Phase.RINGING
    private var ended = false
    private var connectedAtMs: Long = 0L

    private var micEnabled = true
    private var camEnabled = true
    private var speakerEnabled = true

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            val elapsed = (System.currentTimeMillis() - connectedAtMs) / 1000
            binding.timerText.text = formatElapsed(elapsed)
            timerHandler.postDelayed(this, 1000)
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
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }

        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .cancel(IntercomService.NOTIF_INCOMING)

        binding = ActivityCallBinding.inflate(layoutInflater)
        setContentView(binding.root)

        peer = intent.getStringExtra(EXTRA_PEER) ?: ""
        isCaller = intent.getBooleanExtra(EXTRA_IS_CALLER, false)
        autoAccept = intent.getBooleanExtra(EXTRA_AUTO_ACCEPT, false)

        // Determine call type:
        //  - Caller: explicit Intent extra (default video)
        //  - Callee: read from the incoming offer (default video for legacy)
        callType = if (isCaller) {
            CallType.fromWire(intent.getStringExtra(EXTRA_CALL_TYPE))
        } else {
            CallType.fromWire(IntercomService.pendingOffer?.optString("callType"))
        }

        binding.peerName.text = peer
        binding.peerInitial.text = peer.firstOrNull()?.uppercase() ?: "?"
        binding.timerText.text = "00:00"

        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = speakerEnabled

        eglBase = EglBase.create()
        binding.localView.init(eglBase.eglBaseContext, null)
        binding.localView.setMirror(true)
        binding.localView.setZOrderMediaOverlay(true)
        binding.remoteView.init(eglBase.eglBaseContext, null)
        binding.remoteView.setEnableHardwareScaler(true)

        // Hide the PiP up front. For video calls in ACTIVE phase we'll
        // un-hide it; for audio calls and RINGING phase it stays hidden.
        (binding.localView.parent as? View)?.visibility = View.GONE
        if (!callType.includesVideo) {
            binding.cameraButtonContainer.visibility = View.GONE
        }

        SignalingClient.addListener(this)

        // Wire static listeners up front; their behavior is phase-aware.
        binding.minimizeButton.setOnClickListener { finish() }
        binding.hangupButton.setOnClickListener { hangup(remote = false) }
        binding.moreButton.setOnClickListener { /* placeholder */ }
        binding.rejectButton.setOnClickListener { hangup(remote = false) }
        binding.answerButton.setOnClickListener { acceptCall() }
        wireToggleButtons()

        // Decide the starting phase
        val shouldRing = !isCaller && !autoAccept
        if (shouldRing) {
            enterRinging()
        } else {
            enterActive(launchOffer = isCaller)
        }
    }

    private fun enterRinging() {
        phase = Phase.RINGING
        binding.peerSubtitle.text = "Incoming call · ${if (callType.includesVideo) "Video" else "Audio"}"
        binding.timerText.visibility = View.GONE
        binding.bottomControls.visibility = View.GONE
        binding.ringingControls.visibility = View.VISIBLE
        binding.peerOverlay.alpha = 1f
        binding.peerOverlay.visibility = View.VISIBLE
    }

    /**
     * @param launchOffer when true, we're the caller and need to create+send
     * the initial offer. When false, we're the callee answering — we consume
     * the buffered offer, create+send the answer.
     */
    private fun enterActive(launchOffer: Boolean) {
        phase = Phase.ACTIVE

        binding.ringingControls.visibility = View.GONE
        binding.bottomControls.visibility = View.VISIBLE
        binding.timerText.visibility = View.VISIBLE
        binding.peerSubtitle.text = if (launchOffer) "Calling…" else "Connecting…"
        if (autoAccept) {
            binding.autoAnsweredBanner.visibility = View.VISIBLE
            // Fade the banner out after a few seconds
            binding.autoAnsweredBanner.postDelayed({
                binding.autoAnsweredBanner.animate().alpha(0f).setDuration(400).withEndAction {
                    binding.autoAnsweredBanner.visibility = View.GONE
                }.start()
            }, 2500)
        }

        rtc = WebRTCClient(this, eglBase, peerObserver)
        rtc.startLocalMedia(binding.localView, includeVideo = callType.includesVideo)
        rtc.createPeerConnection()

        // Reveal the PiP now that we have a video source (only for video calls)
        if (callType.includesVideo) {
            (binding.localView.parent as? View)?.visibility = View.VISIBLE
        }

        if (launchOffer) {
            rtc.createOffer { sdp ->
                SignalingClient.send(JSONObject().apply {
                    put("type", "offer")
                    put("to", peer)
                    put("callType", callType.wireValue)
                    put("sdp", sdp.description)
                })
            }
        } else {
            IntercomService.pendingOffer?.let { handleSignal(it) }
            IntercomService.pendingOffer = null
        }
    }

    private fun acceptCall() {
        if (phase != Phase.RINGING) return
        enterActive(launchOffer = false)
    }

    private fun wireToggleButtons() {
        binding.muteButton.setOnClickListener {
            if (phase != Phase.ACTIVE) return@setOnClickListener
            micEnabled = !micEnabled
            rtc.setMicEnabled(micEnabled)
            applyToggleVisual(binding.muteButton, active = !micEnabled,
                onIcon = R.drawable.ic_mic, offIcon = R.drawable.ic_mic_off)
            binding.muteLabel.text = if (micEnabled) "Mute" else "Unmute"
        }
        binding.speakerButton.setOnClickListener {
            speakerEnabled = !speakerEnabled
            audioManager.isSpeakerphoneOn = speakerEnabled
            applyToggleVisual(binding.speakerButton, active = speakerEnabled,
                onIcon = R.drawable.ic_volume_up, offIcon = R.drawable.ic_volume_off)
            binding.speakerLabel.text = if (speakerEnabled) "Speaker" else "Earpiece"
        }
        binding.cameraButton.setOnClickListener {
            if (phase != Phase.ACTIVE || !callType.includesVideo) return@setOnClickListener
            camEnabled = !camEnabled
            rtc.setCameraEnabled(camEnabled)
            applyToggleVisual(binding.cameraButton, active = !camEnabled,
                onIcon = R.drawable.ic_videocam, offIcon = R.drawable.ic_videocam_off)
            binding.cameraLabel.text = if (camEnabled) "Video" else "No video"
            binding.localView.visibility = if (camEnabled) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun applyToggleVisual(
        btn: android.widget.ImageButton, active: Boolean, onIcon: Int, offIcon: Int
    ) {
        btn.setBackgroundResource(
            if (active) R.drawable.bg_call_button_square_active
            else R.drawable.bg_call_button_square
        )
        btn.imageTintList = ColorStateList.valueOf(Color.WHITE)
        val iconRes = if (btn.id == R.id.speakerButton) {
            if (active) onIcon else offIcon
        } else {
            if (active) offIcon else onIcon
        }
        btn.setImageResource(iconRes)
    }

    private fun formatElapsed(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s)
               else "%02d:%02d".format(m, s)
    }

    private fun onCallConnected() {
        if (connectedAtMs != 0L) return
        connectedAtMs = System.currentTimeMillis()
        timerHandler.post(timerRunnable)
        // For video calls, fade the centered avatar so the remote video shows
        // through. For audio calls, keep the avatar — there's nothing else to see.
        if (callType.includesVideo) {
            binding.peerOverlay.animate().alpha(0f).setDuration(300).withEndAction {
                binding.peerOverlay.visibility = View.GONE
            }.start()
        } else {
            binding.peerSubtitle.text = "Connected"
        }
    }

    private fun onCallReconnecting() {
        binding.peerSubtitle.text = "Reconnecting…"
    }

    private val peerObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            Log.d(TAG, "ICE state: $state")
            runOnUiThread {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> onCallConnected()
                    PeerConnection.IceConnectionState.DISCONNECTED -> onCallReconnecting()
                    PeerConnection.IceConnectionState.FAILED -> hangup(remote = false)
                    else -> Unit
                }
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}

        override fun onIceCandidate(candidate: IceCandidate) {
            SignalingClient.send(JSONObject().apply {
                put("type", "ice-candidate")
                put("to", peer)
                put("sdpMid", candidate.sdpMid)
                put("sdpMLineIndex", candidate.sdpMLineIndex)
                put("candidate", candidate.sdp)
            })
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}

        override fun onTrack(transceiver: RtpTransceiver) {
            val track = transceiver.receiver?.track()
            if (track is VideoTrack) {
                runOnUiThread { track.addSink(binding.remoteView) }
            }
        }

        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
            val track = receiver?.track()
            if (track is VideoTrack) {
                runOnUiThread { track.addSink(binding.remoteView) }
            }
        }
    }

    // === SignalingClient.Listener ===

    override fun onMessage(msg: JSONObject) {
        runOnUiThread { handleSignal(msg) }
    }

    override fun onDisconnected() {
        runOnUiThread { hangup(remote = true) }
    }

    private fun handleSignal(msg: JSONObject) {
        when (msg.optString("type")) {
            "offer" -> {
                if (phase != Phase.ACTIVE) return  // ignore until accepted
                val sdp = SessionDescription(
                    SessionDescription.Type.OFFER, msg.getString("sdp")
                )
                rtc.setRemoteDescription(sdp)
                rtc.createAnswer { answer ->
                    SignalingClient.send(JSONObject().apply {
                        put("type", "answer")
                        put("to", peer)
                        put("sdp", answer.description)
                    })
                }
            }
            "answer" -> {
                if (phase != Phase.ACTIVE) return
                val sdp = SessionDescription(
                    SessionDescription.Type.ANSWER, msg.getString("sdp")
                )
                rtc.setRemoteDescription(sdp)
            }
            "ice-candidate" -> {
                if (phase != Phase.ACTIVE) return
                val candidate = IceCandidate(
                    msg.getString("sdpMid"),
                    msg.getInt("sdpMLineIndex"),
                    msg.getString("candidate")
                )
                rtc.addIceCandidate(candidate)
            }
            "bye", "reject" -> hangup(remote = true)
        }
    }

    private fun hangup(remote: Boolean) {
        if (ended) return
        ended = true
        timerHandler.removeCallbacks(timerRunnable)
        if (!remote) {
            // If we're the callee in RINGING, we're rejecting the incoming call;
            // otherwise it's a normal hangup.
            val type = if (phase == Phase.RINGING) "reject" else "bye"
            SignalingClient.send(JSONObject().apply {
                put("type", type)
                put("to", peer)
            })
        }
        logCall(remoteEnded = remote)
        finish()
    }

    private fun logCall(remoteEnded: Boolean) {
        val durationSec =
            if (connectedAtMs == 0L) 0L
            else (System.currentTimeMillis() - connectedAtMs) / 1000
        val direction = when {
            // Callee that never answered or never connected
            !isCaller && connectedAtMs == 0L -> CallLog.Direction.MISSED
            isCaller -> CallLog.Direction.OUTGOING
            else -> CallLog.Direction.INCOMING
        }
        CallLog.add(
            CallLog.Entry(
                peer = peer.ifBlank { "Unknown" },
                timestampMs = if (connectedAtMs != 0L) connectedAtMs else System.currentTimeMillis(),
                durationSec = durationSec,
                direction = direction,
            )
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerRunnable)
        SignalingClient.removeListener(this)
        if (::rtc.isInitialized) {
            try { rtc.release() } catch (_: Exception) {}
        }
        try { binding.localView.release() } catch (_: Exception) {}
        try { binding.remoteView.release() } catch (_: Exception) {}
        if (::eglBase.isInitialized) {
            try { eglBase.release() } catch (_: Exception) {}
        }
        if (::audioManager.isInitialized) {
            audioManager.mode = AudioManager.MODE_NORMAL
            audioManager.isSpeakerphoneOn = false
        }
    }
}
