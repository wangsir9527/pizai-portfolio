package com.jev.probe.capture.ocr

import android.graphics.Rect
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.core.BubbleRect
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BubbleRectRead(val window: WindowIdentity, val rects: List<BubbleRect>)
fun interface BubbleRectProvider { suspend fun current(expectedWindow: WindowIdentity): BubbleRectRead? }

class AndroidOcrCaptureWorker(
    private val captureShot: suspend () -> ScreenshotResult,
    private val engine: OcrEngine,
    private val bubbleRects: BubbleRectProvider,
    private val isCurrentWindow: (WindowIdentity, Long) -> Boolean,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ocrDispatcher: CoroutineDispatcher = Dispatchers.Default
) : OcrCaptureWorker {
    override suspend fun capture(request: OcrCaptureRequest): OcrCaptureOutcome {
        if (!current(request)) return stale(request)
        val shot = withContext(mainDispatcher) { captureShot() }
        if (shot is ScreenshotResult.Failed) {
            return OcrCaptureOutcome.Failed(request, "SCREENSHOT_${shot.code}", shot.humanMessage, true)
        }
        shot as ScreenshotResult.Ok
        val bitmap = shot.bitmap
        try {
            if (!current(request)) return stale(request)
            engine.prepare(shot)
            val rects = if (request.bubbleRects.isNotEmpty()) {
                val read = bubbleRects.current(request.window) ?: return stale(request)
                if (read.window != request.window || !current(request)) return stale(request)
                (read.rects.ifEmpty { request.bubbleRects }).takeLast(MAX_RECTS)
            } else emptyList()
            val messages = if (rects.isEmpty()) recognizeWhole(bitmap) else recognizeRects(bitmap, shot, rects)
            if (!current(request)) return stale(request)
            val note = if (rects.isEmpty()) "截图识别内容，发送方向可能不准确" else "截图识别内容"
            return OcrCaptureOutcome.Completed(request, ChatSnapshot(request.title, messages, note = note))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return OcrCaptureOutcome.Failed(request, error.javaClass.simpleName, "识别失败，请稍后重试", true)
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun current(request: OcrCaptureRequest): Boolean = withContext(mainDispatcher) {
        isCurrentWindow(request.window, request.windowEpoch)
    }

    private suspend fun recognizeWhole(bitmap: android.graphics.Bitmap): List<Msg> {
        val region = Rect(0, (bitmap.height * 0.12f).toInt(), bitmap.width, (bitmap.height * 0.84f).toInt())
        val lines = withContext(ocrDispatcher) { engine.recognize(bitmap, region) }
        return OcrTextGrouper.group(lines.map { OcrTextLine(it.text, it.bounds.top, it.bounds.bottom) })
    }

    private suspend fun recognizeRects(bitmap: android.graphics.Bitmap, shot: ScreenshotResult.Ok, rects: List<BubbleRect>): List<Msg> {
        val messages = ArrayList<Msg>(rects.size)
        for (bubble in rects) {
            val bounds = bubble.rect
            val region = Rect(
                ((bounds.left - shot.originX) * shot.scaleX).toInt(),
                ((bounds.top - shot.originY) * shot.scaleY).toInt(),
                ((bounds.right - shot.originX) * shot.scaleX).toInt(),
                ((bounds.bottom - shot.originY) * shot.scaleY).toInt()
            )
            val lines = withContext(ocrDispatcher) { engine.recognize(bitmap, region) }
            val text = OcrTextGrouper.cleanBubble(lines.joinToString(" ") { it.text })
            if (text.isNotBlank()) messages += Msg(bubble.side, text)
        }
        return messages
    }

    private fun stale(request: OcrCaptureRequest) =
        OcrCaptureOutcome.Failed(request, "STALE_WINDOW", "页面已切换", false)

    companion object { const val MAX_RECTS = 12 }
}
