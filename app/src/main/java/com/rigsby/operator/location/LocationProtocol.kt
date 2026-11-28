package com.rigsby.operator.location

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Pure request-parameter rules for the /location/\* routes (no Android types, unit-tested on the JVM).
 * Out-of-range numbers are clamped, never rejected.
 */
object LocationProtocol {
    const val DEFAULT_INTERVAL_MS = 1_000L
    const val MIN_INTERVAL_MS = 500L
    const val MAX_INTERVAL_MS = 60_000L

    const val DEFAULT_MIN_DISTANCE_M = 0.0
    const val MAX_MIN_DISTANCE_M = 100.0

    const val DEFAULT_FETCH_LIMIT = 500
    const val MAX_FETCH_LIMIT = 2_000

    /**
     * Upper bound on the serialized fixes in one /location/fetch response (before sealing and base64).
     * 2000 fixes with UUID session ids are ~650 KiB, so this rarely binds; when it does the response
     * carries fewer than `limit` fixes and `has_more: true`.
     */
    const val MAX_FETCH_BYTES = 768 * 1024

    /** Stopped sessions with no remaining fixes are kept this long so the laptop can see the stop time. */
    const val STOPPED_SESSION_RETENTION_MS = 60 * 60 * 1000L

    private val SESSION_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun clampInterval(value: Long?): Long =
        (value ?: DEFAULT_INTERVAL_MS).coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    fun clampMinDistance(value: Double?): Double =
        if (value == null || value.isNaN()) DEFAULT_MIN_DISTANCE_M else value.coerceIn(0.0, MAX_MIN_DISTANCE_M)

    fun clampLimit(value: Long?): Int =
        (value ?: DEFAULT_FETCH_LIMIT.toLong()).coerceIn(1L, MAX_FETCH_LIMIT.toLong()).toInt()

    fun clampAfterSeq(value: Long?): Long = (value ?: 0L).coerceAtLeast(0L)

    /** A requested session id, or null when it is missing, empty or not `^[A-Za-z0-9_-]{1,64}$`. */
    fun normalizeSessionId(value: String?): String? = value?.takeIf { SESSION_ID.matches(it) }

    /** ISO-8601 UTC with milliseconds, e.g. `2026-11-28T10:00:00.123Z`. */
    fun iso(epochMs: Long): String = ISO.format(Instant.ofEpochMilli(epochMs))

    /** First 8 characters of a session id, for logs and the phone UI. */
    fun shortId(sessionId: String): String = sessionId.take(8)
}
