package com.rigsby.operator.alerts

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService

/**
 * Tells the user's laptops that a WhatsApp message arrived while the phone is locked or its screen is off.
 * Off until the user turns on notification access. Only the fact is sent, as a nudge with no content: never
 * the sender, the text or anything else in the notification. Other apps' notifications are ignored.
 */
class WhatsAppAlertService : NotificationListenerService() {
    private val gate = MessageGate()

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        if (sbn.packageName !in PACKAGES || !isMessage(sbn.notification) || isSilent(sbn.key, rankingMap)) return
        val time = sbn.notification.`when`.takeIf { it > 0 } ?: sbn.postTime
        if (!gate.accept(sbn.key, time, SystemClock.elapsedRealtime(), away())) return
        if (OperatorService.link?.nudge(EVENT) == true) {
            OperatorLog.add("Told your laptops about a new WhatsApp message")
        } else {
            gate.notSent()
        }
    }

    private fun isMessage(n: Notification): Boolean {
        val skipped = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT
        return n.flags and skipped == 0 && n.category == Notification.CATEGORY_MESSAGE
    }

    /** Muted chats and silenced channels. */
    private fun isSilent(key: String, rankingMap: RankingMap): Boolean {
        val ranking = Ranking()
        return rankingMap.getRanking(key, ranking) && ranking.importance < NotificationManager.IMPORTANCE_DEFAULT
    }

    private fun away(): Boolean =
        getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !getSystemService(PowerManager::class.java).isInteractive

    companion object {
        const val EVENT = "whatsapp_message"
        private val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

        fun isAllowed(context: Context): Boolean {
            val me = ComponentName(context, WhatsAppAlertService::class.java)
            return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                .split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
