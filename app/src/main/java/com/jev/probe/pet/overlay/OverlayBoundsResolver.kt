package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import kotlin.math.roundToInt

/** Absolute screen pixel coordinates for Gravity.TOP|LEFT overlay windows. */
data class AvailableBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init { require(right > left && bottom > top) }
    val width get() = right - left
    val height get() = bottom - top
}
data class PetAnchor(val x: Int, val y: Int)
data class WindowPlacement(val x: Int, val y: Int, val width: Int, val height: Int,
    val anchor: PetAnchor)
data class ContentPlacement(val x: Int, val y: Int, val width: Int, val height: Int)

/** Pure geometry: callers convert dp to px exactly once and supply current insets/IME bounds. */
class OverlayBoundsResolver(private val fullMarginPx: Int, private val peekVisibleWidthPx: Int,
    private val anchorYRatio: Float, private val snapThresholdPx: Int = 48) {
    init {
        require(fullMarginPx >= 0 && peekVisibleWidthPx > 0)
        require(anchorYRatio in 0f..1f)
        require(snapThresholdPx >= 0)
    }

    fun footAnchor(windowX: Int, windowY: Int, spriteSizePx: Int): PetAnchor =
        PetAnchor(windowX + spriteSizePx / 2,
            windowY + (spriteSizePx * anchorYRatio).roundToInt())

    fun resolve(anchor: PetAnchor, spriteSizePx: Int, mode: PresenceMode,
        bounds: AvailableBounds): WindowPlacement {
        require(spriteSizePx > 0)
        val footOffset = (spriteSizePx * anchorYRatio).roundToInt()
        val minY = bounds.top + fullMarginPx
        val maxY = (bounds.bottom - fullMarginPx - spriteSizePx).coerceAtLeast(minY)
        val y = (anchor.y - footOffset).coerceIn(minY, maxY)
        val x = if (mode == PresenceMode.LOW_DISTURBANCE) {
            val peek = peekVisibleWidthPx.coerceAtMost(spriteSizePx)
            if (anchor.x <= bounds.left + bounds.width / 2) bounds.left - spriteSizePx + peek
            else bounds.right - peek
        } else {
            val minX = bounds.left + fullMarginPx
            val maxX = (bounds.right - fullMarginPx - spriteSizePx).coerceAtLeast(minX)
            (anchor.x - spriteSizePx / 2).coerceIn(minX, maxX)
        }
        return WindowPlacement(x, y, spriteSizePx, spriteSizePx,
            PetAnchor((x + spriteSizePx / 2).coerceIn(bounds.left, bounds.right),
                (y + footOffset).coerceIn(bounds.top, bounds.bottom)))
    }

    fun snapAfterDrag(rawWindowX: Int, rawWindowY: Int, spriteSizePx: Int,
        mode: PresenceMode, bounds: AvailableBounds): WindowPlacement {
        val x = if (mode == PresenceMode.ACTIVE)
            activeEdgeSnapX(rawWindowX, spriteSizePx, bounds) ?: rawWindowX else rawWindowX
        return resolve(footAnchor(x, rawWindowY, spriteSizePx), spriteSizePx, mode, bounds)
    }

    fun isNearEdgeAfterDrag(rawWindowX: Int, spriteSizePx: Int,
        bounds: AvailableBounds): Boolean = activeEdgeSnapX(rawWindowX, spriteSizePx, bounds) != null

    private fun activeEdgeSnapX(rawWindowX: Int, spriteSizePx: Int,
        bounds: AvailableBounds): Int? {
        require(spriteSizePx > 0)
        val leftDistance = rawWindowX - bounds.left
        val rightDistance = bounds.right - rawWindowX - spriteSizePx
        return when {
            leftDistance <= snapThresholdPx && leftDistance <= rightDistance -> bounds.left + fullMarginPx
            rightDistance <= snapThresholdPx -> bounds.right - fullMarginPx - spriteSizePx
            else -> null
        }
    }

    fun resolveExpanded(anchor: PetAnchor, spriteSizePx: Int,
        bounds: AvailableBounds): WindowPlacement = resolve(
        anchor.copy(x = if (anchor.x <= bounds.left + bounds.width / 2) bounds.left else bounds.right),
        spriteSizePx, PresenceMode.ACTIVE, bounds)

    fun clampDuringDrag(rawWindowX: Int, rawWindowY: Int, spriteSizePx: Int,
        bounds: AvailableBounds): WindowPlacement {
        require(spriteSizePx > 0)
        val peek = peekVisibleWidthPx.coerceAtMost(spriteSizePx)
        val minX = bounds.left - spriteSizePx + peek
        val maxX = (bounds.right - peek).coerceAtLeast(minX)
        val minY = bounds.top + fullMarginPx
        val maxY = (bounds.bottom - fullMarginPx - spriteSizePx).coerceAtLeast(minY)
        val x = rawWindowX.coerceIn(minX, maxX)
        val y = rawWindowY.coerceIn(minY, maxY)
        val foot = footAnchor(x, y, spriteSizePx)
        return WindowPlacement(x, y, spriteSizePx, spriteSizePx,
            PetAnchor(foot.x.coerceIn(bounds.left, bounds.right),
                foot.y.coerceIn(bounds.top, bounds.bottom)))
    }

    fun placeContent(pet: WindowPlacement, desiredWidth: Int, desiredHeight: Int,
        bounds: AvailableBounds): ContentPlacement {
        val width = desiredWidth.coerceAtMost((bounds.width - 2 * fullMarginPx).coerceAtLeast(1))
        val height = desiredHeight.coerceAtMost((bounds.height - 2 * fullMarginPx).coerceAtLeast(1))
        val minX = bounds.left + fullMarginPx
        val maxX = (bounds.right - fullMarginPx - width).coerceAtLeast(minX)
        val preferredX = if (pet.anchor.x > bounds.left + bounds.width / 2)
            pet.x - width - fullMarginPx else pet.x + pet.width + fullMarginPx
        val x = preferredX.coerceIn(minX, maxX)
        val minY = bounds.top + fullMarginPx
        val maxY = (bounds.bottom - fullMarginPx - height).coerceAtLeast(minY)
        val y = (pet.y + pet.height / 2 - height / 2).coerceIn(minY, maxY)
        return ContentPlacement(x, y, width, height)
    }
}
