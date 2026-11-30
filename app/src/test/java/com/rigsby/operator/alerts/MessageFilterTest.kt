package com.rigsby.operator.alerts

import android.app.Notification
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageFilterTest {
    private val messaging = "android.app.Notification\$MessagingStyle"

    @Test
    fun aChatAsWhatsAppPostsIt() {
        assertTrue(MessageFilter.isMessage(0, null, messaging))
        assertTrue(MessageFilter.isMessage(Notification.FLAG_ONLY_ALERT_ONCE, null, messaging))
    }

    @Test
    fun aNotificationMarkedAsAMessage() {
        assertTrue(MessageFilter.isMessage(0, Notification.CATEGORY_MESSAGE, null))
    }

    @Test
    fun summariesCallsAndOtherNotificationsAreNot() {
        assertFalse(
            MessageFilter.isMessage(
                Notification.FLAG_GROUP_SUMMARY, Notification.CATEGORY_MESSAGE, "android.app.Notification\$InboxStyle",
            ),
        )
        assertFalse(MessageFilter.isMessage(Notification.FLAG_ONGOING_EVENT, null, messaging))
        assertFalse(MessageFilter.isMessage(0, Notification.CATEGORY_CALL, messaging))
        assertFalse(MessageFilter.isMessage(0, null, null))
        assertFalse(MessageFilter.isMessage(0, null, "android.app.Notification\$BigTextStyle"))
    }
}
