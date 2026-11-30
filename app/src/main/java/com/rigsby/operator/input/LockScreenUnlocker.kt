package com.rigsby.operator.input

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.device.DeviceInfo
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.security.UnlockPatternStore
import org.json.JSONObject

/**
 * Draws the saved pattern in exactly two places:
 *  - the lock screen, and
 *  - an unlock/credential prompt shown over an app the user allow-listed on the phone.
 * Anywhere else it refuses. One attempt per call; a failure pauses replay until the
 * pattern is saved again, so it can never burn through the device's attempts.
 */
class LockScreenUnlocker(
    private val service: AccessibilityService,
    private val store: UnlockPatternStore,
) {
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val input = InputController(service)

    fun unlockLockScreen(): JSONObject {
        if (!keyguard.isKeyguardLocked) return JSONObject().put("unlocked", true).put("already_unlocked", true)
        val pattern = loadPattern()
        val wakeLock = wakeScreen()
        try {
            var grid = findPatternGrid()
            if (grid == null) {
                // The clock/notification screen hides the bouncer; swipe up to reveal it.
                val screen = DeviceInfo.screenSize(service)
                input.swipe(screen.width / 2, (screen.height * 0.85).toInt(), screen.width / 2, (screen.height * 0.3).toInt(), 300)
                Thread.sleep(900)
                grid = findPatternGrid()
            }
            if (grid == null) {
                throw ApiException("pattern_view_not_found", "No pattern grid on the lock screen (is the lock a PIN or password?)")
            }
            grid = waitForSteadyGrid()
                ?: throw ApiException("pattern_view_not_found", "The lock screen's pattern grid did not settle; nothing was drawn")
            drawPattern(pattern, grid)
            if (!waitUntil(3_000) { !keyguard.isKeyguardLocked }) failed("the phone is still locked")
            return JSONObject().put("unlocked", true).put("already_unlocked", false)
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    fun unlockAppPrompt(): JSONObject {
        if (keyguard.isKeyguardLocked) throw ApiException("locked", "The lock screen is showing; unlock that first")
        val app = appUnderPrompt()
            ?: throw ApiException("no_app_prompt", "No unlock prompt is showing over an app")
        val pattern = loadPattern()
        if (findPatternGrid() == null) {
            // Biometric prompts start on fingerprint/face; switch them to the pattern.
            val switch = findCredentialSwitch()
                ?: throw ApiException("pattern_view_not_found", "The prompt has no pattern option")
            switch.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val grid = waitForSteadyGrid()
            ?: throw ApiException("pattern_view_not_found", "The prompt did not show a steady pattern grid; nothing was drawn")
        // Re-check right before drawing: the app under the prompt must not have changed.
        if (appUnderPrompt() != app) throw ApiException("prompt_changed", "The prompt changed; not drawing")
        drawPattern(pattern, grid)
        if (!waitUntil(3_000) { findPatternGrid() == null }) failed("the prompt is still showing")
        return JSONObject().put("unlocked", true).put("app", app)
    }

    /**
     * The package of the top application window when an unlock prompt (pattern grid or a
     * biometric prompt offering the pattern) is showing over it, else null.
     */
    fun appUnderPrompt(): String? {
        if (keyguard.isKeyguardLocked) return null
        val prompt = findPatternNode() ?: findCredentialSwitch() ?: return null
        // The app drawing the prompt (System UI, or a vendor app such as Samsung's biometric
        // prompt) is never the app that asked for it.
        val hosts = setOfNotNull(prompt.packageName?.toString(), PROMPT_HOST)
        // The app in front when the prompt appeared; the visible window list is only a fallback.
        // Prompts an app delegates to Settings are credited to Settings, so the user answers those.
        return RigsbyAccessibilityService.recentForegroundApp(excluding = hosts)
            ?: service.windows
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
                .firstNotNullOfOrNull { window -> window.root?.packageName?.toString()?.takeIf { it !in hosts } }
    }

    private fun loadPattern(): List<Int> {
        if (!store.isSaved()) throw ApiException("no_pattern", "No unlock pattern is saved in the Rigsby app")
        if (store.isPaused()) {
            throw ApiException("pattern_paused", "Pattern unlock is paused after a failed attempt; save the pattern again in the Rigsby app")
        }
        return store.load() ?: throw ApiException("no_pattern", "No unlock pattern is saved in the Rigsby app")
    }

    private fun failed(why: String): Nothing {
        store.pause()
        throw ApiException("unlock_failed", "Pattern drawn but $why; replay paused to avoid a lockout")
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(): PowerManager.WakeLock {
        val power = service.getSystemService(PowerManager::class.java)
        val lock = power.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "rigsby:unlock",
        )
        lock.acquire(15_000)
        if (!power.isInteractive) Thread.sleep(800) else Thread.sleep(200)
        return lock
    }

    private fun roots(): List<AccessibilityNodeInfo> =
        service.windows.mapNotNull { it.root } + listOfNotNull(service.rootInActiveWindow)

    private fun findPatternGrid(): Rect? =
        findPatternNode()?.let { node -> Rect().also { node.getBoundsInScreen(it) } }

    /**
     * The pattern grid once it is ready for touches. A new prompt's grid is readable here tens of
     * milliseconds before its window takes input; a gesture started in that gap goes to the window
     * behind it in full, so the grid must first stay unchanged for [GRID_STEADY_MS].
     */
    private fun waitForSteadyGrid(): Rect? {
        val steady = SteadyState<GridState>(GRID_STEADY_MS)
        return waitFor(GRID_TIMEOUT_MS) {
            steady.update(gridState(), SystemClock.uptimeMillis())
        }?.bounds
    }

    private fun gridState(): GridState? {
        val node = findPatternNode() ?: return null
        val window = service.windows.firstOrNull { it.id == node.windowId }
        return GridState(
            bounds = Rect().also { node.getBoundsInScreen(it) },
            windowId = node.windowId,
            listed = window != null,
            focused = window?.isFocused == true,
        )
    }

    /** Any change (the window being replaced, listed or focused, or the grid moving) restarts the wait. */
    private data class GridState(val bounds: Rect, val windowId: Int, val listed: Boolean, val focused: Boolean)

    /** The pattern grid, as AOSP and vendor (e.g. Samsung) prompts and lock screens name it. */
    private fun findPatternNode(): AccessibilityNodeInfo? {
        for (root in roots()) {
            val node = find(root, 0) { n ->
                val id = n.viewIdResourceName.orEmpty().substringAfter(":id/").lowercase()
                val cls = n.className?.toString().orEmpty()
                val bounds = Rect().also { n.getBoundsInScreen(it) }
                !bounds.isEmpty && (
                    id.startsWith("lockpattern") || id.startsWith("lock_pattern") || id == "pattern_view" ||
                        cls.endsWith("LockPatternView") || cls.endsWith("PatternView")
                    )
            }
            if (node != null) return node
        }
        return null
    }

    /** The "Use pattern" button of a biometric prompt. */
    private fun findCredentialSwitch(): AccessibilityNodeInfo? {
        for (root in roots()) {
            find(root, 0) { n ->
                n.viewIdResourceName.orEmpty().endsWith("button_use_credential") ||
                    (n.isClickable && CREDENTIAL_LABEL.containsMatchIn(
                        "${n.text ?: ""} ${n.contentDescription ?: ""}",
                    ))
            }?.let { return it }
        }
        return null
    }

    private fun find(node: AccessibilityNodeInfo, depth: Int, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (depth > 60) return null
        if (match(node)) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child -> find(child, depth + 1, match)?.let { return it } }
        }
        return null
    }

    /** Dots are the centres of a 3x3 grid filling the pattern view's centred square. */
    private fun drawPattern(pattern: List<Int>, grid: Rect) {
        val size = minOf(grid.width(), grid.height()).toFloat()
        val left = grid.left + (grid.width() - size) / 2f
        val top = grid.top + (grid.height() - size) / 2f
        val cell = size / 3f
        val points = pattern.map { dot ->
            Pair(left + (dot % 3 + 0.5f) * cell, top + (dot / 3 + 0.5f) * cell)
        }
        input.drawPath(points, durationMs = (250L * points.size).coerceAtLeast(800))
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean = waitFor(timeoutMs) { condition().takeIf { it } } != null

    private fun <T> waitFor(timeoutMs: Long, probe: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            probe()?.let { return it }
            if (System.currentTimeMillis() >= deadline) return null
            Thread.sleep(150)
        }
    }

    companion object {
        private const val GRID_STEADY_MS = 600L
        private const val GRID_TIMEOUT_MS = 5_000L
        private const val PROMPT_HOST = "com.android.systemui"
        // "Use pattern", "Use this pattern", "Use pattern instead", "Use screen lock", ...
        private val CREDENTIAL_LABEL = Regex("(?i)\\buse\\b.*\\b(pattern|pin|password|screen lock)\\b")
    }
}
