package com.jev.probe.pet.capture.ocr

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import com.jev.probe.capture.ocr.AccessibilityScreenshotDriver
import com.jev.probe.capture.ocr.PlatformScreenshot
import com.jev.probe.capture.ocr.ScreenshotPlatform
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.capture.ocr.MonotonicClock
import com.jev.probe.capture.ocr.OverlayVisibilityLease
import com.jev.probe.capture.ocr.OverlayVisibilityLeaseFactory
import com.jev.probe.capture.ocr.ScreenCapture
import com.jev.probe.capture.ocr.ScreenshotDriver
import com.jev.probe.capture.ocr.ScreenshotResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccessibilityScreenshotDriverTest {
    private class Platform : ScreenshotPlatform {
        val ready = CompletableDeferred<ScreenshotPlatform.Callback>()
        var throws = false
        override fun capture(callback: ScreenshotPlatform.Callback) {
            if (throws) error("platform rejected")
            ready.complete(callback)
        }
    }

    private fun buffer() = HardwareBuffer.create(2, 2, HardwareBuffer.RGBA_8888, 1,
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
    private fun frame(buffer: HardwareBuffer) = PlatformScreenshot(buffer,
        ColorSpace.get(ColorSpace.Named.SRGB), null)

    @Test fun platform_buffer_is_copied_then_closed_and_duplicate_is_closed() = runBlocking {
        val platform = Platform()
        val result = async(Dispatchers.Main.immediate) { AccessibilityScreenshotDriver(platform, 2, 2).capture() }
        val callback = platform.ready.await()
        val first = buffer()
        callback.success(frame(first))
        val shot = result.await()
        assertTrue(shot is ScreenshotResult.Ok)
        assertTrue(first.isClosed)
        val duplicate = buffer()
        callback.success(frame(duplicate))
        assertTrue(duplicate.isClosed)
        (shot as ScreenshotResult.Ok).bitmap.recycle()
    }

    @Test fun cancelled_after_copy_recycles_bitmap_and_late_frame_closes() = runBlocking {
        val platform = Platform()
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        lateinit var result: kotlinx.coroutines.Deferred<ScreenshotResult>
        val driver = AccessibilityScreenshotDriver(platform, 2, 2) { _, _, _ ->
            result.cancel()
            ScreenshotResult.Ok(bitmap, 1f, 1f, 0, 0)
        }
        result = async(Dispatchers.Main.immediate) { driver.capture() }
        val callback = platform.ready.await()
        val first = buffer()
        callback.success(frame(first))
        assertTrue(first.isClosed)
        assertTrue(bitmap.isRecycled)
        val late = buffer()
        callback.success(frame(late))
        assertTrue(late.isClosed)
        assertTrue(result.isCancelled)
    }

    @Test fun synchronous_platform_error_is_bounded_failure() = runBlocking {
        val platform = Platform().apply { throws = true }
        val result = AccessibilityScreenshotDriver(platform, 2, 2).capture()
        assertTrue(result is ScreenshotResult.Failed)
        assertEquals(ScreenCapture.CODE_INTERNAL, (result as ScreenshotResult.Failed).code)
    }

    @Test fun delivered_bitmap_restores_visibility_once() = runBlocking {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        var restores = 0
        val capture = ScreenCapture(
            ScreenshotDriver { ScreenshotResult.Ok(bitmap, 1f, 1f, 0, 0) },
            OverlayVisibilityLeaseFactory { OverlayVisibilityLease { restores++ } },
            MonotonicClock { 1_000 }, hideSettleMs = 0, mainDispatcher = Dispatchers.Main.immediate
        )
        val result = capture.capture()
        assertTrue(result is ScreenshotResult.Ok)
        assertEquals(1, restores)
        bitmap.recycle()
    }
}
