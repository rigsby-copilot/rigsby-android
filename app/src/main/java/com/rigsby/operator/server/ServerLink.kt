package com.rigsby.operator.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.rigsby.operator.BuildConfigValues
import com.rigsby.operator.security.PairingStore
import com.rigsby.operator.security.RigsbyCrypto
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The phone's connection to the Rigsby server. The phone dials out (no open ports, works on any
 * network), proves it holds the pairing key, then runs the commands the server sends, one at a time
 * and in order, through [CommandHandler].
 *
 * Handshake (core/rigsby_core/handshake.py):
 *   server -> {"type":"challenge","challenge"}   phone -> {"type":"hello","role":"phone","key_id","proof","version"}
 *   server -> {"type":"welcome","proof"}         (the phone checks the server's proof too)
 *
 * Kept alive by a ping every 25 s; on any failure it reconnects with backoff (1 s … 60 s), and at once
 * when a network becomes available. Owned by OperatorService, which is a foreground service.
 */
class ServerLink(context: Context) {
    enum class State { NOT_SET_UP, CONNECTING, CONNECTED, WAITING }

    private val app = context.applicationContext
    private val handler = CommandHandler(app)
    private val commands = Executors.newSingleThreadExecutor { Thread(it, "rigsby-commands") }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { Thread(it, "rigsby-reconnect") }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(ServerProtocol.PING_SECONDS, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null
    private var failures = 0
    private var retry: ScheduledFuture<*>? = null
    private var stopped = true
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start() {
        if (!stopped) return
        stopped = false
        watchNetwork()
        connect()
    }

    @Synchronized
    fun stop() {
        stopped = true
        retry?.cancel(false)
        socket?.close(1000, "operator stopped")
        socket = null
        networkCallback?.let {
            try { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) } catch (e: Exception) { }
        }
        networkCallback = null
        setState(State.NOT_SET_UP, null)
    }

    /** A nudge with no content (e.g. "clipboard": the server then fetches it with a sealed command).
     *  False when not connected. */
    @Synchronized
    fun nudge(name: String): Boolean {
        val ws = socket ?: return false
        if (state != State.CONNECTED) return false
        return ws.send(JSONObject().put("type", "event").put("name", name).toString())
    }

    /** Drops the current connection and connects again now (after signing in or out). */
    @Synchronized
    fun reconnect() {
        if (stopped) return
        failures = 0
        socket?.cancel()
        socket = null
        connect()
    }

    @Synchronized
    private fun connect() {
        retry?.cancel(false)
        retry = null
        if (stopped || socket != null) return
        val url = ServerConfig.url(app)
        val key = PairingStore.get(app).key()
        if (url == null || key == null) {
            setState(State.NOT_SET_UP, if (key == null) "Sign in with email" else "No valid server URL: sign in again")
            return
        }
        setState(State.CONNECTING, null)
        val request = try {
            Request.Builder().url(url + ServerProtocol.PATH).build()
        } catch (e: IllegalArgumentException) {
            setState(State.NOT_SET_UP, "The server URL is not valid")
            return
        }
        socket = client.newWebSocket(request, Listener(key))
    }

    @Synchronized
    private fun lost(ws: WebSocket, reason: String, refused: Boolean) {
        if (socket !== ws) return  // an older connection
        socket = null
        if (stopped) return
        failures++
        val delay = if (refused) ServerProtocol.MAX_BACKOFF_MS else ServerProtocol.backoffMs(failures)
        setState(State.WAITING, reason)
        if (failures == 1 || refused) OperatorLog.add("Server connection lost: $reason")
        retry = scheduler.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
    }

    private fun watchNetwork() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(this@ServerLink) {
                    if (!stopped && socket == null) {
                        failures = 0
                        scheduler.execute { connect() }
                    }
                }
            }
        }
        try {
            app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: Exception) {
            OperatorLog.add("Network changes not watched (${e.javaClass.simpleName}); reconnects on a timer")
        }
    }

    private inner class Listener(private val key: ByteArray) : WebSocketListener() {
        private var challenge: String? = null
        private var authenticated = false

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = try { JSONObject(text) } catch (e: Exception) { return }
            if (!authenticated) {
                handshake(webSocket, message)
                return
            }
            val id = message.optString("id", "")
            val path = message.optString("path", "")
            if (id.isEmpty() || path.isEmpty()) return
            commands.execute {
                when (val reply = handler.handle(path, message)) {
                    is CommandHandler.Reply.Json -> webSocket.send(reply.body.put("id", id).toString())
                    is CommandHandler.Reply.Binary ->
                        webSocket.send(ServerProtocol.binaryFrame(id, reply.bytes).toByteString())
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit // the server sends text only

        private fun handshake(webSocket: WebSocket, message: JSONObject) {
            when (message.optString("type")) {
                "challenge" -> {
                    val c = message.optString("challenge", "")
                    challenge = c
                    webSocket.send(
                        JSONObject()
                            .put("type", "hello")
                            .put("role", ServerProtocol.ROLE)
                            .put("key_id", RigsbyCrypto.keyId(key))
                            .put("proof", RigsbyCrypto.helloProof(key, ServerProtocol.ROLE, c))
                            .put("version", BuildConfigValues.VERSION)
                            .toString(),
                    )
                }
                "welcome" -> {
                    val c = challenge
                    val expected = c?.let { RigsbyCrypto.welcomeProof(key, ServerProtocol.ROLE, it) }
                    if (expected == null || !RigsbyCrypto.proofsEqual(message.optString("proof", ""), expected)) {
                        OperatorLog.add("The server could not prove it holds the pairing key; disconnecting")
                        webSocket.close(4003, "server failed authentication")
                        return
                    }
                    authenticated = true
                    synchronized(this@ServerLink) { failures = 0 }
                    setState(State.CONNECTED, null)
                    OperatorLog.add("Connected to the Rigsby server")
                }
                else -> webSocket.close(1002, "expected a handshake message")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val refused = code == 4003
            val why = when (code) {
                4003 -> "the server refused this phone (sign in again with email)"
                4001 -> "replaced by a newer connection"
                else -> "closed ($code${if (reason.isNotEmpty()) ", $reason" else ""})"
            }
            lost(webSocket, why, refused)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            lost(webSocket, t.message ?: t.javaClass.simpleName, refused = false)
        }
    }

    private fun setState(state: State, detail: String?) {
        Companion.state = state
        Companion.detail = detail
    }

    companion object {
        /** For the screen; updated from OkHttp's threads. */
        @Volatile var state: State = State.NOT_SET_UP
            private set
        @Volatile var detail: String? = null
            private set
    }
}
