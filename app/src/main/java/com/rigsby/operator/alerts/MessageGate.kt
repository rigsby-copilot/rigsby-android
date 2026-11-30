package com.rigsby.operator.alerts

/**
 * Decides which WhatsApp notifications are worth telling the laptop about: a message newer than the last one
 * in that chat (WhatsApp re-posts notifications without a new message), at most one per [quietMs].
 */
internal class MessageGate(private val quietMs: Long = 30_000, private val maxChats: Int = 200) {
    private val newest = LinkedHashMap<String, Long>()
    private var alertedAt: Long? = null

    @Synchronized
    fun accept(chat: String, messageTime: Long, nowMs: Long, away: Boolean): Boolean {
        if (messageTime <= (newest[chat] ?: Long.MIN_VALUE)) return false
        newest.remove(chat)
        newest[chat] = messageTime
        while (newest.size > maxChats) newest.remove(newest.keys.first())
        if (!away) return false
        if (alertedAt?.let { nowMs - it < quietMs } == true) return false
        alertedAt = nowMs
        return true
    }

    /** The alert didn't go out (no connection): the next message may try at once. */
    @Synchronized
    fun notSent() {
        alertedAt = null
    }
}
