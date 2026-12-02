package com.rigsby.operator.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.rigsby.operator.MainActivity

/**
 * Runs only while the phone signs in, so its connection to the server survives the user leaving the app to
 * read the emailed code. Android 15 cuts the network of apps in the background and aborts their open sockets
 * ("Software caused connection abort"), and a sign-in's code is valid only on the connection that asked for it.
 * The service does no work itself: being in the foreground is what keeps the app's network.
 */
class SignInService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Signing in", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Signing in to Rigsby")
            .setContentText("Waiting for the code from your email. Tap to enter it.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "rigsby_sign_in"
        private const val NOTIFICATION_ID = 3

        /** Call while the app is in the foreground (Android refuses to start a foreground service otherwise). */
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, SignInService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SignInService::class.java))
        }
    }
}
