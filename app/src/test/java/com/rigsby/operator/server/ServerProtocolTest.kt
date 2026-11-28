package com.rigsby.operator.server

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerProtocolTest {
    @Test
    fun normalizesServerUrls() {
        assertEquals("wss://rigsby.example.com", ServerProtocol.normalizeUrl(" https://rigsby.example.com/ "))
        assertEquals("ws://192.168.1.5:8770", ServerProtocol.normalizeUrl("http://192.168.1.5:8770"))
        assertEquals("ws://192.168.1.5:8770", ServerProtocol.normalizeUrl("192.168.1.5:8770"))
        assertEquals("wss://r.example.com", ServerProtocol.normalizeUrl("wss://r.example.com/ws/phone"))
        assertEquals("ws://10.0.2.2:8770", ServerProtocol.normalizeUrl("ws://10.0.2.2:8770"))
        assertNull(ServerProtocol.normalizeUrl(null))
        assertNull(ServerProtocol.normalizeUrl("  "))
        assertNull(ServerProtocol.normalizeUrl("ftp://host"))
        assertNull(ServerProtocol.normalizeUrl("wss://host/?token=x"))
        assertNull(ServerProtocol.normalizeUrl("wss://user:pw@host"))
        assertNull(ServerProtocol.normalizeUrl("wss://"))
    }

    @Test
    fun binaryFramesCarryTheRequestId() {
        val frame = ServerProtocol.binaryFrame("req_abc", byteArrayOf(9, 8, 7))
        // u16 big-endian length, the id, then the sealed bytes (matches phone_link.py's struct ">H").
        assertArrayEquals(byteArrayOf(0, 7) + "req_abc".toByteArray() + byteArrayOf(9, 8, 7), frame)
    }

    @Test
    fun backsOffToAMinute() {
        assertEquals(1_000L, ServerProtocol.backoffMs(1))
        assertEquals(2_000L, ServerProtocol.backoffMs(2))
        assertEquals(32_000L, ServerProtocol.backoffMs(6))
        assertEquals(60_000L, ServerProtocol.backoffMs(7))
        assertEquals(60_000L, ServerProtocol.backoffMs(100))
    }
}
