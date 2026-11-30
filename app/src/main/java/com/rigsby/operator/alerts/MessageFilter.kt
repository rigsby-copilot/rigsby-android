package com.rigsby.operator.alerts

import android.app.Notification

/**
 * Whether a WhatsApp notification is a chat message. WhatsApp's chats use MessagingStyle with no category;
 * only the group summary says "msg", and the summary comes with the chats, so it is skipped.
 */
internal object MessageFilter {
    private const val MESSAGING_STYLE = "android.app.Notification\$MessagingStyle"

    fun isMessage(flags: Int, category: String?, template: String?): Boolean {
        if (flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) != 0) return false
        return category == Notification.CATEGORY_MESSAGE || (category == null && template == MESSAGING_STYLE)
    }
}
