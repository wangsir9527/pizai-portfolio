package com.jev.probe.pet.overlay

internal class TimedOverlayScheduler : FrameScheduler {
    internal class Task(val due: Long, private val block: () -> Unit) : ScheduledFrame {
        var cancelled = false
        var delivered = false
        override fun cancel() { cancelled = true }
        fun deliverEvenIfCancelled() { delivered = true; block() }
    }
    var nowMs = 0L
        private set
    private val tasks = mutableListOf<Task>()
    val lastTask get() = tasks.last()
    val pendingCount get() = tasks.count { !it.cancelled && !it.delivered }
    override fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame {
        require(delayMs >= 0)
        return Task(nowMs + delayMs, block).also(tasks::add)
    }
    fun advanceBy(deltaMs: Long) {
        require(deltaMs >= 0)
        val target = nowMs + deltaMs
        while (true) {
            val next = tasks.filter { !it.cancelled && !it.delivered && it.due <= target }
                .minByOrNull { it.due } ?: break
            nowMs = next.due
            next.deliverEvenIfCancelled()
        }
        nowMs = target
    }
}
