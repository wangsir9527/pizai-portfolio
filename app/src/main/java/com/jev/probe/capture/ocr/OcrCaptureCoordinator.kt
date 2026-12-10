package com.jev.probe.capture.ocr

import androidx.annotation.MainThread
import com.jev.probe.capture.pipeline.WindowIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** One active OCR request and one replaceable pending request. All state is Main confined. */
class OcrCaptureCoordinator(
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher,
    private val worker: OcrCaptureWorker,
    private val requestIds: OcrRequestIdSource,
    private val isCurrentWindow: (WindowIdentity, Long) -> Boolean,
    private val observer: (OcrCaptureOutcome) -> Unit
) {
    private var active: OcrCaptureRequest? = null
    private var activeJob: Job? = null
    private var pending: OcrCaptureRequest? = null
    private var lastSuccess: Triple<WindowIdentity, Long, String>? = null

    @MainThread fun submit(intent: OcrCaptureIntent) {
        if (!isCurrentWindow(intent.window, intent.windowEpoch)) return
        val key = Triple(intent.window, intent.windowEpoch, intent.signature)
        if (!intent.manual && ((intent.bubbleRects.isNotEmpty() && lastSuccess == key) ||
                active?.key() == key || pending?.key() == key)) return
        val request = OcrCaptureRequest(requestIds.next(), intent.window, intent.windowEpoch,
            intent.title, intent.bubbleRects, intent.manual, intent.signature)
        if (active != null) pending = request else start(request)
    }

    @MainThread fun cancel() {
        pending = null
        active = null
        activeJob?.cancel()
        activeJob = null
    }

    private fun start(request: OcrCaptureRequest) {
        active = request
        activeJob = scope.launch(mainDispatcher) {
            val outcome = try {
                withTimeout(TOTAL_TIMEOUT_MS) { worker.capture(request) }
            } catch (_: TimeoutCancellationException) {
                OcrCaptureOutcome.Failed(request, "OCR_TIMEOUT", "识别超时，请稍后重试", true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                OcrCaptureOutcome.Failed(request, error.javaClass.simpleName, "识别失败，请稍后重试", true)
            }
            if (active?.requestId != request.requestId) return@launch
            active = null
            activeJob = null
            val next = pending
            pending = null
            if (next != null) {
                if (isCurrentWindow(next.window, next.windowEpoch)) start(next)
                return@launch
            }
            if (!isCurrentWindow(request.window, request.windowEpoch) || outcome.request != request) return@launch
            if (outcome is OcrCaptureOutcome.Completed && outcome.snapshot.messages.isNotEmpty()) {
                if (!request.manual && request.bubbleRects.isNotEmpty()) lastSuccess = request.key()
                observer(outcome)
            } else if (outcome is OcrCaptureOutcome.Completed) {
                observer(OcrCaptureOutcome.Failed(request, "OCR_EMPTY", "未识别到聊天内容", true))
            } else {
                observer(outcome)
            }
        }
    }

    private fun OcrCaptureRequest.key() = Triple(window, windowEpoch, signature)

    companion object { const val TOTAL_TIMEOUT_MS = 15_000L }
}
