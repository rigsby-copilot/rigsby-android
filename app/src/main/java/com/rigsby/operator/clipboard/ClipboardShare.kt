package com.rigsby.operator.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import java.util.concurrent.atomic.AtomicReference

/**
 * The shared clipboard on the phone (server/rigsby_server/clipboard.py). Sending is explicit (a tap):
 * Android lets an app read the clipboard only while it is in front, so [SendClipboardActivity] reads
 * it, [send] keeps the text in [outbox] and nudges the server, and the server fetches it with a sealed
 * /clipboard/outbox command. Text from other devices arrives as /clipboard/set and goes straight onto
 * the clipboard (writing needs no focus).
 */
object ClipboardShare {
    const val MAX_CHARS = 100_000
    private val outbox = AtomicReference<String?>(null)
    private val main = Handler(Looper.getMainLooper())

    /** Queues `text` and asks the server to collect it; false (with a message) if it can't. */
    fun send(context: Context, text: String?): Boolean {
        val app = context.applicationContext
        val problem = when {
            text.isNullOrBlank() -> "The clipboard is empty (only text can be shared)."
            text.length > MAX_CHARS -> "That's ${text.length} characters; the shared clipboard takes up to $MAX_CHARS."
            OperatorService.link == null -> "Start Rigsby first."
            else -> null
        }
        if (problem != null) {
            toast(app, problem)
            return false
        }
        outbox.set(text)
        if (OperatorService.link?.nudge("clipboard") != true) {
            outbox.set(null)
            toast(app, "Rigsby isn't connected to the server right now.")
            return false
        }
        toast(app, "Sending the clipboard…")
        return true
    }

    /** The server collecting what [send] queued (once). */
    fun takeOutbox(): String? = outbox.getAndSet(null)

    /** Text from another device: onto this clipboard. */
    fun receive(context: Context, text: String, from: String) {
        val app = context.applicationContext
        main.post {
            app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Rigsby", text))
            toast(app, "Clipboard from $from")
        }
        OperatorLog.add("Clipboard from $from")
    }

    /** Where the text the phone sent went. */
    fun sent(context: Context, to: List<String>, error: String?) {
        val message = when {
            error != null -> error
            to.isEmpty() -> "No other device is online, so nothing was sent."
            else -> "Clipboard sent to ${names(to)}."
        }
        OperatorLog.add(if (to.isEmpty()) "Clipboard not sent: no other device online" else "Clipboard sent to ${to.size} device(s)")
        toast(context.applicationContext, message)
    }

    fun names(to: List<String>): String = if (to.size == 1) to[0] else to.dropLast(1).joinToString(", ") + " and " + to.last()

    private fun toast(app: Context, message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }
}
