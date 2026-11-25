package com.rigsby.operator.server

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/** Small in-memory activity log shown in the app so the user can see what the laptop is doing. */
object OperatorLog {
    private const val MAX = 40
    private val entries = ArrayDeque<String>()
    private val format = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var lastRequestAtMs: Long = 0
        private set

    @Synchronized
    fun add(message: String) {
        entries.addFirst("${format.format(Date())}  $message")
        while (entries.size > MAX) entries.removeLast()
    }

    fun markRequest() {
        lastRequestAtMs = System.currentTimeMillis()
    }

    @Synchronized
    fun snapshot(): List<String> = entries.toList()
}
