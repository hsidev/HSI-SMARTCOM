package com.example.intercom

import android.content.Context
import android.util.Log
import org.webrtc.*

/**
 * Encapsulates the WebRTC PeerConnectionFactory, local audio/video capture,
 * and a single PeerConnection for one call.
 *
 * Uses an empty ICE server list — peers connect directly over the LAN
 * via host candidates (their local IPs). No STUN/TURN needed offline.
 */
class WebRTCClient(
    private val context: Context,
    private val eglBase: EglBase,
    private val observer: PeerConnection.Observer
) {

    companion object {
        private const val TAG = "WebRTCClient"
        private const val LOCAL_AUDIO_TRACK_ID = "audio0"
        private const val LOCAL_VIDEO_TRACK_ID = "video0"
        private const val LOCAL_STREAM_ID = "stream0"
    }

    private val factory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null

    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var localVideoSource: VideoSource? = null
    private var localAudioSource: AudioSource? = null

    var localAudioTrack: AudioTrack? = null
        private set
    var localVideoTrack: VideoTrack? = null
        private set

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        val encoderFactory = DefaultVideoEncoderFactory(
            eglBase.eglBaseContext, true, true
        )
        val decoderFactory = DefaultVideoDecoderFactory(eglBase.eglBaseContext)

        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
    }

    fun startLocalMedia(localView: SurfaceViewRenderer, includeVideo: Boolean) {
        // Audio (always)
        localAudioSource = factory.createAudioSource(MediaConstraints())
        localAudioTrack = factory.createAudioTrack(LOCAL_AUDIO_TRACK_ID, localAudioSource)
        localAudioTrack?.setEnabled(true)

        if (!includeVideo) {
            Log.d(TAG, "Audio-only call — skipping camera capture")
            return
        }

        // Video
        videoCapturer = createCameraCapturer()
        if (videoCapturer != null) {
            surfaceTextureHelper = SurfaceTextureHelper.create(
                "CaptureThread", eglBase.eglBaseContext
            )
            localVideoSource = factory.createVideoSource(false)
            videoCapturer?.initialize(
                surfaceTextureHelper, context, localVideoSource!!.capturerObserver
            )
            videoCapturer?.startCapture(640, 480, 30)
            localVideoTrack = factory.createVideoTrack(LOCAL_VIDEO_TRACK_ID, localVideoSource)
            localVideoTrack?.addSink(localView)
        } else {
            Log.w(TAG, "No camera available — falling back to audio-only")
        }
    }

    fun createPeerConnection() {
        // Empty ICE server list = LAN-only via host candidates.
        // For internet calls you'd add STUN/TURN here.
        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy =
                PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            // Allow IPv4/IPv6 host candidates
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }

        peerConnection = factory.createPeerConnection(rtcConfig, observer)

        val streamIds = listOf(LOCAL_STREAM_ID)
        localAudioTrack?.let { peerConnection?.addTrack(it, streamIds) }
        localVideoTrack?.let { peerConnection?.addTrack(it, streamIds) }
    }

    fun createOffer(callback: (SessionDescription) -> Unit) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        peerConnection?.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                peerConnection?.setLocalDescription(SdpObserverAdapter(), sdp)
                callback(sdp)
            }

            override fun onCreateFailure(error: String) {
                Log.e(TAG, "createOffer failed: $error")
            }
        }, constraints)
    }

    fun createAnswer(callback: (SessionDescription) -> Unit) {
        peerConnection?.createAnswer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                peerConnection?.setLocalDescription(SdpObserverAdapter(), sdp)
                callback(sdp)
            }

            override fun onCreateFailure(error: String) {
                Log.e(TAG, "createAnswer failed: $error")
            }
        }, MediaConstraints())
    }

    fun setRemoteDescription(sdp: SessionDescription) {
        peerConnection?.setRemoteDescription(SdpObserverAdapter(), sdp)
    }

    fun addIceCandidate(candidate: IceCandidate) {
        peerConnection?.addIceCandidate(candidate)
    }

    fun setMicEnabled(enabled: Boolean) {
        localAudioTrack?.setEnabled(enabled)
    }

    fun setCameraEnabled(enabled: Boolean) {
        localVideoTrack?.setEnabled(enabled)
    }

    fun release() {
        try { videoCapturer?.stopCapture() } catch (_: Exception) {}
        videoCapturer?.dispose(); videoCapturer = null
        localVideoSource?.dispose(); localVideoSource = null
        localAudioSource?.dispose(); localAudioSource = null
        surfaceTextureHelper?.dispose(); surfaceTextureHelper = null
        peerConnection?.close(); peerConnection = null
        try { factory.dispose() } catch (_: Exception) {}
    }

    private fun createCameraCapturer(): VideoCapturer? {
        val enumerator: CameraEnumerator = if (Camera2Enumerator.isSupported(context)) {
            Camera2Enumerator(context)
        } else {
            Camera1Enumerator(false)
        }
        // Front camera preferred
        for (name in enumerator.deviceNames) {
            if (enumerator.isFrontFacing(name)) {
                enumerator.createCapturer(name, null)?.let { return it }
            }
        }
        for (name in enumerator.deviceNames) {
            enumerator.createCapturer(name, null)?.let { return it }
        }
        return null
    }
}

/** Convenience adapter so we can override only what we need. */
open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String) {}
    override fun onSetFailure(error: String) {}
}
