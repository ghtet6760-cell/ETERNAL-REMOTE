package com.eternal.remote.controller

import android.content.Context
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.SurfaceViewRenderer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Collections

/**
 * Consent-driven audio call coordinator.
 * The host UI must request RECORD_AUDIO before constructing/starting a call
 * and must explicitly invoke acceptIncoming() after the user accepts.
 */
internal class CallCoordinator(
    context: Context,
    private val onIncomingOffer: (String) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val signals = CallSignalClient()
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    // Never perform HTTP signaling on WebRTC callback threads.
    private val sender = Executors.newSingleThreadExecutor()
    private val polling = AtomicBoolean(false)
    @Volatile private var accessToken: String = ""
    @Volatile private var engine: CallEngine? = null
    @Volatile private var remoteRenderer: SurfaceViewRenderer? = null
    @Volatile private var pendingOffer: String? = null
    private val pendingRemoteCandidates = Collections.synchronizedList(mutableListOf<IceCandidate>())
    @Volatile private var closed = false

    fun startListening(token: String) {
        require(token.isNotBlank()) { "Login required" }
        accessToken = token
        if (!polling.compareAndSet(false, true)) return
        worker.execute {
            while (polling.get() && !closed) {
                try {
                    signals.poll(accessToken).forEach { handleSignal(it.kind, it.payload) }
                } catch (error: Exception) {
                    onStatus("Call connection waiting: ${error.message ?: "network unavailable"}")
                }
                try { Thread.sleep(1800) } catch (_: InterruptedException) { break }
            }
        }
        onStatus("Call service ready. Waiting for a call.")
    }

    fun callPartner(videoEnabled: Boolean = false) {
        check(!closed) { "Call coordinator is closed" }
        check(accessToken.isNotBlank()) { "Login required" }
        check(engine == null) { "A call is already active" }
        sender.execute {
            try {
                val servers = signals.fetchIceServers(accessToken)
                if (closed || engine != null) return@execute
                val peer = newEngine(videoEnabled, servers)
                engine = peer
                attachQueuedIce(peer)
                peer.createOffer { sdp ->
                    if (sdp == null) {
                        endLocal("Could not create call offer")
                    } else {
                        try {
                            sendSignal("offer", sdp)
                            onStatus("Calling paired device. Waiting for acceptance.")
                        } catch (error: Exception) {
                            endLocal("Call request failed: ${error.message}")
                        }
                    }
                }
            } catch (error: Exception) {
                onStatus("Call setup unavailable: ${error.message ?: "TURN configuration required"}")
            }
        }
    }

    fun acceptIncoming(videoEnabled: Boolean = false) {
        val offer = pendingOffer ?: run {
            onStatus("No incoming call request")
            return
        }
        check(engine == null) { "A call is already active" }
        sender.execute {
            try {
                val servers = signals.fetchIceServers(accessToken)
                if (closed || engine != null || pendingOffer != offer) return@execute
                val peer = newEngine(videoEnabled, servers)
                engine = peer
                attachQueuedIce(peer)
                pendingOffer = null
                peer.acceptOffer(offer) { answer ->
                    if (answer == null) {
                        endLocal("Could not answer call")
                    } else {
                        try {
                            sendSignal("answer", answer)
                            onStatus("Call accepted. Connecting audio…")
                        } catch (error: Exception) {
                            endLocal("Could not send call answer: ${error.message}")
                        }
                    }
                }
            } catch (error: Exception) {
                onStatus("Call setup unavailable: ${error.message ?: "TURN configuration required"}")
            }
        }
    }

    fun rejectIncoming() {
        pendingOffer = null
        pendingRemoteCandidates.clear()
        sendSignal("hangup", "rejected")
        onStatus("Incoming call rejected")
    }

    fun attachRemoteRenderer(renderer: SurfaceViewRenderer?) { remoteRenderer = renderer; engine?.attachRemoteRenderer(renderer) }

    fun endCall() {
        sendSignal("hangup", "ended")
        endLocal("Call ended")
    }

    private fun sendSignal(kind: String, payload: String) {
        if (closed || accessToken.isBlank()) return
        try {
            sender.execute {
                try {
                    if (!closed) signals.send(accessToken, kind, payload)
                } catch (error: Exception) {
                    onStatus("Call signaling network issue: ${error.message ?: "unavailable"}")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The coordinator is already shutting down.
        }
    }

    private fun newEngine(videoEnabled: Boolean, iceServers: List<org.webrtc.PeerConnection.IceServer>): CallEngine = CallEngine(appContext, { candidate ->
        try {
            val payload = JSONObject()
                .put("candidate", candidate.sdp)
                .put("sdpMid", candidate.sdpMid)
                .put("sdpMLineIndex", candidate.sdpMLineIndex)
                .toString()
            sendSignal("ice", payload)
        } catch (error: Exception) {
            onStatus("Network issue sending call data")
        }
    }, { state -> onStatus("Call state: $state") }, iceServers, videoEnabled).also { it.attachRemoteRenderer(remoteRenderer) }

    private fun handleSignal(kind: String, payload: String) {
        when (kind) {
            "offer" -> if (engine == null && pendingOffer == null) {
                pendingOffer = payload
                onIncomingOffer(payload)
                onStatus("Incoming call. Accept or reject on this device.")
            }
            "answer" -> {
                val peer = engine ?: return
                peer.acceptAnswer(payload) { ok ->
                    onStatus(if (ok) "Call connected" else "Could not establish call")
                }
            }
            "ice" -> {
                val peer = engine
                try {
                    val item = JSONObject(payload)
                    val candidate = IceCandidate(
                        item.optString("sdpMid"),
                        item.optInt("sdpMLineIndex"),
                        item.getString("candidate")
                    )
                    if (peer != null) peer.addRemoteIce(candidate)
                    else if (pendingRemoteCandidates.size < 64) pendingRemoteCandidates.add(candidate)
                } catch (_: Exception) {
                    onStatus("Received invalid call network data")
                }
            }
            "hangup" -> {
                pendingOffer = null
                endLocal(if (payload == "rejected") "Call was rejected" else "Partner ended the call")
            }
        }
    }

    private fun attachQueuedIce(peer: CallEngine) {
        val queued = synchronized(pendingRemoteCandidates) {
            val copy = pendingRemoteCandidates.toList()
            pendingRemoteCandidates.clear()
            copy
        }
        queued.forEach { peer.addRemoteIce(it) }
    }

    private fun endLocal(message: String) {
        val old = engine
        engine = null
        pendingOffer = null
        pendingRemoteCandidates.clear()
        old?.close()
        onStatus(message)
    }

    fun close() {
        if (closed) return
        closed = true
        polling.set(false)
        endLocal("Call service stopped")
        worker.shutdownNow()
        sender.shutdown()
    }
}
