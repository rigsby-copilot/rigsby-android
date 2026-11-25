package com.rigsby.operator.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import com.rigsby.operator.BuildConfigValues
import com.rigsby.operator.MainActivity
import java.io.IOException

/**
 * Foreground service hosting the HTTP server, so the operator keeps answering while the
 * user (or the agent) switches to other apps.
 */
class OperatorService : Service() {
    private var server: OperatorServer? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        if (server == null) {
            try {
                server = OperatorServer(applicationContext).also { it.start(SOCKET_TIMEOUT_MS, false) }
                acquireWifiLock()
                running = true
                OperatorLog.add("Server listening on port ${BuildConfigValues.PORT}")
            } catch (e: IOException) {
                OperatorLog.add("Server failed to start: ${e.message}")
                running = false
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        wifiLock?.takeIf { it.isHeld }?.release()
        running = false
        OperatorLog.add("Server stopped")
        super.onDestroy()
    }

    private fun goForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Rigsby operator", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OperatorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Rigsby operator is running")
            .setContentText("Your paired laptop can control this phone")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifi.createWifiLock(mode, "rigsby:operator").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    companion object {
        private const val CHANNEL_ID = "rigsby_operator"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.rigsby.operator.STOP"
        private const val SOCKET_TIMEOUT_MS = 30_000

        @Volatile
        var running: Boolean = false
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, OperatorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OperatorService::class.java))
        }
    }
}
