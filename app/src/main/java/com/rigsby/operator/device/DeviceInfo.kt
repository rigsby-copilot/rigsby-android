package com.rigsby.operator.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import com.rigsby.operator.BuildConfigValues
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import org.json.JSONObject

data class ScreenSize(val width: Int, val height: Int, val densityDpi: Int, val rotation: Int)

object DeviceInfo {

    /** Physical pixel size of the default display in its current rotation (the gesture coordinate space). */
    @Suppress("DEPRECATION")
    fun screenSize(context: Context): ScreenSize {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        return ScreenSize(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, display.rotation * 90)
    }

    fun collect(context: Context): JSONObject {
        val screen = screenSize(context)
        val battery = context.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("android_version", Build.VERSION.RELEASE)
            put("sdk_int", Build.VERSION.SDK_INT)
            put("operator_version", BuildConfigValues.VERSION)
            put(
                "screen",
                JSONObject()
                    .put("width", screen.width)
                    .put("height", screen.height)
                    .put("density_dpi", screen.densityDpi)
                    .put("rotation", screen.rotation),
            )
            put("accessibility_connected", RigsbyAccessibilityService.instance != null)
            put("screenshot_supported", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            put("text_submit_supported", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            if (battery != null && battery >= 0) put("battery_percent", battery)
            put("timestamp_ms", System.currentTimeMillis())
        }
    }
}
