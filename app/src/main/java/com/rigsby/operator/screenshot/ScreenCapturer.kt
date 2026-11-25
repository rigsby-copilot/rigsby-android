package com.rigsby.operator.screenshot

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import android.annotation.TargetApi
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.models.RouteResult
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Captures the screen as PNG using the accessibility screenshot API (Android 11+). */
object ScreenCapturer {
    private val executor = Executors.newSingleThreadExecutor()

    // Values from AccessibilityService.ERROR_TAKE_SCREENSHOT_*
    private const val ERROR_INTERVAL_TOO_SHORT = 3
    private const val ERROR_SECURE_WINDOW = 5

    private class CaptureFailed(val errorCode: Int) : Exception("screenshot error $errorCode")

    fun capture(service: AccessibilityService): RouteResult.Binary {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw ApiException("unsupported", "Screenshots need Android 11 (API 30) or newer")
        }
        var attempt = 0
        while (true) {
            try {
                val bitmap = takeOnce(service)
                val png = ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
                val meta = JSONObject()
                    .put("format", "png")
                    .put("width", bitmap.width)
                    .put("height", bitmap.height)
                    .put("timestamp_ms", System.currentTimeMillis())
                bitmap.recycle()
                return RouteResult.Binary(meta, png)
            } catch (e: CaptureFailed) {
                // The API rate-limits captures; wait and retry a couple of times.
                if (e.errorCode == ERROR_INTERVAL_TOO_SHORT && attempt < 3) {
                    attempt++
                    Thread.sleep(400)
                    continue
                }
                throw when (e.errorCode) {
                    ERROR_SECURE_WINDOW -> ApiException(
                        "secure_window",
                        "The current app blocks screenshots (secure window)",
                    )
                    else -> ApiException("screenshot_failed", "Screenshot failed with system error ${e.errorCode}")
                }
            }
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun takeOnce(service: AccessibilityService): Bitmap {
        val future = CompletableFuture<Bitmap>()
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            executor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    try {
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        val software = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                        hardware?.recycle()
                        if (software == null) future.completeExceptionally(CaptureFailed(-1))
                        else future.complete(software)
                    } finally {
                        buffer.close()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    future.completeExceptionally(CaptureFailed(errorCode))
                }
            },
        )
        return try {
            future.get(10, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw (e.cause as? CaptureFailed) ?: CaptureFailed(-1)
        } catch (e: TimeoutException) {
            throw ApiException("screenshot_timeout", "The screenshot did not complete in time")
        }
    }
}
