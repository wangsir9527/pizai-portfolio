package com.jev.probe.pet.overlay

import kotlin.math.roundToInt

data class PixelOffset(val x: Int, val y: Int)

/** One cancellable path; never owns a window or persists intermediate positions. */
class PetPositionAnimator(private val scheduler: FrameScheduler,
    private val nowMillis: () -> Long, private val durationMs: Long = 240,
    private val frameMs: Long = 16) {
    init { require(durationMs > 0 && frameMs > 0) }
    private var generation = 0L
    private var pending: ScheduledFrame? = null

    // Preserve existing trailing-lambda callers while adding optional motion parameters.
    fun animate(from: PixelOffset, to: PixelOffset, onPosition: (PixelOffset) -> Unit,
        onFinished: () -> Unit) = animate(from, to, onPosition, onFinished, durationMs, false)

    fun animate(from: PixelOffset, to: PixelOffset, onPosition: (PixelOffset) -> Unit,
        onFinished: () -> Unit = {}, durationMillis: Long = durationMs, linear: Boolean = false) {
        require(durationMillis > 0)
        cancel()
        val mine = generation
        if (from == to) {
            onPosition(to)
            if (mine == generation) { generation++; onFinished() }
            return
        }
        val startedAt = nowMillis()
        var lastElapsed = 0L
        fun frame() {
            if (mine != generation) return
            pending = null
            val elapsed = maxOf(lastElapsed, (nowMillis() - startedAt).coerceAtLeast(0))
            lastElapsed = elapsed
            val t = (elapsed.toFloat() / durationMillis).coerceIn(0f, 1f)
            val eased = if (linear) t else 1f - (1f - t) * (1f - t) * (1f - t)
            onPosition(if (t == 1f) to else PixelOffset(
                (from.x + (to.x.toFloat() - from.x) * eased).roundToInt(),
                (from.y + (to.y.toFloat() - from.y) * eased).roundToInt()))
            if (mine != generation) return
            if (t == 1f) { generation++; onFinished() }
            else {
                val scheduled = scheduler.schedule(minOf(frameMs, durationMillis - elapsed), ::frame)
                if (mine == generation) pending = scheduled else scheduled.cancel()
            }
        }
        frame()
    }

    fun cancel() {
        generation++
        pending?.cancel()
        pending = null
    }
}
