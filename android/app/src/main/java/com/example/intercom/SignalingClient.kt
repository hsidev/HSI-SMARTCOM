package com.example.intercom

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Singleton WebSocket client that talks to the Node.js signaling server.
 *
 * Owns the connection. Multiple listeners can subscribe — typically the
 * IntercomService (always) plus whichever Activity is in the foreground.
 *
 * Auto-reconnects with exponential backoff on failure or unexpected close,
 * unless `close()` was called explicitly (i.e. user-initiated disconnect).
 */
object SignalingClient {

    private const val TAG = "SignalingClient"
    private const val INITIAL_BACKOFF_MS = 1000L
    private const val MAX_BACKOFF_MS = 30000L

    interface Listener {
        fun onConnecting() {}
        fun onRegistered() {}
        fun onUserList(list: List<String>) {}
        fun onMessage(msg: JSONObject) {}
        fun onError(message: String) {}
        fun onDisconnected() {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()
    private var ws: WebSocket? = null
    private var url: String = ""
    private var user: String = ""
    private var userClosed = true
    private var registered = false
    private var backoff = INITIAL_BACKOFF_MS
    private var lastUsers: List<String> = emptyList()

    private val client by lazy {
        OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    var username: String = ""
        private set

    val isRegistered: Boolean get() = registered
    val currentUserList: List<String> get() = lastUsers

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    fun connect(serverUrl: String, name: String) {
        if (!userClosed && url == serverUrl && user == name && (registered || ws != null)) {
            // Already connecting/connected with the same identity — no-op
            return
        }
        // Different identity (or fresh connect) — close any existing socket first
        if (ws != null) {
            try { ws?.close(1000, "reconnect with new identity") } catch (_: Exception) {}
            ws = null
        }
        url = serverUrl
        user = name
        username = name
        userClosed = false
        backoff = INITIAL_BACKOFF_MS
        openSocket()
    }

    private fun openSocket() {
        if (userClosed) return
        notifyAll { it.onConnecting() }
        val request = Request.Builder().url(url).build()
        ws = client.newWebSocket(request, socketListener)
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.d(TAG, "WebSocket opened")
            backoff = INITIAL_BACKOFF_MS
            send(JSONObject().apply {
                put("type", "register")
                put("username", user)
            })
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            Log.d(TAG, "<- $text")
            val msg = try { JSONObject(text) } catch (e: Exception) {
                Log.w(TAG, "Bad JSON: $text"); return
            }
            mainHandler.post { dispatch(msg) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.e(TAG, "WS failure", t)
            registered = false
            mainHandler.post {
                notifyAll { it.onError(t.message ?: "WebSocket failed") }
                scheduleReconnect()
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.d(TAG, "WS closed: $reason")
            registered = false
            mainHandler.post {
                if (userClosed) return@post
                notifyAll { it.onDisconnected() }
                scheduleReconnect()
            }
        }
    }

    private fun dispatch(msg: JSONObject) {
        when (msg.optString("type")) {
            "registered" -> {
                registered = true
                notifyAll { it.onRegistered() }
            }
            "users" -> {
                val arr: JSONArray = msg.optJSONArray("users") ?: JSONArray()
                val list = (0 until arr.length()).map { arr.getString(it) }
                lastUsers = list
                notifyAll { it.onUserList(list) }
            }
            "error" -> notifyAll { it.onError(msg.optString("message", "Unknown error")) }
            else -> notifyAll { it.onMessage(msg) }
        }
    }

    private fun scheduleReconnect() {
        if (userClosed) return
        Log.d(TAG, "Reconnecting in ${backoff}ms")
        mainHandler.postDelayed({ openSocket() }, backoff)
        backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
    }

    fun send(msg: JSONObject) {
        Log.d(TAG, "-> $msg")
        ws?.send(msg.toString())
    }

    fun close() {
        userClosed = true
        registered = false
        lastUsers = emptyList()
        mainHandler.removeCallbacksAndMessages(null)
        try { ws?.close(1000, "client closing") } catch (_: Exception) {}
        ws = null
        notifyAll { it.onUserList(emptyList()) }
        notifyAll { it.onDisconnected() }
    }

    private inline fun notifyAll(action: (Listener) -> Unit) {
        // Copy because a listener may add/remove during iteration
        ArrayList(listeners).forEach(action)
    }
}
