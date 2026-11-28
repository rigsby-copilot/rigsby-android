package com.rigsby.operator.location

import android.content.Context
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.models.requireLong
import org.json.JSONArray
import org.json.JSONObject

/** JSON handlers for POST /location/{start,stop,status,fetch,ack}. Timestamps are ISO-8601 UTC strings. */
object LocationApi {

    fun start(context: Context, req: JSONObject): JSONObject {
        val session = LocationController.start(
            context,
            requestedSessionId = LocationProtocol.normalizeSessionId(req.optString("session_id", "").takeIf { req.has("session_id") && !req.isNull("session_id") }),
            intervalMs = LocationProtocol.clampInterval(req.optNumber("interval_ms")?.toLong()),
            minDistanceM = LocationProtocol.clampMinDistance(req.optNumber("min_distance_m")?.toDouble()),
            awaitService = true,
        )
        return JSONObject()
            .put("session_id", session.sessionId)
            .put("started_at", LocationProtocol.iso(session.startedAt))
            .put("recording", true)
    }

    fun stop(context: Context): JSONObject {
        val session = LocationController.stop(context)
        return JSONObject()
            .put("session_id", session?.sessionId ?: JSONObject.NULL)
            .put("stopped_at", session?.stoppedAt?.let { LocationProtocol.iso(it) } ?: JSONObject.NULL)
            .put("buffered", LocationStore.get(context).count())
    }

    fun status(context: Context): JSONObject {
        val store = LocationStore.get(context)
        val active = store.activeSession()
        val recording = active != null && LocationRecorderService.running
        val (oldest, newest) = store.seqRange()
        val lastFix = store.newestFix() ?: LocationRecorderService.lastFix
        return JSONObject()
            .put("recording", recording)
            .put("session_id", active?.sessionId ?: JSONObject.NULL)
            .put("started_at", active?.let { LocationProtocol.iso(it.startedAt) } ?: JSONObject.NULL)
            .put("buffered", store.count())
            .put("oldest_seq", oldest ?: JSONObject.NULL)
            .put("newest_seq", newest ?: JSONObject.NULL)
            .put("last_fix", lastFix?.let { fixJson(it) } ?: JSONObject.NULL)
            .put("permission", LocationController.permission(context).wire)
            .put("provider_enabled", LocationController.chooseProvider(context) != null)
            .put("sessions", sessionsJson(store.sessions(), active?.sessionId, recording))
    }

    fun fetch(context: Context, req: JSONObject): JSONObject {
        val store = LocationStore.get(context)
        val afterSeq = LocationProtocol.clampAfterSeq(req.optNumber("after_seq")?.toLong())
        val limit = LocationProtocol.clampLimit(req.optNumber("limit")?.toLong())
        val rows = store.fixesAfter(afterSeq, limit + 1)
        val fixes = JSONArray()
        var bytes = 0
        var taken = 0
        for (fix in rows.take(limit)) {
            val json = fixJson(fix)
            val size = json.toString().length + 1
            if (taken > 0 && bytes + size > LocationProtocol.MAX_FETCH_BYTES) break
            fixes.put(json)
            bytes += size
            taken++
        }
        val active = store.activeSession()
        val recording = active != null && LocationRecorderService.running
        // Every session row still on the phone: covers all sessions referenced by the returned
        // fixes (fixes always outlive their session row) plus sessions not yet acked away.
        return JSONObject()
            .put("fixes", fixes)
            .put("has_more", rows.size > taken)
            .put("sessions", sessionsJson(store.sessions(), active?.sessionId, recording))
    }

    fun ack(context: Context, req: JSONObject): JSONObject {
        val upToSeq = req.requireLong("up_to_seq")
        val store = LocationStore.get(context)
        val deleted = store.ack(upToSeq, System.currentTimeMillis())
        return JSONObject().put("deleted", deleted).put("buffered", store.count())
    }

    private fun fixJson(fix: Fix): JSONObject = JSONObject()
        .put("seq", fix.seq)
        .put("id", fix.id)
        .put("session_id", fix.sessionId)
        .put("latitude", fix.latitude)
        .put("longitude", fix.longitude)
        .put("recorded_at", LocationProtocol.iso(fix.recordedAt))
        .put("accuracy", fix.accuracy.orNull())
        .put("speed", fix.speed.orNull())
        .put("heading", fix.heading.orNull())
        .put("altitude", fix.altitude.orNull())
        .put("provider", fix.provider ?: JSONObject.NULL)

    private fun sessionsJson(sessions: List<RecordingSession>, activeId: String?, recording: Boolean): JSONArray =
        JSONArray().apply {
            for (s in sessions) {
                put(
                    JSONObject()
                        .put("session_id", s.sessionId)
                        .put("started_at", LocationProtocol.iso(s.startedAt))
                        .put("stopped_at", s.stoppedAt?.let { LocationProtocol.iso(it) } ?: JSONObject.NULL)
                        .put("recording", recording && s.sessionId == activeId),
                )
            }
        }

    private fun Double?.orNull(): Any = if (this == null || isNaN() || isInfinite()) JSONObject.NULL else this

    /** A numeric field, or null when absent or JSON null; anything else is `invalid_request`. */
    private fun JSONObject.optNumber(name: String): Number? {
        if (!has(name) || isNull(name)) return null
        return when (val v = get(name)) {
            is Number -> v
            is String -> v.toDoubleOrNull() ?: throw ApiException("invalid_request", "Field '$name' must be a number")
            else -> throw ApiException("invalid_request", "Field '$name' must be a number")
        }
    }
}
