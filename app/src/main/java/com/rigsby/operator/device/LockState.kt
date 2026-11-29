package com.rigsby.operator.device

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.input.LockScreenUnlocker
import com.rigsby.operator.security.UnlockPatternStore
import org.json.JSONObject

object LockState {
    fun collect(context: Context): JSONObject {
        val promptApp = RigsbyAccessibilityService.instance?.let { service ->
            LockScreenUnlocker(service, UnlockPatternStore.get(context)).appUnderPrompt()
        }
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val store = UnlockPatternStore.get(context)
        return JSONObject()
            .put("locked", keyguard.isKeyguardLocked)
            .put("secure", keyguard.isDeviceSecure)
            .put("screen_on", power.isInteractive)
            .put("pattern_saved", store.isSaved())
            .put("pattern_paused", store.isPaused())
            // An unlock prompt over an app: which app. Any app may get the pattern, approved on the laptop each time;
            // app_prompt_allowed stays for servers that still check it.
            .put("app_prompt", promptApp ?: JSONObject.NULL)
            .put("app_prompt_allowed", promptApp != null)
            .put("recent_apps", org.json.JSONArray(RigsbyAccessibilityService.recentForegroundApps()))
    }
}
