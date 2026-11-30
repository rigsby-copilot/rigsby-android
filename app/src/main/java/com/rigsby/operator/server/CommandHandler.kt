package com.rigsby.operator.server

import android.content.Context
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.accessibility.UiTreeDumper
import com.rigsby.operator.apps.AppLauncher
import com.rigsby.operator.device.DeviceInfo
import com.rigsby.operator.device.LockState
import com.rigsby.operator.input.LockScreenUnlocker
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
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Opens a sealed command, runs it and seals the reply. Independent of transport: the commands
 * arrive over the phone's WebSocket to the Rigsby server (ServerLink).
 *
 * Command:       {"v":1, "ts":<unix ms>, "nonce":<b64>, "ct":<b64 AES-GCM of the JSON request>}  (+ "id", "path")
 * JSON reply:    {"v":1, "nonce":<b64>, "ct":<b64 AES-GCM of the standard response>}
 * Binary reply:  nonce(12) || AES-GCM( u32 meta_len || meta JSON || PNG )
 * Plain error:   {"error": {"code", "message"}} when the command cannot be authenticated.
 *
 * Not thread-safe: ServerLink runs one command at a time, in order.
 */
class CommandHandler(private val context: Context) {
    private val memory by lazy { com.rigsby.operator.memory.MemoryReplica.get(context) }

    sealed class Reply {
        class Json(val body: JSONObject) : Reply()
        class Binary(val bytes: ByteArray) : Reply()
    }

    private val pairing = PairingStore.get(context)
    private val replayGuard = ReplayGuard()

    fun handle(path: String, envelope: JSONObject): Reply {
        val key = pairing.key() ?: return plainError("not_paired", "The phone is not paired with a Rigsby server")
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
            OperatorLog.add("Rejected an unauthenticated command to $path")
            return plainError("unauthorized", "Command could not be authenticated")
        }
        // Checked after authentication so forged commands cannot fill the nonce cache.
        if (!replayGuard.accept(nonceB64, ts)) {
            OperatorLog.add("Rejected a stale or replayed command to $path")
            return plainError("replay", "Stale or replayed command; check both clocks")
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
        // Rigsby's memory: this phone's replica, synced by the server (memory/MemoryReplica.kt).
        "/memory/state" -> RouteResult.Json(
            JSONObject().put("head", memory.head() ?: JSONObject.NULL)
                .put("commits", org.json.JSONArray(memory.commits())).put("conflict", false).put("merges", false),
        ).also { memory.markSynced() }
        "/memory/bundle" -> {
            val exclude = req.optJSONArray("exclude")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val bundle = memory.bundle(exclude)
            RouteResult.Json(JSONObject().put("bundle", bundle?.let { RigsbyCrypto.b64(it) } ?: JSONObject.NULL))
        }
        "/memory/apply" -> RouteResult.Json(
            JSONObject().put("status", memory.apply(RigsbyCrypto.unb64(req.getString("bundle")))),
        ).also { memory.markSynced() }
        "/memory/read" -> RouteResult.Json(JSONObject().put("text", memory.read()))
        // The shared clipboard (clipboard/ClipboardShare.kt).
        "/clipboard/set" -> {
            com.rigsby.operator.clipboard.ClipboardShare.receive(
                context, req.getString("text"), req.optString("from", "another device"),
            )
            RouteResult.Json(JSONObject())
        }
        "/clipboard/outbox" -> RouteResult.Json(
            JSONObject().put("text", com.rigsby.operator.clipboard.ClipboardShare.takeOutbox() ?: JSONObject.NULL),
        )
        "/clipboard/sent" -> {
            val to = req.optJSONArray("to")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            com.rigsby.operator.clipboard.ClipboardShare.sent(context, to, req.optString("error").ifEmpty { null })
            RouteResult.Json(JSONObject())
        }
        // Voice commands (voice/PhoneVoice.kt): run like a laptop's push-to-talk.
        "/voice/outbox" -> RouteResult.Json(com.rigsby.operator.voice.PhoneVoice.takeOutbox())
        "/voice/started" -> {
            com.rigsby.operator.voice.PhoneVoice.started(context, req.optString("error").ifEmpty { null })
            RouteResult.Json(JSONObject())
        }
        "/voice/finished" -> {
            com.rigsby.operator.voice.PhoneVoice.finished(context, req.optString("status"), req.optString("summary"))
            RouteResult.Json(JSONObject())
        }
        // Questions and approvals of a run started on the phone (voice/PhoneQuestions.kt).
        "/ui/ask" -> {
            val reasons = req.optJSONArray("reasons")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            com.rigsby.operator.voice.PhoneQuestions.show(
                context, req.getString("id"), req.optString("kind", "question"), req.optString("text"), reasons,
            )
            RouteResult.Json(JSONObject())
        }
        "/ui/answer" -> RouteResult.Json(com.rigsby.operator.voice.PhoneQuestions.takeAnswer())
        "/ui/ask_done" -> {
            com.rigsby.operator.voice.PhoneQuestions.clear(context, req.getString("id"))
            RouteResult.Json(JSONObject())
        }
        // Claude Code jobs (jobs/PhoneJobs.kt): they run on laptops; the phone says when one ends.
        "/jobs/state" -> {
            com.rigsby.operator.jobs.PhoneJobs.state(req)
            RouteResult.Json(JSONObject())
        }
        "/jobs/changed" -> {
            req.optJSONObject("job")?.let { com.rigsby.operator.jobs.PhoneJobs.changed(context, it) }
            RouteResult.Json(JSONObject())
        }
        "/jobs/outbox" -> RouteResult.Json(com.rigsby.operator.jobs.PhoneJobs.takeOutbox())
        // Rooms (rooms/PhoneRooms.kt): kept on the laptops, shown and changed here through the server.
        // The server signed this phone out (its email is no longer allowed): SignedOut.kt.
        "/account/signed_out" -> {
            SignedOut.handle(context, req.optString("reason"))
            RouteResult.Json(JSONObject())
        }
        "/rooms/state" -> {
            com.rigsby.operator.rooms.PhoneRooms.state(req)
            RouteResult.Json(JSONObject())
        }
        "/rooms/outbox" -> RouteResult.Json(com.rigsby.operator.rooms.PhoneRooms.takeOutbox())
        "/rooms/result" -> {
            com.rigsby.operator.rooms.PhoneRooms.result(context, req)
            RouteResult.Json(JSONObject())
        }
        "/jobs/result" -> {
            com.rigsby.operator.jobs.PhoneJobs.result(context, req)
            RouteResult.Json(JSONObject())
        }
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
        "/input/notifications" -> {
            input().notifications()
            RouteResult.Json(JSONObject())
        }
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
        else -> throw ApiException("not_found", "Unknown endpoint $path")
    }

    private fun input() = InputController(RigsbyAccessibilityService.require())

    private fun sealedJson(key: ByteArray, requestNonceB64: String, payload: JSONObject): Reply {
        val nonce = RigsbyCrypto.newNonce()
        val ct = RigsbyCrypto.seal(
            key, nonce, payload.toString().toByteArray(Charsets.UTF_8), RigsbyCrypto.responseAad(requestNonceB64),
        )
        return Reply.Json(JSONObject().put("v", 1).put("nonce", RigsbyCrypto.b64(nonce)).put("ct", RigsbyCrypto.b64(ct)))
    }

    private fun sealedBinary(key: ByteArray, requestNonceB64: String, meta: JSONObject, bytes: ByteArray): Reply {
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
        return Reply.Binary(nonce + ct)
    }

    private fun plainError(code: String, message: String): Reply =
        Reply.Json(JSONObject().put("error", JSONObject().put("code", code).put("message", message)))
}
