package com.rigsby.operator.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import java.util.concurrent.atomic.AtomicReference

/**
 * Commands from the phone, spoken or typed, like push-to-talk on a laptop (server/rigsby_server/phone_voice.py).
 * [VoiceCommandActivity] transcribes on the device, or the user types one ("Type a command"); [send]
 * keeps the text in [outbox] (marked spoken or typed) and nudges the
 * server ("voice"), which fetches it with a sealed /voice/outbox command and starts a run. Rigsby's
 * agent does the rest, including handing coding work to Claude Code on a laptop with the project's
 * folder from memory. The phone hears /voice/started and /voice/finished.
 */
object PhoneVoice {
    const val MAX_CHARS = 2_000
    private val outbox = AtomicReference<Pair<String, Boolean>?>(null)  // (text, spoken)
    private val main = Handler(Looper.getMainLooper())

    fun send(context: Context, text: String?, spoken: Boolean = true): Boolean {
        val app = context.applicationContext
        val problem = when {
            text.isNullOrBlank() -> if (spoken) "Didn't catch anything." else "Type a command first."
            text.length > MAX_CHARS -> "That was too long for one command."
            OperatorService.link == null -> "Start Rigsby first."
            else -> null
        }
        if (problem != null) {
            toast(app, problem)
            return false
        }
        outbox.set(text!!.trim() to spoken)
        if (OperatorService.link?.nudge("voice") != true) {
            outbox.set(null)
            toast(app, "Rigsby isn't connected to the server right now.")
            return false
        }
        OperatorLog.add((if (spoken) "You said: " else "You typed: ") + short(text))
        toast(app, "“${short(text)}”")
        return true
    }

    /** The server collecting what [send] queued (once): {text, spoken}. */
    fun takeOutbox(): org.json.JSONObject {
        val (text, spoken) = outbox.getAndSet(null) ?: return org.json.JSONObject().put("text", org.json.JSONObject.NULL)
        return org.json.JSONObject().put("text", text).put("spoken", spoken)
    }

    fun started(context: Context, error: String?) {
        if (error != null) {
            OperatorLog.add("Not started: $error")
            toast(context.applicationContext, error)
        } else {
            OperatorLog.add("Rigsby is on it")
        }
    }

    fun finished(context: Context, status: String, summary: String) {
        OperatorLog.add("Done ($status): ${short(summary)}")
        val prefix = when (status) {
            "completed" -> ""
            "cancelled" -> "Cancelled: "
            else -> "Couldn't: "
        }
        toast(context.applicationContext, prefix + summary.ifBlank { status }, long = true)
    }

    private fun short(text: String, width: Int = 60): String {
        val line = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.length <= width) line else line.take(width - 1) + "…"
    }

    private fun toast(app: Context, message: String, long: Boolean = false) {
        main.post { Toast.makeText(app, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
    }
}
