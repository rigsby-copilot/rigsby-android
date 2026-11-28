package com.rigsby.operator.server

import android.content.Context
import com.rigsby.operator.BuildConfigValues
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.accessibility.UiTreeDumper
import com.rigsby.operator.apps.AppLauncher
import com.rigsby.operator.device.DeviceInfo
import com.rigsby.operator.device.LockState
import com.rigsby.operator.input.LockScreenUnlocker
import com.rigsby.operator.location.LocationApi
import com.rigsby.operator.security.UnlockPatternStore
import com.rigsby.operator.input.InputController
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.models.Responses
import com.rigsby.operator.models.RouteResult
import com.rigsby.operator.models.requireInt
import com.rigsby.operator.models.requireObject
import com.rigsby.operator.models.requireString
import com.rigsby.operator.screenshot.ScreenCapturer
import com.rigsby.operator.security.PairingStore
import com.rigsby.operator.security.ReplayGuard
import com.rigsby.operator.security.RigsbyCrypto
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Embedded HTTP server. Every route except GET /health requires a request sealed with the
 * key shared at pairing time; responses are sealed the same way.
 *
 * Request body:  {"v":1, "ts":<unix ms>, "nonce":<b64>, "ct":<b64 AES-GCM of the JSON request>}
 * JSON response: {"v":1, "nonce":<b64>, "ct":<b64 AES-GCM of the standard response>}
 * Binary response (screenshots): nonce(12) || AES-GCM( u32 meta_len || meta JSON || PNG )
 */
class OperatorServer(
    private val context: Context,
    port: Int = BuildConfigValues.PORT,
) : NanoHTTPD(port) {

    private val pairing = PairingStore.get(context)
    private val replayGuard = ReplayGuard()

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri.trimEnd('/').ifEmpty { "/" }
        val client = session.headers["remote-addr"] ?: "?"

        if (path == "/health" && session.method == Method.GET) {
            return plain(
                Response.Status.OK,
                JSONObject()
                    .put("success", true)
                    .put(
                        "data",
                        JSONObject()
                            .put("service", "rigsby-operator")
                            .put("version", BuildConfigValues.VERSION)
                            .put("paired", pairing.isPaired()),
                    ),
            )
        }

        val key = pairing.key()
            ?: return plainError(Response.Status.UNAUTHORIZED, "not_paired", "The phone is not paired with a laptop")
        if (session.method != Method.POST) {
            return plainError(Response.Status.METHOD_NOT_ALLOWED, "method_not_allowed", "Use POST with a sealed body")
        }

        val envelope = try {
            JSONObject(String(readBody(session), Charsets.UTF_8))
        } catch (e: Exception) {
            return plainError(Response.Status.BAD_REQUEST, "bad_envelope", "Body is not a valid envelope")
        }
        val ts = envelope.optLong("ts", 0)
        val nonceB64 = envelope.optString("nonce", "")
        val request = try {
            require(envelope.optInt("v") == 1)
            val plaintext = RigsbyCrypto.open(
                key,
                RigsbyCrypto.unb64(nonceB64),
                RigsbyCrypto.unb64(envelope.getString("ct")),
                RigsbyCrypto.requestAad("POST", path, ts),
            )
            JSONObject(String(plaintext, Charsets.UTF_8))
        } catch (e: Exception) {
            OperatorLog.add("Rejected unauthenticated request to $path from $client")
            return plainError(Response.Status.UNAUTHORIZED, "unauthorized", "Request could not be authenticated")
        }
        // Checked after authentication so forged requests cannot fill the nonce cache.
        if (!replayGuard.accept(nonceB64, ts)) {
            OperatorLog.add("Rejected stale or replayed request to $path")
            return plainError(Response.Status.UNAUTHORIZED, "replay", "Stale or replayed request; check both clocks")
        }

        OperatorLog.markRequest()
        val requestId = request.optString("request_id", "")
        val result: RouteResult = try {
            route(path, request)
        } catch (e: ApiException) {
            OperatorLog.add("$path failed: ${e.code}")
            return sealedJson(key, nonceB64, Responses.envelope(requestId, null, e))
        } catch (e: Exception) {
            OperatorLog.add("$path crashed: ${e.javaClass.simpleName}")
            val error = ApiException("internal_error", e.message ?: e.javaClass.simpleName)
            return sealedJson(key, nonceB64, Responses.envelope(requestId, null, error))
        }
        OperatorLog.add("$path ok")

        return when (result) {
            is RouteResult.Json -> sealedJson(key, nonceB64, Responses.envelope(requestId, result.data, null))
            is RouteResult.Binary -> sealedBinary(key, nonceB64, result.meta.put("request_id", requestId), result.bytes)
        }
    }

    private fun route(path: String, req: JSONObject): RouteResult = when (path) {
        "/device/info" -> RouteResult.Json(DeviceInfo.collect(context))
        "/device/lock_state" -> RouteResult.Json(LockState.collect(context))
        "/device/unlock" -> {
            val unlocker = LockScreenUnlocker(RigsbyAccessibilityService.require(), UnlockPatternStore.get(context))
            val result = when (val target = req.optString("target", "lock_screen")) {
                "lock_screen" -> unlocker.unlockLockScreen().also {
                    if (!it.optBoolean("already_unlocked")) OperatorLog.add("Unlocked the lock screen with the saved pattern")
                }
                "app_prompt" -> unlocker.unlockAppPrompt().also {
                    OperatorLog.add("Entered the saved pattern in ${it.optString("app")}'s unlock prompt")
                }
                else -> throw ApiException("invalid_request", "Unknown unlock target '$target'")
            }
            RouteResult.Json(result)
        }
        "/screen/capture" -> ScreenCapturer.capture(RigsbyAccessibilityService.require())
        "/ui/tree" -> RouteResult.Json(UiTreeDumper.dump(RigsbyAccessibilityService.require()))
        "/input/tap" -> {
            val x = req.requireInt("x")
            val y = req.requireInt("y")
            input().tap(x, y, req.optLong("duration_ms", 60))
            RouteResult.Json(JSONObject().put("x", x).put("y", y))
        }
        "/input/swipe" -> {
            val from = req.requireObject("from")
            val to = req.requireObject("to")
            input().swipe(
                from.requireInt("x"), from.requireInt("y"),
                to.requireInt("x"), to.requireInt("y"),
                req.optLong("duration_ms", 400),
            )
            RouteResult.Json(JSONObject())
        }
        "/input/double_tap" -> {
            val x = req.requireInt("x")
            val y = req.requireInt("y")
            input().doubleTap(x, y)
            RouteResult.Json(JSONObject().put("x", x).put("y", y))
        }
        "/device/lock" -> {
            input().lockScreen()
            OperatorLog.add("Locked the phone")
            RouteResult.Json(JSONObject())
        }
        "/input/back" -> { input().back(); RouteResult.Json(JSONObject()) }
        "/input/home" -> { input().home(); RouteResult.Json(JSONObject()) }
        "/input/text" -> {
            val text = req.optString("text", "")
            input().typeText(text, req.optBoolean("submit", false))
            RouteResult.Json(JSONObject().put("length", text.length))
        }
        "/app/list" -> RouteResult.Json(AppLauncher.list(context))
        "/app/launch" -> RouteResult.Json(
            AppLauncher.launch(
                context,
                RigsbyAccessibilityService.instance ?: context,
                req.requireString("package"),
            ),
        )
        "/location/start" -> RouteResult.Json(LocationApi.start(context, req))
        "/location/stop" -> RouteResult.Json(LocationApi.stop(context))
        "/location/status" -> RouteResult.Json(LocationApi.status(context))
        "/location/fetch" -> RouteResult.Json(LocationApi.fetch(context, req))
        "/location/ack" -> RouteResult.Json(LocationApi.ack(context, req))
        else -> throw ApiException("not_found", "Unknown endpoint $path")
    }

    private fun input() = InputController(RigsbyAccessibilityService.require())

    private fun readBody(session: IHTTPSession): ByteArray {
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        require(length in 1..MAX_BODY_BYTES)
        val body = ByteArray(length)
        DataInputStream(session.inputStream).readFully(body)
        return body
    }

    private fun sealedJson(key: ByteArray, requestNonceB64: String, payload: JSONObject): Response {
        val nonce = RigsbyCrypto.newNonce()
        val ct = RigsbyCrypto.seal(
            key, nonce, payload.toString().toByteArray(Charsets.UTF_8), RigsbyCrypto.responseAad(requestNonceB64),
        )
        val body = JSONObject().put("v", 1).put("nonce", RigsbyCrypto.b64(nonce)).put("ct", RigsbyCrypto.b64(ct))
        return plain(Response.Status.OK, body)
    }

    private fun sealedBinary(key: ByteArray, requestNonceB64: String, meta: JSONObject, bytes: ByteArray): Response {
        val metaBytes = meta.toString().toByteArray(Charsets.UTF_8)
        val plaintext = ByteArrayOutputStream(4 + metaBytes.size + bytes.size).also { out ->
            DataOutputStream(out).apply {
                writeInt(metaBytes.size)
                write(metaBytes)
                write(bytes)
                flush()
            }
        }.toByteArray()
        val nonce = RigsbyCrypto.newNonce()
        val ct = RigsbyCrypto.seal(key, nonce, plaintext, RigsbyCrypto.binaryResponseAad(requestNonceB64))
        val body = nonce + ct
        return newFixedLengthResponse(
            Response.Status.OK, "application/octet-stream", ByteArrayInputStream(body), body.size.toLong(),
        )
    }

    private fun plain(status: Response.Status, json: JSONObject): Response =
        newFixedLengthResponse(status, "application/json", json.toString())

    private fun plainError(status: Response.Status, code: String, message: String): Response =
        plain(
            status,
            JSONObject()
                .put("success", false)
                .put("error", JSONObject().put("code", code).put("message", message)),
        )

    companion object {
        private const val MAX_BODY_BYTES = 1 shl 20
    }
}
