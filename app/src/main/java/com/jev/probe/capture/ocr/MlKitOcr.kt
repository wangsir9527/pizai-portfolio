package com.jev.probe.capture.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * On-device OCR via ML Kit's bundled Chinese recognizer. Bundled, not the
 * play-services variant: the model ships inside the APK, so it also works on a
 * phone with no Google Play services and never downloads anything.
 *
 * Coordinates: ML Kit sees the (possibly cropped) screenshot, so a line's box is
 * in bitmap space. We add the crop offset back and divide by the screenshot
 * scale, handing the caller SCREEN coordinates — the same space node bounds use.
 * Set [scaleX]/[scaleY] from the ScreenCapture result before each batch.
 *
 * Recognition runs on ML Kit's own threads; the callback is posted to the main
 * thread so overlay work needs no extra hop.
 */
class MlKitOcr : OcrEngine {

    /** Screenshot bitmap size / captured area size. Set per capture. */
    var scaleX: Float = 1f
    var scaleY: Float = 1f

    /** Where the captured area starts on screen (a window shot is not the whole
     *  display). Added back after unscaling, so boxes are screen coordinates. */
    var originX: Int = 0
    var originY: Int = 0

    private val main = Handler(Looper.getMainLooper())

    override fun prepare(shot: ScreenshotResult.Ok) {
        scaleX = shot.scaleX
        scaleY = shot.scaleY
        originX = shot.originX
        originY = shot.originY
    }

    override suspend fun recognize(bitmap: Bitmap, region: Rect?): List<OcrLine> =
        suspendCancellableCoroutine { continuation ->
            recognizeResult(bitmap, region) { result ->
                if (continuation.isActive) result.fold(
                    onSuccess = { continuation.resume(it) },
                    onFailure = { continuation.resumeWithException(it) }
                )
            }
        }

    /** Probe callers need to distinguish recognizer failure from a real empty result. */
    fun recognizeResult(bitmap: Bitmap, region: Rect?, cb: (Result<List<OcrLine>>) -> Unit) {
        val src: Bitmap
        val ox: Int
        val oy: Int
        if (region != null) {
            val r = Rect(region)
            if (!r.intersect(0, 0, bitmap.width, bitmap.height) || r.width() < 8 || r.height() < 8) {
                main.post { cb(Result.success(emptyList())) }; return
            }
            src = try {
                Bitmap.createBitmap(bitmap, r.left, r.top, r.width(), r.height())
            } catch (e: Exception) {
                Log.w(TAG, "ocr crop failed: ${e.javaClass.simpleName}")
                main.post { cb(Result.failure(e)) }; return
            }
            ox = r.left; oy = r.top
        } else {
            src = bitmap; ox = 0; oy = 0
        }
        val cropReleased = AtomicBoolean(false)
        fun releaseCrop() {
            if (src !== bitmap && cropReleased.compareAndSet(false, true)) src.recycle()
        }

        val sx = if (scaleX > 0f) scaleX else 1f
        val sy = if (scaleY > 0f) scaleY else 1f
        val wx = originX
        val wy = originY
        val image = try {
            InputImage.fromBitmap(src, 0)
        } catch (e: Exception) {
            releaseCrop()
            main.post { cb(Result.failure(e)) }; return
        }

        val task = try { client.process(image) } catch (e: Exception) {
            releaseCrop()
            main.post { cb(Result.failure(e)) }
            return
        }
        try { task.addOnCompleteListener { finished ->
            val result = if (finished.isSuccessful) runCatching {
                val text = finished.result
                val lines = ArrayList<OcrLine>()
                for (block in text.textBlocks) {
                    for (line in block.lines) {
                        val b = line.boundingBox ?: continue
                        val t = line.text.trim()
                        if (t.isEmpty()) continue
                        lines.add(OcrLine(t, Rect(
                            ((b.left + ox) / sx).toInt() + wx,
                            ((b.top + oy) / sy).toInt() + wy,
                            ((b.right + ox) / sx).toInt() + wx,
                            ((b.bottom + oy) / sy).toInt() + wy)))
                    }
                }
                lines.sortBy { it.bounds.top }
                lines
            } else Result.failure(finished.exception ?: IllegalStateException("OCR_FAILED"))
            releaseCrop()
            result.exceptionOrNull()?.let { Log.w(TAG, "ocr failed reason=${it.javaClass.simpleName}") }
            main.post { cb(result) }
        } } catch (e: Exception) {
            releaseCrop()
            main.post { cb(Result.failure(e)) }
        }
    }

    companion object {
        private const val TAG = "JEVASSIST"

        /** One recognizer for the process: creating it loads the bundled model. */
        private val client: TextRecognizer by lazy {
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        }

        /**
         * Build the recognizer ahead of time. First use loads the bundled model,
         * which is the one slow step here — call this from a worker thread when
         * the service connects so the first real OCR does not pay for it on the
         * main thread (the screenshot callback runs there).
         */
        fun warmUp() { runCatching { client } }
    }
}
