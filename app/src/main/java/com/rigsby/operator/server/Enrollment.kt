package com.rigsby.operator.server

import com.rigsby.operator.BuildConfigValues
import com.rigsby.operator.security.EnrollCrypto
import com.rigsby.operator.security.RigsbyCrypto
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Signs the phone in with an emailed code (device side of rigsby_core/enroll.py, over WS /ws/enroll).
 * Blocking: run [run] on a background thread. [askCode] is called (on that thread) for the code and may
 * block until the user types it; it gets the previous error, or null the first time. Returns the key.
 */
class Enrollment(private val serverUrl: String, private val email: String, private val name: String) {
    class Failed(message: String) : Exception(message)

    private val inbox = LinkedBlockingQueue<Result<JSONObject>>()

    fun run(onCodeSent: () -> Unit, askCode: (String?) -> String?): ByteArray {
        val normalizedEmail = try {
            EnrollCrypto.normalizeEmail(email)
        } catch (e: IllegalArgumentException) {
            throw Failed(e.message ?: "Invalid email")
        }
        val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
        val socket = client.newWebSocket(Request.Builder().url(serverUrl + PATH).build(), Listener())
        try {
            val pair = EnrollCrypto.newKeyPair()
            val devicePub = EnrollCrypto.publicBytes(pair)
            socket.send(
                JSONObject().put("type", "start").put("role", ServerProtocol.ROLE).put("email", normalizedEmail)
                    .put("name", name).put("device_pub", RigsbyCrypto.b64(devicePub))
                    .put("version", BuildConfigValues.VERSION).toString(),
            )
            val serverPub = RigsbyCrypto.unb64(next().getString("server_pub"))
            onCodeSent()
            var error: String? = null
            while (true) {
                val code = askCode(error) ?: throw Failed("Cancelled")
                val key = try {
                    EnrollCrypto.deriveKey(pair.private, serverPub, normalizedEmail, code, devicePub, serverPub)
                } catch (e: IllegalArgumentException) {
                    error = e.message
                    continue
                }
                socket.send(JSONObject().put("type", "verify").put("confirm", EnrollCrypto.confirm(key, "device")).toString())
                val reply = next()
                if (reply.optString("type") == "error") {
                    if (reply.optString("code") == "wrong_code") {
                        error = reply.optString("message", "Wrong code")
                        continue
                    }
                    throw Failed(reply.optString("message", "Sign-in failed"))
                }
                if (!RigsbyCrypto.proofsEqual(reply.optString("confirm", ""), EnrollCrypto.confirm(key, "server"))) {
                    throw Failed("The server could not prove it derived the same key")
                }
                return key
            }
        } finally {
            socket.close(1000, null)
            client.dispatcher.executorService.shutdown()
        }
    }

    /** The next message; an error message that ends the sign-in becomes [Failed]. */
    private fun next(): JSONObject {
        val message = inbox.poll(TIMEOUT_S, TimeUnit.SECONDS)?.getOrElse { throw Failed(it.message ?: "Connection failed") }
            ?: throw Failed("The server stopped answering")
        if (message.optString("type") == "error" && message.optString("code") != "wrong_code") {
            throw Failed(message.optString("message", "Sign-in failed"))
        }
        return message
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            inbox.put(runCatching { JSONObject(text) })
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            inbox.put(Result.failure(Failed("Cannot reach the server: ${t.message ?: t.javaClass.simpleName}")))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            inbox.put(Result.failure(Failed("The server closed the connection")))
        }
    }

    companion object {
        const val PATH = "/ws/enroll"
        private const val TIMEOUT_S = 660L
    }
}
