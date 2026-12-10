package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode

enum class PetScene { HOME, CHAT, OTHER, SENSITIVE, UNKNOWN }
enum class PetInputState { CLEAR, BLOCKED, UNKNOWN }
enum class AmbientPose { STAND, TURN_LEFT, TURN_RIGHT, WALK_LEFT, WALK_RIGHT, BLINK, TAIL }
data class PetActivityContext(val scene: PetScene, val input: PetInputState,
    val mode: PresenceMode, val fixedPosition: Boolean, val interactive: Boolean,
    val unlocked: Boolean, val permitted: Boolean)
data class PetWalkRoute(val target: PixelOffset, val durationMs: Long, val pose: AmbientPose)

object PetActivityPolicy {
    fun nextDelayMs(mode: PresenceMode, randomValue: Float): Long {
        require(validRandom(randomValue))
        val (minimum, spread) = when (mode) {
            PresenceMode.LOW_DISTURBANCE -> 60_000L to 60_000L
            PresenceMode.ACTIVE -> 20_000L to 25_000L
        }
        return minimum + (randomValue.toDouble() * spread).toLong()
    }

    fun route(context: PetActivityContext, placement: WindowPlacement, area: AvailableBounds,
        sizePx: Int, marginPx: Int, randomValue: Float, edgeTravelPx: Int = sizePx / 2,
        inputReservePx: Int = (sizePx.toLong() * 7 / 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()): PetWalkRoute? {
        if (!validRandom(randomValue) || context.input != PetInputState.CLEAR ||
            context.fixedPosition || context.interactive || !context.unlocked || !context.permitted)
            return null
        if (context.scene != PetScene.HOME &&
            !(context.scene == PetScene.CHAT && context.mode == PresenceMode.ACTIVE)) return null
        if (sizePx <= 0 || marginPx < 0 || edgeTravelPx < 0 || inputReservePx < 0 ||
            placement.width != sizePx || placement.height != sizePx) return null

        // Long arithmetic keeps malformed coordinates and large insets from wrapping into safety.
        val size = sizePx.toLong()
        val margin = marginPx.toLong()
        val x = placement.x.toLong()
        val y = placement.y.toLong()
        var minX = area.left.toLong() + margin
        var maxX = area.right.toLong() - margin - size
        val minY = area.top.toLong() + margin
        var maxY = area.bottom.toLong() - margin - size
        if (placement.anchor.x.toLong() !in x..(x + size) ||
            placement.anchor.y.toLong() !in y..(y + size)) return null

        val maxTravel = if (context.scene == PetScene.HOME) {
            val beltTop = area.top.toLong() + (area.bottom.toLong() - area.top) / 2
            if (placement.anchor.y.toLong() < beltTop) return null
            size
        } else {
            val edge = edgeTravelPx.toLong()
            if (margin >= edge) return null
            val leftMax = area.left.toLong() + edge
            val rightMin = area.right.toLong() - size - edge
            // Overlapping side bands cannot establish a distinct original safe side.
            if (leftMax >= rightMin) return null
            when (x) {
                in minX..leftMax -> maxX = leftMax
                in rightMin..maxX -> minX = rightMin
                else -> return null
            }
            maxY = minOf(maxY, area.bottom.toLong() - inputReservePx - size)
            edge
        }
        // A horizontal segment is safe only when its source is already in the same safe rectangle.
        // In particular, a collapsed LOW window must first be prepared by the overlay host.
        if (minX >= maxX || minY > maxY || x !in minX..maxX || y !in minY..maxY) return null
        val preferLeft = randomValue < 0.5f
        val goLeft = if (preferLeft) x > minX else x >= maxX
        val room = if (goLeft) x - minX else maxX - x
        val limit = minOf(maxTravel, room)
        if (limit <= 0) return null
        val distance = 1L + (randomValue.toDouble() * limit).toLong()
        val targetX = if (goLeft) x - distance else x + distance
        return PetWalkRoute(PixelOffset(targetX.toInt(), placement.y),
            2_000L + (randomValue.toDouble() * 4_000L).toLong(),
            if (goLeft) AmbientPose.WALK_LEFT else AmbientPose.WALK_RIGHT)
    }

    private fun validRandom(value: Float) = value.isFinite() && value >= 0f && value < 1f
}
