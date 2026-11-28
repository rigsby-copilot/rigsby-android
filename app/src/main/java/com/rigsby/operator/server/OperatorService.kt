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
import com.rigsby.operator.MainActivity

/**
 * Foreground service holding the connection to the Rigsby server ([ServerLink]), so the operator
 * keeps answering while the user (or the agent) switches apps or locks the screen.
 */
class OperatorService : Service() {
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        if (link == null) {
            link = ServerLink(applicationContext).also { it.start() }
            acquireWifiLock()
            running = true
            startedAtMs = System.currentTimeMillis()
            OperatorLog.add("Rigsby started")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        link?.stop()
        link = null
        wifiLock?.takeIf { it.isHeld }?.release()
        running = false
        OperatorLog.add("Rigsby stopped")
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
        val sendClipboard = PendingIntent.getActivity(
            this, 2,
            Intent(this, com.rigsby.operator.clipboard.SendClipboardActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val speak = PendingIntent.getActivity(
            this, 3,
            Intent(this, com.rigsby.operator.voice.VoiceCommandActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Rigsby is running")
            .setContentText("Your Rigsby server can control this phone")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Speak", speak).build())
            .addAction(Notification.Action.Builder(null, "Send clipboard", sendClipboard).build())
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
        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        var startedAtMs: Long = 0
            private set

        /** The live connection while the service runs; the screen asks it to reconnect after changes. */
        @Volatile
        var link: ServerLink? = null
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, OperatorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OperatorService::class.java))
        }
    }
}
