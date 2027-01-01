package com.eternal.remote.controller

import android.content.Context
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.SurfaceViewRenderer
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SessionDescription
import org.webrtc.PeerConnection.IceServer

/**
 * Consent-driven WebRTC audio/video peer. Camera capture is initialized only
 * when the host explicitly creates a video-enabled call after runtime permission.
 * A TURN server is required for reliable connectivity across restrictive networks.
 */
class CallEngine(context: Context, private val onIce: (IceCandidate) -> Unit,
                 private val onState: (String) -> Unit,
                 iceServers: List<IceServer>,
                 private val videoEnabled: Boolean = false) {
    private val factory: PeerConnectionFactory
    private val peer: PeerConnection
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private var eglBase: EglBase? = null
    private var cameraCapturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    @Volatile private var remoteVideoTrack: VideoTrack? = null
    @Volatile private var remoteRenderer: SurfaceViewRenderer? = null
    @Volatile private var closed = false
    private var remoteDescriptionReady = false
    private val pendingRemoteIce = mutableListOf<IceCandidate>()

    companion object {
        @Volatile private var factoryInitialized = false

        @Synchronized
        private fun initializeFactory(context: Context) {
            if (factoryInitialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .createInitializationOptions()
            )
            factoryInitialized = true
        }
    }

    init {
        initializeFactory(context.applicationContext)
        eglBase = if (videoEnabled) EglBase.create() else null
        val encoderFactory = eglBase?.let { DefaultVideoEncoderFactory(it.eglBaseContext, true, true) }
        val decoderFactory = eglBase?.let { DefaultVideoDecoderFactory(it.eglBaseContext) }
        val factoryBuilder = PeerConnectionFactory.builder()
        if (encoderFactory != null && decoderFactory != null) {
            factoryBuilder.setVideoEncoderFactory(encoderFactory)
            factoryBuilder.setVideoDecoderFactory(decoderFactory)
        }
        factory = factoryBuilder.createPeerConnectionFactory()
        require(iceServers.any { server -> server.urls.any { it.startsWith("turn:") || it.startsWith("turns:") } }) {
            "TURN relay configuration is required"
        }
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                onState(state.name)
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidate(candidate: IceCandidate) { onIce(candidate) }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: org.webrtc.MediaStream) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {
                val track = receiver.track()
                if (track is VideoTrack) {
                    remoteVideoTrack = track
                    remoteRenderer?.let { renderer -> track.addSink(renderer) }
                    onState("Remote video track received")
                }
            }
        }) ?: error("Unable to create WebRTC peer connection")
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("awy-audio", audioSource)
        peer.addTrack(audioTrack)
        if (videoEnabled) startCamera(context.applicationContext)
    }

    private fun startCamera(context: Context) {
        val enumerator = Camera2Enumerator(context)
        val cameraName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
            ?: error("No camera is available")
        cameraCapturer = enumerator.createCapturer(cameraName, null)
            ?: error("Unable to open camera")
        val source = factory.createVideoSource(false)
        videoSource = source
        val helper = SurfaceTextureHelper.create("AWY-Camera-Capture", eglBase!!.eglBaseContext)
        textureHelper = helper
        val capturer = cameraCapturer!!
        capturer.initialize(helper, context, source.capturerObserver)
        capturer.startCapture(1280, 720, 24)
        val track = factory.createVideoTrack("awy-video", source)
        videoTrack = track
        peer.addTrack(track)
        onState("Camera active for consented video call")
    }

    fun attachRemoteRenderer(renderer: SurfaceViewRenderer?) {
        val previous = remoteRenderer
        if (previous === renderer) return
        remoteVideoTrack?.let { track -> previous?.let { track.removeSink(it) } }
        if (previous != null) {
            try { previous.release() } catch (_: Exception) {}
        }
        remoteRenderer = renderer
        if (renderer != null && eglBase != null) {
            renderer.init(eglBase!!.eglBaseContext, null)
            renderer.setEnableHardwareScaler(true)
            remoteVideoTrack?.addSink(renderer)
        }
    }

    fun createOffer(done: (String?) -> Unit) {
        peer.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription) {
                peer.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() { done(desc.description) }
                    override fun onSetFailure(error: String) { done(null) }
                }, desc)
            }
            override fun onCreateFailure(error: String) { done(null) }
        }, MediaConstraints())
    }

    fun acceptOffer(sdp: String, done: (String?) -> Unit) {
        peer.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                flushPendingRemoteIce()
                peer.createAnswer(object : SdpObserverAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        peer.setLocalDescription(object : SdpObserverAdapter() {
                            override fun onSetSuccess() { done(desc.description) }
                            override fun onSetFailure(error: String) { done(null) }
                        }, desc)
                    }
                    override fun onCreateFailure(error: String) { done(null) }
                }, MediaConstraints())
            }
            override fun onSetFailure(error: String) { done(null) }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    fun acceptAnswer(sdp: String, done: (Boolean) -> Unit) {
        peer.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                flushPendingRemoteIce()
                done(true)
            }
            override fun onSetFailure(error: String) { done(false) }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    @Synchronized
    fun addRemoteIce(candidate: IceCandidate) {
        if (closed) return
        if (remoteDescriptionReady) {
            peer.addIceCandidate(candidate)
        } else {
            pendingRemoteIce.add(candidate)
        }
    }

    @Synchronized
    private fun flushPendingRemoteIce() {
        if (closed) return
        remoteDescriptionReady = true
        pendingRemoteIce.forEach { peer.addIceCandidate(it) }
        pendingRemoteIce.clear()
    }

    fun close() {
        if (closed) return
        closed = true
        synchronized(this) { pendingRemoteIce.clear() }
        audioTrack.setEnabled(false)
        try { cameraCapturer?.stopCapture() } catch (_: Exception) {}
        cameraCapturer?.dispose()
        attachRemoteRenderer(null)
        remoteVideoTrack = null
        videoTrack?.setEnabled(false)
        videoTrack?.dispose()
        videoSource?.dispose()
        textureHelper?.dispose()
        eglBase?.release()
        peer.close()
        audioTrack.dispose()
        audioSource.dispose()
        peer.dispose()
        factory.dispose()
        onState("CLOSED")
    }
}

abstract class SdpObserverAdapter : org.webrtc.SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String) {}
    override fun onSetFailure(error: String) {}
}
