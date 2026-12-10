package com.jev.probe.pet.overlay

import android.content.Context
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager

fun interface AvailableBoundsProvider { fun current(): AvailableBounds }

/** Reads the same display and absolute coordinate system used for overlay LayoutParams. */
class AndroidAvailableBoundsProvider(private val context: Context,
    private val visibleBottomPx: () -> Int? = { null }) : AvailableBoundsProvider {
    override fun current(): AvailableBounds {
        val windowManager = context.getSystemService(WindowManager::class.java)
        val metrics = windowManager.currentWindowMetrics
        val bounds: Rect = metrics.bounds
        val insets = metrics.windowInsets
        val permanent = insets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val ime = if (insets.isVisible(WindowInsets.Type.ime()))
            insets.getInsets(WindowInsets.Type.ime()) else android.graphics.Insets.NONE
        val bottom = minOf(bounds.bottom - maxOf(permanent.bottom, ime.bottom),
            visibleBottomPx() ?: Int.MAX_VALUE)
        val left = bounds.left + permanent.left
        val top = bounds.top + permanent.top
        val right = bounds.right - permanent.right
        return AvailableBounds(left, top, right.coerceAtLeast(left + 1), bottom.coerceAtLeast(top + 1))
    }
}
