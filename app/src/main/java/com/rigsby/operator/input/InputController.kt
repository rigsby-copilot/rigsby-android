package com.rigsby.operator.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import com.rigsby.operator.device.DeviceInfo
import com.rigsby.operator.models.ApiException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Generic input primitives. Coordinates are physical screen pixels. */
class InputController(private val service: AccessibilityService) {

    fun tap(x: Int, y: Int, durationMs: Long = 60) {
        validatePoint(x, y)
        validateDuration(durationMs)
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        dispatch(path, durationMs)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        validatePoint(x1, y1)
        validatePoint(x2, y2)
        validateDuration(durationMs)
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        dispatch(path, durationMs)
    }

    /** One continuous stroke through [points] (screen pixels). */
    fun drawPath(points: List<Pair<Float, Float>>, durationMs: Long) {
        require(points.size >= 2)
        points.forEach { (x, y) -> validatePoint(x.toInt(), y.toInt()) }
        validateDuration(durationMs)
        val path = Path().apply {
            moveTo(points[0].first, points[0].second)
            points.drop(1).forEach { (x, y) -> lineTo(x, y) }
        }
        dispatch(path, durationMs)
    }

    /** Two quick taps at one point, sent as one gesture so apps see a double tap. */
    fun doubleTap(x: Int, y: Int) {
        validatePoint(x, y)
        val point = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(point, 0, DOUBLE_TAP_PRESS_MS))
            .addStroke(GestureDescription.StrokeDescription(point, DOUBLE_TAP_SECOND_AT_MS, DOUBLE_TAP_PRESS_MS))
            .build()
        dispatch(gesture, DOUBLE_TAP_SECOND_AT_MS + DOUBLE_TAP_PRESS_MS)
    }

    /** Turns the screen off and locks the phone, like pressing the power button (Android 9+). */
    fun lockScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            throw ApiException("unsupported", "Locking the phone needs Android 9+")
        }
        globalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "lock screen")
    }

    fun back() = globalAction(AccessibilityService.GLOBAL_ACTION_BACK, "back")

    fun home() = globalAction(AccessibilityService.GLOBAL_ACTION_HOME, "home")

    /** Opens the notification shade, like swiping down from the top (the screen is turned on first). */
    @Suppress("DEPRECATION")
    fun notifications() {
        val power = service.getSystemService(PowerManager::class.java)
        val lock = power.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "rigsby:notifications",
        )
        lock.acquire(5_000)
        if (!power.isInteractive) Thread.sleep(800)
        globalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "notifications")
    }

    /** Replaces the text of the currently focused input field. Refuses password fields. */
    fun typeText(text: String, submit: Boolean) {
        val root = service.rootInActiveWindow
            ?: throw ApiException("no_active_window", "No active window to type into")
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw ApiException("no_focused_input", "No text field is focused; tap one first")
        if (focused.isPassword) {
            throw ApiException("password_field", "Refusing to type into a password field")
        }
        if (!focused.isEditable) {
            throw ApiException("not_editable", "The focused element does not accept text")
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw ApiException("type_failed", "The field rejected the text")
        }
        if (submit) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                throw ApiException("unsupported", "Submitting with the keyboard action needs Android 11+")
            }
            if (!focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                throw ApiException("submit_failed", "Text was entered but the field did not accept the submit action")
            }
        }
    }

    private fun globalAction(action: Int, name: String) {
        if (!service.performGlobalAction(action)) {
            throw ApiException("action_failed", "The system rejected the $name action")
        }
    }

    private fun validatePoint(x: Int, y: Int) {
        val screen = DeviceInfo.screenSize(service)
        if (x < 0 || y < 0 || x >= screen.width || y >= screen.height) {
            throw ApiException(
                "invalid_coordinates",
                "($x, $y) is outside the screen (${screen.width}x${screen.height})",
            )
        }
    }

    private fun validateDuration(durationMs: Long) {
        if (durationMs !in 1..MAX_GESTURE_MS) {
            throw ApiException("invalid_duration", "duration_ms must be between 1 and $MAX_GESTURE_MS")
        }
    }

    private fun dispatch(path: Path, durationMs: Long) {
        dispatch(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build(),
            durationMs,
        )
    }

    private fun dispatch(gesture: GestureDescription, durationMs: Long) {
        val done = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val accepted = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    completed.set(true)
                    done.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    done.countDown()
                }
            },
            null,
        )
        if (!accepted) throw ApiException("gesture_rejected", "The system rejected the gesture")
        if (!done.await(durationMs + 3_000, TimeUnit.MILLISECONDS)) {
            throw ApiException("gesture_timeout", "The gesture did not complete in time")
        }
        if (!completed.get()) throw ApiException("gesture_cancelled", "The gesture was cancelled")
    }

    companion object {
        const val MAX_GESTURE_MS = 10_000L

        // Well inside Android's double-tap window (ViewConfiguration: 40-300 ms between taps).
        const val DOUBLE_TAP_PRESS_MS = 40L
        const val DOUBLE_TAP_SECOND_AT_MS = 140L
    }
}
