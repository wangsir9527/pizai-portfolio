package com.jev.probe.capture.ocr

import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.core.BubbleRect
import com.jev.probe.core.ChatSnapshot

data class OcrCaptureIntent(
    val window: WindowIdentity,
    val windowEpoch: Long,
    val title: String?,
    val bubbleRects: List<BubbleRect>,
    val manual: Boolean,
    val signature: String
)

data class OcrCaptureRequest(
    val requestId: String,
    val window: WindowIdentity,
    val windowEpoch: Long,
    val title: String?,
    val bubbleRects: List<BubbleRect>,
    val manual: Boolean,
    val signature: String
)

sealed interface OcrCaptureOutcome {
    val request: OcrCaptureRequest
    data class Completed(override val request: OcrCaptureRequest, val snapshot: ChatSnapshot) : OcrCaptureOutcome
    data class Failed(
        override val request: OcrCaptureRequest,
        val failureReason: String,
        val userMessage: String,
        val retryable: Boolean
    ) : OcrCaptureOutcome
}

fun interface OcrRequestIdSource { fun next(): String }
fun interface OcrCaptureWorker { suspend fun capture(request: OcrCaptureRequest): OcrCaptureOutcome }
