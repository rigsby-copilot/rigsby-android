package com.rigsby.operator.server

import java.net.URI
import java.nio.ByteBuffer

/**
 * Pure rules for the phone's connection to the Rigsby server (no Android types, unit-tested on the JVM).
 * The server side is server/rigsby_server/phone_link.py.
 *
 *   server -> phone   {"id", "path", "v", "ts", "nonce", "ct"}          a sealed command
 *   phone -> server   {"id", "v", "nonce", "ct"}                        a sealed JSON response
 *                     {"id", "error": {"code", "message"}}              rejected before authentication
 *                     binary: u16 id_len || id || nonce || ct          a sealed binary response
 */
object ServerProtocol {
    const val ROLE = "phone"
    const val PATH = "/ws/phone"
    const val PING_SECONDS = 25L
    const val MAX_BACKOFF_MS = 60_000L

    /**
     * `https://host`, `wss://host`, `host:8770` -> the server's base WebSocket URL with no trailing
     * slash, or null when it is not a usable URL. Query strings, fragments and user info are refused.
     */
    /**
     * A server the user typed at sign-in, like `rigsby setup --server` on a laptop: https://host,
     * wss://host or a bare host (-> wss://host), with an optional :port. Plain http:// / ws:// only for
     * this device or a private network, since the sign-in code crosses the connection. Throws
     * IllegalArgumentException with a message for people. Never looks the host up (no DNS).
     */
    fun cleanServerUrl(input: String?): String {
        val raw = input?.trim().orEmpty()
        require(raw.isNotEmpty()) { "Enter your Rigsby server's address, e.g. https://rigsby.example.com" }
        val url = normalizeUrl(if (raw.contains("://")) raw else "wss://$raw")
            ?: throw IllegalArgumentException("$raw isn't a server address; use e.g. https://rigsby.example.com")
        val uri = URI(url)
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") {
            "$raw isn't a server address; leave out the path (e.g. https://rigsby.example.com)"
        }
        require(url.startsWith("wss://") || isLocalHost(uri.host)) {
            "Use https:// for a server on the internet; plain http:// is only for your own network."
        }
        return url
    }

    /** localhost, *.local, loopback and private IPv4 ranges, or IPv6 loopback / unique-local. */
    fun isLocalHost(host: String?): Boolean {
        val h = host?.trim()?.trim('[', ']')?.lowercase() ?: return false
        if (h == "localhost" || h.endsWith(".local")) return true
        val v4 = h.split('.')
        if (v4.size == 4 && v4.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            val (a, b) = v4[0].toInt() to v4[1].toInt()
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
        }
        return h == "::1" || h.startsWith("fc") || h.startsWith("fd")
    }

    fun normalizeUrl(input: String?): String? {
        val raw = input?.trim() ?: return null
        if (raw.isEmpty()) return null
        // Map the scheme before trimming slashes, so a bare "wss://" is not read as a host.
        var text = when {
            raw.startsWith("https://", ignoreCase = true) -> "wss://" + raw.substring(8)
            raw.startsWith("http://", ignoreCase = true) -> "ws://" + raw.substring(7)
            raw.startsWith("wss://", ignoreCase = true) || raw.startsWith("ws://", ignoreCase = true) -> raw
            raw.contains("://") -> return null
            else -> "ws://$raw"
        }.trimEnd('/')
        for (suffix in listOf("/ws/phone", "/ws/laptop")) {
            if (text.endsWith(suffix)) text = text.removeSuffix(suffix)
        }
        val uri = try { URI(text) } catch (e: Exception) { return null }
        if (uri.host.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) {
            return null
        }
        return text
    }

    /** The frame carrying a sealed binary response (e.g. a screenshot) for request [id]. */
    fun binaryFrame(id: String, sealed: ByteArray): ByteArray {
        val idBytes = id.toByteArray(Charsets.UTF_8)
        require(idBytes.size <= 0xFFFF) { "request id too long" }
        return ByteBuffer.allocate(2 + idBytes.size + sealed.size)
            .putShort(idBytes.size.toShort())
            .put(idBytes)
            .put(sealed)
            .array()
    }

    /** 1 s, 2 s, 4 s … capped at a minute, after [failures] failed attempts in a row (>= 1). */
    fun backoffMs(failures: Int): Long {
        val shift = (failures - 1).coerceIn(0, 6)
        return (1_000L shl shift).coerceAtMost(MAX_BACKOFF_MS)
    }
}
