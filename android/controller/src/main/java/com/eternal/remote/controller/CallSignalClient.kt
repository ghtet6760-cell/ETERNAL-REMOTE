package com.eternal.remote.controller

import org.json.JSONObject
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.io.OutputStreamWriter

internal data class CallSignal(val kind: String, val payload: String)

/** Authenticated, short-poll signaling transport. Call only from a worker thread. */
internal class CallSignalClient(private val api: String = "https://eternal-remote-api.onrender.com") {
    fun send(token: String, kind: String, payload: String) {
        require(kind in setOf("offer", "answer", "ice", "hangup"))
        require(payload.isNotBlank() && payload.length <= 12000)
        request("POST", "/calls/signal", token,
            JSONObject().put("kind", kind).put("payload", payload))
    }

    fun fetchIceServers(token: String): List<org.webrtc.PeerConnection.IceServer> {
        val response = request("GET", "/calls/ice-servers", token, null)
        val array = response.optJSONArray("ice_servers")
            ?: throw IllegalStateException("TURN server configuration is missing")
        val result = ArrayList<org.webrtc.PeerConnection.IceServer>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val rawUrls = item.opt("urls")
            val urls = when (rawUrls) {
                is String -> listOf(rawUrls)
                is JSONArray -> buildList {
                    for (j in 0 until rawUrls.length()) {
                        val value = rawUrls.optString(j)
                        if (value.isNotBlank()) add(value)
                    }
                }
                else -> emptyList()
            }
            if (urls.isEmpty()) continue
            val builder = org.webrtc.PeerConnection.IceServer.builder(urls)
            val username = item.optString("username")
            val credential = item.optString("credential")
            if (username.isNotBlank()) builder.setUsername(username)
            if (credential.isNotBlank()) builder.setPassword(credential)
            result.add(builder.createIceServer())
        }
        if (result.none { server -> server.urls.any { it.startsWith("turn:") || it.startsWith("turns:") } }) {
            throw IllegalStateException("No TURN relay is configured")
        }
        return result
    }

    fun poll(token: String): List<CallSignal> {
        val response = request("GET", "/calls/signals", token, null)
        val array = response.optJSONArray("signals") ?: JSONArray()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val kind = item.optString("kind")
                val payload = item.optString("payload")
                if (kind in setOf("offer", "answer", "ice", "hangup") && payload.isNotBlank()) {
                    add(CallSignal(kind, payload))
                }
            }
        }
    }

    private fun request(method: String, path: String, token: String, body: JSONObject?): JSONObject {
        val connection = URL("$api$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 12000
            connection.readTimeout = 12000
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                OutputStreamWriter(connection.outputStream).use { it.write(body.toString()) }
            }
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            val text = stream.bufferedReader().use { it.readText() }
            if (code >= 400) throw IllegalStateException(JSONObject(text).optString("detail", "Call signaling failed"))
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }
}
