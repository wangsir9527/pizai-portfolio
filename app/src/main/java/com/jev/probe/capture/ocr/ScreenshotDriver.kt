package com.jev.probe.capture.ocr

import android.graphics.Bitmap

sealed interface ScreenshotResult {
    data class Ok(val bitmap: Bitmap, val scaleX: Float, val scaleY: Float, val originX: Int, val originY: Int) : ScreenshotResult
    data class Failed(val code: Int, val humanMessage: String) : ScreenshotResult
}

fun interface ScreenshotDriver { suspend fun capture(): ScreenshotResult }
fun interface MonotonicClock { fun elapsedRealtime(): Long }
