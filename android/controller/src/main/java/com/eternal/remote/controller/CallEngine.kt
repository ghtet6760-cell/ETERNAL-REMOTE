package com.eternal.remote.controller

import android.content.Context
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SessionDescription
import org.webrtc.PeerConnection.IceServer

/**
 * Audio-only WebRTC peer. Signaling is exchanged through the authenticated
 * /calls/signal API by the host UI. A TURN server must be configured for
 * reliable connectivity across restrictive mobile networks.
 */
class CallEngine(context: Context, private val onIce: (IceCandidate) -> Unit,
                 private val onState: (String) -> Unit) {
    private val factory: PeerConnectionFactory
    private val peer: PeerConnection
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private var closed = false
    private var remoteDescriptionReady = false
    private val pendingRemoteIce = mutableListOf<IceCandidate>()

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val servers = listOf(
            IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(servers).apply {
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
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {}
        }) ?: error("Unable to create WebRTC peer connection")
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("awy-audio", audioSource)
        peer.addTrack(audioTrack)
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
