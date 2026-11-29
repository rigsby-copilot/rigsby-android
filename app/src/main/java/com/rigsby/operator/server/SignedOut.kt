package com.rigsby.operator.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.rigsby.operator.MainActivity
import com.rigsby.operator.security.PairingStore

/**
 * The server signed this phone out (its email is no longer on the allowlist). Like Sign out in the
 * app: the key is deleted and Rigsby stops. This phone's memory replica and the rest stay, and the user
 * is told why.
 */
object SignedOut {
    private const val CHANNEL_ID = "rigsby-account"
    private const val NOTIFICATION_ID = 4711

    fun handle(context: Context, reason: String) {
        val app = context.applicationContext
        val message = reason.ifBlank { "The Rigsby server signed this phone out." }
        notify(app, message)
        OperatorLog.add("Signed out by the server")
        // After the reply has gone back to the server.
        Handler(Looper.getMainLooper()).postDelayed({
            PairingStore.get(app).unpair()
            OperatorService.stop(app)
        }, 800)
    }

    private fun notify(app: Context, message: String) {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Rigsby account", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Sign-in changes, e.g. the server signing this phone out"
            },
        )
        val open = PendingIntent.getActivity(
            app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(app, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Rigsby signed you out")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}
