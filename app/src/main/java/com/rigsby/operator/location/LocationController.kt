package com.rigsby.operator.location

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.server.OperatorLog
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Starts and stops location recording; shared by the HTTP routes and the phone UI.
 * Generic: it records fixes into [LocationStore] and knows nothing about who consumes them.
 *
 * State: the active session is the row in `sessions` with `stopped_at IS NULL` (durable).
 * It is "recording" only while [LocationRecorderService] is running and receiving updates; if the
 * service dies without a stop (process killed, Android refused a restart) the session stays active
 * but interrupted, and the next start without a different session id resumes it.
 */
object LocationController {
    enum class Permission(val wire: String) { GRANTED("granted"), COARSE_ONLY("coarse_only"), DENIED("denied") }

    private const val START_WAIT_MS = 8_000L

    /** Completed by the service once a start attempt succeeds (null) or fails (error code). */
    @Volatile
    internal var pendingStart: CompletableFuture<String?>? = null

    fun permission(context: Context): Permission = when {
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) -> Permission.GRANTED
        granted(context, Manifest.permission.ACCESS_COARSE_LOCATION) -> Permission.COARSE_ONLY
        else -> Permission.DENIED
    }

    /** The provider to record from: GPS (needs fine), else fused (API 31+), else network; null if none is enabled. */
    fun chooseProvider(context: Context): String? {
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val candidates = buildList {
            if (permission(context) == Permission.GRANTED) add(LocationManager.GPS_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        return candidates.firstOrNull { name ->
            try { lm.isProviderEnabled(name) } catch (e: Exception) { false }
        }
    }

    fun isRecording(context: Context): Boolean =
        LocationRecorderService.running && LocationStore.get(context).activeSession() != null

    /**
     * Starts (or resumes) recording. When [awaitService] is true (HTTP routes, never the main
     * thread) it waits for the service to confirm, so a refused background start is reported as
     * `start_from_phone`. Returns the active session.
     */
    @Synchronized
    fun start(
        context: Context,
        requestedSessionId: String?,
        intervalMs: Long,
        minDistanceM: Double,
        awaitService: Boolean,
    ): RecordingSession {
        val app = context.applicationContext
        val store = LocationStore.get(app)
        if (permission(app) == Permission.DENIED) {
            throw ApiException("location_permission_denied", "Location permission is not granted; tap Allow location on the phone")
        }
        val active = store.activeSession()
        if (active != null && LocationRecorderService.running) {
            if (requestedSessionId == null || requestedSessionId == active.sessionId) return active
            throw ApiException(
                "already_recording",
                "Already recording session ${active.sessionId}; stop it before starting ${requestedSessionId}",
            )
        }
        if (chooseProvider(app) == null) {
            throw ApiException("location_disabled", "Location is turned off on the phone")
        }

        val sessionId = requestedSessionId ?: active?.sessionId ?: UUID.randomUUID().toString()
        val resumed = active?.sessionId == sessionId || store.session(sessionId) != null
        val session = store.openSession(sessionId, intervalMs, minDistanceM, System.currentTimeMillis())

        val future = CompletableFuture<String?>()
        pendingStart = future
        try {
            app.startForegroundService(Intent(app, LocationRecorderService::class.java).setAction(LocationRecorderService.ACTION_START))
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (API 31+, app in background) or SecurityException.
            pendingStart = null
            OperatorLog.add("Location recording could not start from the background (${e.javaClass.simpleName})")
            throw startFromPhone()
        }
        if (awaitService) {
            val error = try {
                future.get(START_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                if (LocationRecorderService.running) null else "start_from_phone"
            } finally {
                pendingStart = null
            }
            when (error) {
                null -> Unit
                "location_permission_denied" ->
                    throw ApiException("location_permission_denied", "Location permission is not granted; tap Allow location on the phone")
                "location_disabled" -> throw ApiException("location_disabled", "Location is turned off on the phone")
                else -> throw startFromPhone()
            }
        }
        OperatorLog.add(
            "Location recording ${if (resumed) "resumed" else "started"} " +
                "(session ${LocationProtocol.shortId(sessionId)}, every ${intervalMs} ms)",
        )
        return session
    }

    /** Stops recording and closes the active session. Returns it, or null if nothing was active. */
    @Synchronized
    fun stop(context: Context): RecordingSession? {
        val app = context.applicationContext
        val store = LocationStore.get(app)
        app.stopService(Intent(app, LocationRecorderService::class.java))
        val active = store.activeSession() ?: return null
        store.stopSession(active.sessionId, System.currentTimeMillis())
        OperatorLog.add("Location recording stopped (session ${LocationProtocol.shortId(active.sessionId)})")
        return store.session(active.sessionId)
    }

    private fun startFromPhone() = ApiException(
        "start_from_phone",
        "Android did not allow location recording to start in the background; tap Start recording in the Rigsby Operator app on the phone",
    )

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
