package com.rigsby.operator.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocationProtocolTest {
    @Test
    fun clampsInterval() {
        assertEquals(1_000L, LocationProtocol.clampInterval(null))
        assertEquals(500L, LocationProtocol.clampInterval(1))
        assertEquals(500L, LocationProtocol.clampInterval(-5))
        assertEquals(2_500L, LocationProtocol.clampInterval(2_500))
        assertEquals(60_000L, LocationProtocol.clampInterval(3_600_000))
    }

    @Test
    fun clampsMinDistance() {
        assertEquals(0.0, LocationProtocol.clampMinDistance(null), 0.0)
        assertEquals(0.0, LocationProtocol.clampMinDistance(Double.NaN), 0.0)
        assertEquals(0.0, LocationProtocol.clampMinDistance(-3.0), 0.0)
        assertEquals(12.5, LocationProtocol.clampMinDistance(12.5), 0.0)
        assertEquals(100.0, LocationProtocol.clampMinDistance(1e6), 0.0)
    }

    @Test
    fun clampsFetchParams() {
        assertEquals(500, LocationProtocol.clampLimit(null))
        assertEquals(1, LocationProtocol.clampLimit(0))
        assertEquals(2_000, LocationProtocol.clampLimit(10_000))
        assertEquals(0L, LocationProtocol.clampAfterSeq(null))
        assertEquals(0L, LocationProtocol.clampAfterSeq(-1))
        assertEquals(42L, LocationProtocol.clampAfterSeq(42))
    }

    @Test
    fun validatesSessionIds() {
        assertEquals("ride_2026-11-28", LocationProtocol.normalizeSessionId("ride_2026-11-28"))
        assertEquals("a".repeat(64), LocationProtocol.normalizeSessionId("a".repeat(64)))
        assertNull(LocationProtocol.normalizeSessionId(null))
        assertNull(LocationProtocol.normalizeSessionId(""))
        assertNull(LocationProtocol.normalizeSessionId("a".repeat(65)))
        assertNull(LocationProtocol.normalizeSessionId("has space"))
        assertNull(LocationProtocol.normalizeSessionId("ride/1"))
        assertNull(LocationProtocol.normalizeSessionId("ride\n"))
    }

    @Test
    fun formatsIsoUtcWithMillis() {
        assertEquals("2026-11-28T10:00:00.123Z", LocationProtocol.iso(1795860000123L))
        assertEquals("1970-01-01T00:00:00.000Z", LocationProtocol.iso(0L))
    }

    @Test
    fun shortensSessionIds() {
        assertEquals("1234abcd", LocationProtocol.shortId("1234abcd-0000-4000-8000-000000000000"))
        assertEquals("abc", LocationProtocol.shortId("abc"))
    }
}
