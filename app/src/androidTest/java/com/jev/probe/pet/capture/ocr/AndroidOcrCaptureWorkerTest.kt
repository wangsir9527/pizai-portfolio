package com.jev.probe.pet.capture.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.capture.ocr.*
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.core.BubbleRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidOcrCaptureWorkerTest {
    @Test fun whole_screen_ocr_recycles_delivered_bitmap() = runBlocking {
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val request = request()
        val worker = worker(bitmap, OcrEngine { _, _ -> listOf(OcrLine("测试句", Rect(1, 50, 20, 60))) })
        val outcome = worker.capture(request)
        assertTrue(outcome is OcrCaptureOutcome.Completed)
        assertEquals("测试句", (outcome as OcrCaptureOutcome.Completed).snapshot.messages.single().text)
        assertTrue(bitmap.isRecycled)
    }

    @Test fun changed_window_skips_ocr_and_recycles_bitmap() = runBlocking {
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val worker = worker(bitmap, OcrEngine { _, _ -> error("must not OCR stale window") }, current = { false })
        val outcome = worker.capture(request())
        assertTrue(outcome is OcrCaptureOutcome.Failed)
        assertEquals("STALE_WINDOW", (outcome as OcrCaptureOutcome.Failed).failureReason)
        assertTrue(bitmap.isRecycled)
    }

    @Test fun feishu_uses_only_latest_twelve_visible_rects() = runBlocking {
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val rects = (0..12).map { BubbleRect(Rect(1, 20 + it * 10, 80, 28 + it * 10), "other") }
        var calls = 0
        val worker = worker(bitmap, OcrEngine { _, _ -> calls++; listOf(OcrLine("句", Rect(1, 20, 80, 28))) }, rects)
        worker.capture(request(rects))
        assertEquals(12, calls)
        assertTrue(bitmap.isRecycled)
    }

    private fun worker(
        bitmap: Bitmap,
        engine: OcrEngine,
        rects: List<BubbleRect> = emptyList(),
        current: () -> Boolean = { true }
    ) = AndroidOcrCaptureWorker(
        captureShot = { ScreenshotResult.Ok(bitmap, 1f, 1f, 0, 0) },
        engine = engine,
        bubbleRects = BubbleRectProvider { window -> BubbleRectRead(window, rects) },
        isCurrentWindow = { _, _ -> current() },
        mainDispatcher = Dispatchers.Main.immediate,
        ocrDispatcher = Dispatchers.Default
    )

    private fun request(rects: List<BubbleRect> = emptyList()) = OcrCaptureRequest(
        "ocr-1", WindowIdentity("com.ss.android.lark", 7), 1, "小王", rects,
        false, "signature"
    )
}
