package com.rigsby.operator.rooms

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Rooms on the phone (server/rigsby_server/rooms.py, client/rigsby_client/rooms.py): rooms are kept on your
 * laptops, so the phone shows and changes them through the server and one of your laptops online.
 * [refresh] nudges "rooms" and the server answers /rooms/state {current, previous}. Create, join, leave and
 * responsibilities wait in [outbox]; the phone nudges "room_action", the server fetches the action with the
 * sealed /rooms/outbox command, a laptop does it, and /rooms/result says how it went.
 */
object PhoneRooms {
    private const val ANSWER_TIMEOUT_MS = 45_000L
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val outbox = AtomicReference<JSONObject?>(null)
    private var asking = 0

    @Volatile var current: List<JSONObject> = emptyList()
        private set
    @Volatile var previous: List<JSONObject> = emptyList()
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var loaded = false
        private set

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    fun refresh(): Boolean {
        if (OperatorService.link?.nudge("rooms") != true) {
            error = if (OperatorService.link == null) "Start Rigsby to see your rooms." else "Not connected to the server."
            notifyListeners()
            return false
        }
        val ask = synchronized(this) { ++asking }
        main.postDelayed({
            if (synchronized(this) { ask == asking }) {
                error = "The server didn't answer. Is it up to date, and is one of your laptops running Rigsby?"
                notifyListeners()
            }
        }, ANSWER_TIMEOUT_MS)
        return true
    }

    fun state(body: JSONObject) {
        synchronized(this) { asking++ }
        current = list(body.optJSONArray("current"))
        previous = list(body.optJSONArray("previous"))
        error = body.optString("error").ifEmpty { null }
        loaded = true
        notifyListeners()
    }

    fun create(context: Context, room: String, passkey: String, hours: Double, responsibilities: String) =
        act(context, JSONObject().put("action", "create").put("room", room.trim().lowercase()).put("passkey", passkey)
            .put("hours", hours).put("responsibilities", responsibilities.trim()), "Creating the room…")

    fun join(context: Context, room: String, passkey: String, responsibilities: String) =
        act(context, JSONObject().put("action", "join").put("room", room.trim().lowercase()).put("passkey", passkey)
            .put("responsibilities", responsibilities.trim()), "Checking the room with its members…")

    fun leave(context: Context, room: String) =
        act(context, JSONObject().put("action", "leave").put("room", room), "Leaving…")

    fun responsibilities(context: Context, room: String, text: String) =
        act(context, JSONObject().put("action", "responsibilities").put("room", room).put("responsibilities", text.trim()),
            "Saving…")

    private fun act(context: Context, action: JSONObject, saying: String): Boolean {
        val app = context.applicationContext
        outbox.set(action)
        if (OperatorService.link?.nudge("room_action") != true) {
            outbox.set(null)
            toast(app, if (OperatorService.link == null) "Start Rigsby first." else "Not connected to the server.")
            return false
        }
        toast(app, saying)
        return true
    }

    /** The server collecting the action (once). */
    fun takeOutbox(): JSONObject = outbox.getAndSet(null) ?: JSONObject()

    fun result(context: Context, body: JSONObject) {
        val message = body.optString("message").ifEmpty { if (body.optBoolean("ok")) "Done." else "That didn't work." }
        OperatorLog.add(if (body.optBoolean("ok")) "Rooms: $message" else "Rooms: not done: $message")
        toast(context.applicationContext, message)
    }

    /** One line per room for the list. */
    fun row(room: JSONObject): String {
        val people = list(room.optJSONArray("members")).count { it.optDouble("left_at", 0.0) == 0.0 }
        val extra = when {
            room.optBoolean("conflict") -> " · needs you (on a laptop)"
            room.optDouble("expires_at", 0.0) > 0 && room.optBoolean("active") -> " · temporary"
            !room.optBoolean("active") && room.optDouble("left_at", 0.0) > 0 -> " · you left"
            !room.optBoolean("active") -> " · ended"
            else -> ""
        }
        return "${room.optString("room")}\n$people member${if (people == 1) "" else "s"}$extra"
    }

    /** A room's details: when it ends, its members and their responsibilities, and collaboration.md. */
    fun details(room: JSONObject): String = buildString {
        val you = room.optString("you")
        val expires = room.optDouble("expires_at", 0.0)
        append(if (expires > 0) "Temporary, ends ${time((expires * 1000).toLong())}\n" else "Permanent\n")
        append("Owner: ${if (room.optBoolean("you_own")) "you" else room.optString("owner").ifEmpty { "?" }}\n\n")
        append("Members\n")
        list(room.optJSONArray("members")).forEach { m ->
            val who = if (m.optString("email") == you) "You" else m.optString("name").ifEmpty { m.optString("email") }
            if (m.optDouble("left_at", 0.0) > 0) {
                append("• $who (left)\n")
            } else {
                append("• $who: ${m.optString("responsibilities").ifEmpty { "no responsibilities given" }}\n")
            }
        }
        append("\ncollaboration.md\n")
        append(room.optString("collaboration").ifBlank { "(empty)" })
        val messages = list(room.optJSONArray("messages")).takeLast(10)
        if (messages.isNotEmpty()) {
            append("\n\nLatest messages\n")
            messages.forEach { m ->
                val who = if (m.optString("from") == you) "You" else m.optString("name").ifEmpty { m.optString("from") }
                val toList = m.optJSONArray("to")
                val names = (0 until (toList?.length() ?: 0)).map { i -> toList!!.optString(i).let { if (it == you) "you" else it } }
                val to = names.joinToString(", ").ifEmpty { "everyone" }
                when (m.optString("kind")) {
                    "request" -> append("• $who asks $to's Rigsby [${m.optString("id").take(8)}]: ${m.optString("text")}\n")
                    "reply" -> append("• $who → $to: ${m.optString("status")}: ${m.optString("text")}\n")
                    else -> append("• $who → $to: ${m.optString("text")}\n")
                }
            }
        }
        append("\n\nEdit collaboration.md and send messages in the portal on a laptop (Rooms tab), or: rigsby room send ROOM \"…\"")
    }

    fun myResponsibilities(room: JSONObject): String =
        list(room.optJSONArray("members")).firstOrNull { it.optString("email") == room.optString("you") }
            ?.optString("responsibilities").orEmpty()

    private fun time(ms: Long): String = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(ms))

    private fun toast(app: Context, message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }

    private fun notifyListeners() {
        main.post { listeners.forEach { runCatching { it() } } }
    }

    private fun list(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}
