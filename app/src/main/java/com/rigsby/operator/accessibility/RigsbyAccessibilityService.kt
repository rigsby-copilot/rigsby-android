package com.rigsby.operator.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.server.OperatorLog

/**
 * The phone's hands and eyes. Holds no logic of its own: the HTTP routes call into it
 * through [instance] to dispatch gestures, read the UI tree and take screenshots.
 */
class RigsbyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        synchronized(Companion) { instance = this }
        OperatorLog.add("Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearIfCurrent()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearIfCurrent()
        super.onDestroy()
    }

    /** On a rebind the old instance can be torn down after the new one connected; don't clobber it. */
    private fun clearIfCurrent() {
        synchronized(Companion) {
            if (instance === this) {
                instance = null
                OperatorLog.add("Accessibility service disconnected")
            }
        }
    }

    companion object {
        @Volatile
        var instance: RigsbyAccessibilityService? = null
            private set

        fun require(): RigsbyAccessibilityService =
            instance ?: throw ApiException(
                "accessibility_disabled",
                "The Rigsby accessibility service is not enabled on the phone",
            )

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, RigsbyAccessibilityService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
