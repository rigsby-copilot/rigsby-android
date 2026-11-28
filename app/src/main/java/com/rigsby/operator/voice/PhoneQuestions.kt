package com.rigsby.operator.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * Questions and approvals from a run started on the phone (server/rigsby_server/phone_voice.py PhoneAsker).
 * The phone handles commands one at a time, so /ui/ask only shows a notification and returns. A question
 * gets an inline reply box (type, or use the keyboard's microphone); an approval gets Approve and Decline.
 * The answer waits in [outbox] while the phone nudges the server ("answer"), which collects it with /ui/answer.
 */
object PhoneQuestions {
    private const val CHANNEL_ID = "rigsby-questions"
    private const val REPLY_KEY = "answer"
    const val ACTION_REPLY = "com.rigsby.operator.ANSWER"
    const val ACTION_APPROVE = "com.rigsby.operator.APPROVE"
    const val ACTION_DECLINE = "com.rigsby.operator.DECLINE"
    const val ACTION_SKIP = "com.rigsby.operator.SKIP"
    const val EXTRA_ID = "id"

    private val outbox = AtomicReference<JSONObject?>(null)

    fun show(context: Context, id: String, kind: String, text: String, reasons: List<String>) {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Rigsby questions", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Rigsby needs an answer or an approval to go on"
            },
        )
        val approval = kind == "approval"
        val body = if (approval) text + reasons.joinToString("") { "\n• $it" } else text
        val builder = Notification.Builder(app, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (approval) "Approve this?" else "Rigsby asks")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(false)
            .setOngoing(true)
        if (approval) {
            builder.addAction(Notification.Action.Builder(null, "Decline", pending(app, id, ACTION_DECLINE, 1)).build())
            builder.addAction(Notification.Action.Builder(null, "Approve", pending(app, id, ACTION_APPROVE, 2)).build())
        } else {
            val input = RemoteInput.Builder(REPLY_KEY).setLabel("Your answer").build()
            builder.addAction(
                Notification.Action.Builder(null, "Answer", pending(app, id, ACTION_REPLY, 3, mutable = true))
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
            builder.addAction(Notification.Action.Builder(null, "Skip", pending(app, id, ACTION_SKIP, 4)).build())
        }
        manager.notify(notificationId(id), builder.build())
        OperatorLog.add(if (approval) "Rigsby asks for approval" else "Rigsby asks a question")
    }

    /** The user answered in the notification: keep it for the server and nudge it. */
    fun answer(context: Context, id: String, answer: String?, approved: Boolean?) {
        val reply = JSONObject().put("id", id)
        answer?.let { reply.put("answer", it) }
        approved?.let { reply.put("approved", it) }
        outbox.set(reply)
        clear(context, id)
        if (OperatorService.link?.nudge("answer") != true) {
            OperatorLog.add("Answer not sent: not connected to the server")
        } else {
            OperatorLog.add(
                when {
                    approved == true -> "Approved"
                    approved == false && answer == null -> "Declined"
                    answer.isNullOrEmpty() -> "Skipped the question"
                    else -> "Answered"
                },
            )
        }
    }

    /** The server collecting the answer (once). */
    fun takeAnswer(): JSONObject = outbox.getAndSet(null) ?: JSONObject()

    /** Answered elsewhere, timed out, or the run stopped. */
    fun clear(context: Context, id: String) {
        context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(notificationId(id))
    }

    fun replyText(intent: Intent): String? =
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_KEY)?.toString()

    private fun notificationId(id: String) = 0x5000 + (id.hashCode() and 0xfff)

    private fun pending(app: Context, id: String, action: String, code: Int, mutable: Boolean = false): PendingIntent {
        val intent = Intent(app, AnswerReceiver::class.java).setAction(action).putExtra(EXTRA_ID, id)
        // A reply box needs a mutable intent (the system adds the typed text to it).
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (mutable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(app, notificationId(id) * 8 + code, intent, flags)
    }
}

/** Taps and replies on a question's notification. */
class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(PhoneQuestions.EXTRA_ID) ?: return
        when (intent.action) {
            PhoneQuestions.ACTION_REPLY ->
                PhoneQuestions.answer(context, id, PhoneQuestions.replyText(intent)?.trim().orEmpty(), null)
            PhoneQuestions.ACTION_APPROVE -> PhoneQuestions.answer(context, id, null, true)
            PhoneQuestions.ACTION_DECLINE -> PhoneQuestions.answer(context, id, null, false)
            PhoneQuestions.ACTION_SKIP -> PhoneQuestions.answer(context, id, "", null)
        }
    }
}
