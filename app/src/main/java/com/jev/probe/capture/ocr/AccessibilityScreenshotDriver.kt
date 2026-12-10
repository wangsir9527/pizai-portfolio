package com.jev.probe.capture.ocr

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.view.Display
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class PlatformScreenshot(val buffer: HardwareBuffer, val colorSpace: ColorSpace, val bounds: Rect?)

internal interface ScreenshotPlatform {
    fun capture(callback: Callback)
    interface Callback {
        fun success(frame: PlatformScreenshot)
        fun failure(code: Int)
    }
}

class AccessibilityScreenshotDriver internal constructor(
    private val platform: ScreenshotPlatform,
    private val displayWidth: Int,
    private val displayHeight: Int,
    private val copy: (PlatformScreenshot, Int, Int) -> ScreenshotResult = ::copyFrame
) : ScreenshotDriver {
    constructor(service: AccessibilityService) : this(AndroidScreenshotPlatform(service),
        service.resources.displayMetrics.widthPixels, service.resources.displayMetrics.heightPixels)

    override suspend fun capture(): ScreenshotResult = suspendCancellableCoroutine { continuation ->
        val transfer = CallbackResourceTransfer<HardwareBuffer, ScreenshotResult>(continuation) {
            if (it is ScreenshotResult.Ok) it.bitmap.recycle()
        }
        try {
            platform.capture(object : ScreenshotPlatform.Callback {
                override fun success(frame: PlatformScreenshot) {
                    try { transfer.success(frame.buffer) { copy(frame, displayWidth, displayHeight) } }
                    catch (_: Throwable) { failure(ScreenCapture.CODE_INTERNAL) }
                }
                override fun failure(code: Int) {
                    transfer.failure(ScreenshotResult.Failed(code, ScreenCapture.humanMessage(code)))
                }
            })
        } catch (_: Throwable) {
            transfer.failure(ScreenshotResult.Failed(ScreenCapture.CODE_INTERNAL,
                ScreenCapture.humanMessage(ScreenCapture.CODE_INTERNAL)))
        }
    }
}

private class AndroidScreenshotPlatform(private val service: AccessibilityService) : ScreenshotPlatform {
    override fun capture(callback: ScreenshotPlatform.Callback) {
        fun platformCallback(bounds: Rect?) = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                callback.success(PlatformScreenshot(result.hardwareBuffer, result.colorSpace, bounds))
            }
            override fun onFailure(errorCode: Int) { callback.failure(errorCode) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val root = runCatching { service.rootInActiveWindow }.getOrNull()
            val id: Int?
            var bounds: Rect? = null
            try {
                id = root?.windowId
                if (id != null && id != -1) {
                    bounds = runCatching { Rect().also { root?.window?.getBoundsInScreen(it) } }
                        .getOrNull()?.takeIf { it.width() > 0 && it.height() > 0 }
                }
            } finally {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < 33) root?.recycle()
            }
            if (id != null && id != -1) {
                try {
                    service.takeScreenshotOfWindow(id, service.mainExecutor, platformCallback(bounds))
                    return
                } catch (_: Throwable) { /* Fall back to full display. */ }
            }
        }
        service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, platformCallback(null))
    }
}

private fun copyFrame(frame: PlatformScreenshot, displayWidth: Int, displayHeight: Int): ScreenshotResult {
    val hardwareBitmap = Bitmap.wrapHardwareBuffer(frame.buffer, frame.colorSpace)
    val bitmap = try { hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false) }
        finally { hardwareBitmap?.recycle() }
        ?: return ScreenshotResult.Failed(ScreenCapture.CODE_INTERNAL,
            ScreenCapture.humanMessage(ScreenCapture.CODE_INTERNAL))
    return try {
        val bounds = frame.bounds
        val areaWidth = bounds?.width() ?: displayWidth
        val areaHeight = bounds?.height() ?: displayHeight
        ScreenshotResult.Ok(bitmap,
            if (areaWidth > 0) bitmap.width / areaWidth.toFloat() else 1f,
            if (areaHeight > 0) bitmap.height / areaHeight.toFloat() else 1f,
            bounds?.left ?: 0, bounds?.top ?: 0)
    } catch (error: Throwable) {
        bitmap.recycle()
        throw error
    }
}
