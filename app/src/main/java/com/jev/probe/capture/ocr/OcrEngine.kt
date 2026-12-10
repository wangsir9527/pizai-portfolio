package com.jev.probe.capture.ocr

import android.graphics.Bitmap
import android.graphics.Rect

/** One recognized text line. [bounds] is already in SCREEN coordinates. */
data class OcrLine(val text: String, val bounds: Rect)

/**
 * Text recognition over a screenshot.
 *
 * [region] is in BITMAP coordinates (the caller scales node rects by the
 * screenshot's scaleX/scaleY); null means the whole bitmap.
 *
 * v1.3 has exactly one implementation, [MlKitOcr]. The vision-model OCR is
 * deliberately NOT on this path (see docs/v1.3-plan.md, B stage revision).
 */
fun interface OcrEngine {
    suspend fun recognize(bitmap: Bitmap, region: Rect?): List<OcrLine>
    fun prepare(shot: ScreenshotResult.Ok) = Unit

}
