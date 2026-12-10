package com.jev.probe.pet.overlay

data class SourceEnvelope(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

data class SpriteTransform(val scaleX: Float, val scaleY: Float,
    val translateX: Float, val translateY: Float) {
    fun x(sourceX: Float) = sourceX * scaleX + translateX
    fun y(sourceY: Float) = sourceY * scaleY + translateY
}

/** One fixed alpha union for every base pose, emotion, and action frame; never a per-frame crop. */
object SpriteEnvelope {
    const val canvasPx = 512
    const val safeMarginPx = 28
    const val baselinePx = 480
    // Jump frame 3 rises to y=8, above the ordinary 28px safe margin.
    val content = SourceEnvelope(52, 8, 461, baselinePx)
    val footYRatio = (baselinePx - content.top).toFloat() / content.height

    fun transform(viewWidthPx: Int, viewHeightPx: Int): SpriteTransform {
        require(viewWidthPx > 0 && viewHeightPx > 0)
        val scale = minOf(viewWidthPx.toFloat() / content.width,
            viewHeightPx.toFloat() / content.height)
        val left = (viewWidthPx - content.width * scale) / 2f
        return SpriteTransform(scale, scale, left - content.left * scale,
            viewHeightPx - baselinePx * scale)
    }
}
