package com.rigsby.operator.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == SYSTEM_UI) return
        // Only app screens count (not the keyboard, toasts or system overlays). An activity is
        // recognised from its class name, which avoids racing the window list as it updates.
        if (isActivity(pkg, event.className?.toString()) ||
            windows.firstOrNull { it.id == event.windowId }?.type == AccessibilityWindowInfo.TYPE_APPLICATION
        ) {
            rememberForeground(pkg)
        }
    }

    private fun isActivity(pkg: String, className: String?): Boolean {
        if (className.isNullOrEmpty()) return false
        return try {
            packageManager.getActivityInfo(ComponentName(pkg, className), 0)
            true
        } catch (e: Exception) {
            false
        }
    }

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
        private const val SYSTEM_UI = "com.android.systemui"

        @Volatile
        var instance: RigsbyAccessibilityService? = null
            private set

        private const val RECENT_APPS = 5
        private val recentApps = ArrayDeque<String>()

        @Synchronized
        private fun rememberForeground(pkg: String) {
            recentApps.remove(pkg)
            recentApps.addFirst(pkg)
            while (recentApps.size > RECENT_APPS) recentApps.removeLast()
        }

        /**
         * The most recent foreground app not in [excluding]. Used to tell which app a system or
         * vendor prompt (e.g. Samsung's biometric app) was shown for: the prompt host is excluded.
         */
        @Synchronized
        fun recentForegroundApp(excluding: Set<String>): String? = recentApps.firstOrNull { it !in excluding }

        @Synchronized
        fun recentForegroundApps(): List<String> = recentApps.toList()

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
