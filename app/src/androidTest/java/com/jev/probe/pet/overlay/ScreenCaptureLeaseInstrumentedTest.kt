package com.jev.probe.pet.overlay

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.capture.ocr.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenCaptureLeaseInstrumentedTest {
    @Test fun successful_platform_bitmap_capture_closes_lease_once() = runBlocking {
        var acquireCount = 0
        var closeCount = 0
        val capture = ScreenCapture(
            ScreenshotDriver {
                ScreenshotResult.Ok(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                    1f, 1f, 0, 0)
            }, OverlayVisibilityLeaseFactory {
                acquireCount++
                OverlayVisibilityLease { closeCount++ }
            }, MonotonicClock { SystemClock.elapsedRealtime() }, hideSettleMs = 0)
        assertTrue(capture.capture() is ScreenshotResult.Ok)
        assertEquals(1, acquireCount)
        assertEquals(1, closeCount)
    }
}
