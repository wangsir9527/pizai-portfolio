package com.jev.probe.pet.overlay

fun interface ScheduledFrame { fun cancel() }
fun interface FrameScheduler { fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame }

/** Cancellation generation prevents a late Handler post from resurrecting an old frame. */
class FrameSequencePlayer(private val scheduler: FrameScheduler) {
    private var generation = 0L
    private var pending: ScheduledFrame? = null
    private var completed = true

    fun play(spec: AnimationSpec, onFrame: (Int) -> Unit, onComplete: () -> Unit = {}) {
        require(spec.frames.isNotEmpty())
        cancel()
        val mine = generation
        completed = false
        fun show(index: Int) {
            if (mine != generation || completed) return
            pending = null
            val frame = spec.frames[index]
            onFrame(frame.drawableRes)
            if (mine != generation || completed) return // onFrame may replace/cancel this sequence.
            pending = scheduler.schedule(frame.durationMs) {
                if (mine != generation || completed) return@schedule
                val next = index + 1
                when {
                    next < spec.frames.size -> show(next)
                    spec.loop -> show(0)
                    else -> {
                        pending = null
                        completed = true
                        generation++
                        onComplete()
                    }
                }
            }
        }
        show(0)
    }

    fun cancel() {
        generation++
        pending?.cancel()
        pending = null
        completed = true
    }
}
