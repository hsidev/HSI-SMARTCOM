package com.example.intercom

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription

/**
 * Sender side of broadcast / push-to-talk. Singleton because both the
 * Home fragment (in-app PTT) and the IntercomService (timed widget
 * broadcasts) need to drive the same audio session.
 */
object BroadcastSession : SignalingClient.Listener {

    enum class State { IDLE, ACTIVE, STOPPED }

    var state: State = State.IDLE
        private set

    var emergency: Boolean = false
        private set

    private val listeners = mutableSetOf<(State, Int) -> Unit>()
    fun addListener(l: (State, Int) -> Unit) { listeners.add(l); l(state, connectedCount()) }
    fun removeListener(l: (State, Int) -> Unit) { listeners.remove(l) }

    private var appContext: Context? = null
    private var factory: PeerConnectionFactory? = null
    private var eglBase: EglBase? = null
    private val pcMap = mutableMapOf<String, PeerConnection>()
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    fun start(peers: List<String>, emergency: Boolean) {
        if (state == State.ACTIVE) return
        if (peers.isEmpty()) return
        val ctx = appContext ?: return
        this.emergency = emergency
        state = State.ACTIVE

        ensureFactory(ctx)
        val f = factory!!

        audioSource = f.createAudioSource(MediaConstraints())
        audioTrack = f.createAudioTrack("bcast0", audioSource).apply { setEnabled(true) }

        SignalingClient.addListener(this)

        peers.forEach { peer ->
            val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy =
                    PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                iceTransportsType = PeerConnection.IceTransportsType.ALL
            }
            val pc = f.createPeerConnection(rtcConfig, makeObserver(peer)) ?: return@forEach
            pc.addTrack(audioTrack, listOf("bcast"))
            pcMap[peer] = pc

            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            }
            pc.createOffer(object : SdpObserverAdapter() {
                override fun onCreateSuccess(sdp: SessionDescription) {
                    pc.setLocalDescription(SdpObserverAdapter(), sdp)
                    SignalingClient.send(JSONObject().apply {
                        put("type", "broadcast-offer")
                        put("to", peer)
                        put("sdp", sdp.description)
                        put("emergency", emergency)
                    })
                }

                override fun onCreateFailure(error: String) {
                    Log.w(TAG, "createOffer failed for $peer: $error")
                }
            }, constraints)
        }
        notifyListeners()
    }

    fun stop() {
        if (state != State.ACTIVE) return
        state = State.STOPPED
        pcMap.keys.forEach { peer ->
            try {
                SignalingClient.send(JSONObject().apply {
                    put("type", "broadcast-end")
                    put("to", peer)
                })
            } catch (_: Exception) {}
        }
        // Snapshot + clear before close() to avoid same recursion bug as
        // IntercomService.stopIncomingBroadcast.
        val snapshot = pcMap.values.toList()
        pcMap.clear()
        snapshot.forEach { try { it.close() } catch (_: Exception) {} }
        try { audioSource?.dispose() } catch (_: Exception) {}
        audioSource = null
        audioTrack = null
        SignalingClient.removeListener(this)
        notifyListeners()
        state = State.IDLE
        emergency = false
        notifyListeners()
    }

    private fun ensureFactory(context: Context) {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        eglBase = EglBase.create()
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(
                DefaultVideoEncoderFactory(eglBase!!.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase!!.eglBaseContext))
            .createPeerConnectionFactory()
    }

    private fun makeObserver(peer: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
            if (s == PeerConnection.IceConnectionState.CONNECTED ||
                s == PeerConnection.IceConnectionState.COMPLETED
            ) notifyListeners()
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
        override fun onAddStream(s: MediaStream?) {}
        override fun onRemoveStream(s: MediaStream?) {}
        override fun onDataChannel(c: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onTrack(t: RtpTransceiver) {}
        override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
    }

    override fun onMessage(msg: JSONObject) {
        when (msg.optString("type")) {
            "broadcast-answer" -> {
                val from = msg.optString("from") ?: return
                val sdp = msg.optString("sdp") ?: return
                pcMap[from]?.setRemoteDescription(
                    SdpObserverAdapter(),
                    SessionDescription(SessionDescription.Type.ANSWER, sdp)
                )
            }
            "broadcast-ice" -> {
                val from = msg.optString("from") ?: return
                val candidate = IceCandidate(
                    msg.optString("sdpMid"),
                    msg.optInt("sdpMLineIndex"),
                    msg.optString("candidate")
                )
                pcMap[from]?.addIceCandidate(candidate)
            }
        }
    }

    private fun connectedCount(): Int = pcMap.values.count {
        val s = it.iceConnectionState()
        s == PeerConnection.IceConnectionState.CONNECTED ||
        s == PeerConnection.IceConnectionState.COMPLETED
    }

    private fun notifyListeners() {
        val snap = ArrayList(listeners)
        val s = state
        val c = connectedCount()
        snap.forEach { it(s, c) }
    }

    private const val TAG = "BroadcastSession"
}
