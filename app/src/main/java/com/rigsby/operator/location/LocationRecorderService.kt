package com.rigsby.operator.location

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.HandlerThread
import android.os.IBinder
import com.rigsby.operator.MainActivity
import com.rigsby.operator.server.OperatorLog

/**
 * Foreground service (type `location`) that writes every location update into [LocationStore]
 * for the active session. It keeps running with the screen locked; it holds no wakelock (the
 * location FGS keeps GPS delivery going). Restarted by Android (START_STICKY) it resumes the
 * active session if one was not stopped. Never logs coordinates.
 */
class LocationRecorderService : Service() {
    private lateinit var store: LocationStore
    private var thread: HandlerThread? = null
    private var listening = false
    private var sessionId: String? = null
    private var lastNotifyMs = 0L

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val id = sessionId ?: return
            try {
                val fix = store.insert(id, location)
                lastFix = fix
                val now = System.currentTimeMillis()
                if (now - lastNotifyMs >= NOTIFY_EVERY_MS) {
                    lastNotifyMs = now
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
                }
            } catch (e: Exception) {
                OperatorLog.add("Location fix not saved: ${e.javaClass.simpleName}")
            }
        }

        // Overridden explicitly: before API 30 these are abstract and the framework calls them.
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) {
            OperatorLog.add("Location provider $provider turned off; recording paused until it is back")
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = LocationStore.get(this)
        thread = HandlerThread("rigsby-location").also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Off the main thread: LocationController may be waiting on this service to confirm a start.
            Thread { LocationController.stop(applicationContext) }.start()
            return START_NOT_STICKY
        }
        // ACTION_START from LocationController, or null when Android restarts the sticky service.
        val session = store.activeSession()
        val error = startRecording(session)
        LocationController.pendingStart?.complete(error)
        if (error != null) {
            running = false
            if (intent == null && error != "no_session") {
                OperatorLog.add("Location recording could not resume after a restart ($error); tap Start recording")
            }
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /** Returns null on success or an error code. Always calls startForeground first when possible. */
    private fun startRecording(session: RecordingSession?): String? {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification(session), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification(session))
            }
        } catch (e: Exception) {
            // API 31+: ForegroundServiceStartNotAllowedException; API 34+: SecurityException when the
            // app is not in a state that may use location (started from the background).
            return "start_from_phone"
        }
        if (session == null) return "no_session"
        if (LocationController.permission(this) == LocationController.Permission.DENIED) return "location_permission_denied"
        val provider = LocationController.chooseProvider(this) ?: return "location_disabled"
        val lm = getSystemService(LocationManager::class.java) ?: return "location_disabled"
        try {
            if (listening) lm.removeUpdates(listener)
            sessionId = session.sessionId
            lm.requestLocationUpdates(
                provider, session.intervalMs, session.minDistanceM.toFloat(), listener, thread!!.looper,
            )
            listening = true
        } catch (e: SecurityException) {
            listening = false
            return "start_from_phone"
        }
        running = true
        return null
    }

    override fun onDestroy() {
        if (listening) {
            try { getSystemService(LocationManager::class.java)?.removeUpdates(listener) } catch (e: Exception) { }
            listening = false
        }
        thread?.quitSafely()
        thread = null
        running = false
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun notification(session: RecordingSession? = store.activeSession()): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Location recording", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, LocationRecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val count = try { store.count() } catch (e: Exception) { 0 }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Recording location · $count fixes buffered")
            .setContentText(session?.let { "Session ${LocationProtocol.shortId(it.sessionId)}" } ?: "Starting…")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.rigsby.operator.location.START"
        const val ACTION_STOP = "com.rigsby.operator.location.STOP"
        private const val CHANNEL_ID = "rigsby_location"
        private const val NOTIFICATION_ID = 2
        private const val NOTIFY_EVERY_MS = 3_000L

        /** True while updates are being requested for the active session. */
        @Volatile
        var running: Boolean = false
            private set

        /** The most recent fix recorded by this process (also kept after it is acked). */
        @Volatile
        var lastFix: Fix? = null
            private set
    }
}
