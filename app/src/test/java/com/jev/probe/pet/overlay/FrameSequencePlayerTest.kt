package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.BubbleStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameSequencePlayerTest {
    @Test fun replacement_and_late_cancelled_callback_cannot_overwrite_new_frames() {
        val scheduler = FakeFrameScheduler()
        val shown = mutableListOf<Int>()
        val completed = mutableListOf<String>()
        val player = FrameSequencePlayer(scheduler)
        player.play(sequence(1, 2), shown::add) { completed += "old" }
        val old = scheduler.lastScheduled()
        player.play(sequence(7, 8), shown::add) { completed += "new" }
        old.deliverEvenIfCancelled()
        scheduler.advanceBy(500)
        assertEquals(listOf(1, 7, 8), shown)
        assertEquals(listOf("new"), completed)
    }

    @Test fun reentrant_cancel_and_replacement_leave_no_old_pending_callbacks() {
        val scheduler = FakeFrameScheduler()
        val shown = mutableListOf<Int>()
        val player = FrameSequencePlayer(scheduler)
        player.play(sequence(1, 2), { shown += it; player.cancel() })
        assertEquals(listOf(1), shown)
        assertEquals(0, scheduler.pendingCount)
        player.play(sequence(3, 4), { frame ->
            shown += frame
            if (frame == 3) player.play(sequence(7, 8), shown::add)
        })
        scheduler.advanceBy(500)
        assertEquals(listOf(1, 3, 7, 8), shown)
        assertEquals(0, scheduler.pendingCount)
    }

    @Test fun completion_occurs_once_even_if_terminal_callback_is_delivered_twice() {
        val scheduler = FakeFrameScheduler()
        var completions = 0
        FrameSequencePlayer(scheduler).play(sequence(1, 2), {}, { completions++ })
        scheduler.advanceBy(500)
        scheduler.lastDelivered().deliverEvenIfCancelled()
        assertEquals(1, completions)
    }

    @Test fun looping_sequence_stops_without_rescheduling_after_cancel() {
        val scheduler = FakeFrameScheduler()
        val shown = mutableListOf<Int>()
        val player = FrameSequencePlayer(scheduler)
        player.play(sequence(3, 4, loop = true), shown::add)
        scheduler.advanceBy(450)
        player.cancel()
        val count = shown.size
        scheduler.advanceBy(500)
        assertEquals(count, shown.size)
        assertEquals(0, scheduler.pendingCount)
    }

    private fun sequence(first: Int, second: Int, loop: Boolean = false) = AnimationSpec(
        listOf(AnimationFrame(first, 100), AnimationFrame(second, 100)), loop, BubbleStyle.NORMAL)

    private class FakeFrameScheduler : FrameScheduler {
        data class Task(val at: Long, val block: () -> Unit, var cancelled: Boolean = false) : ScheduledFrame {
            override fun cancel() { cancelled = true }
            fun deliverEvenIfCancelled() = block()
        }
        private var now = 0L
        private val tasks = mutableListOf<Task>()
        private var delivered: Task? = null
        val pendingCount get() = tasks.count { !it.cancelled }
        fun lastScheduled() = tasks.last()
        fun lastDelivered() = requireNotNull(delivered)
        override fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame =
            Task(now + delayMs, block).also(tasks::add)
        fun advanceBy(ms: Long) {
            val until = now + ms
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= until }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                now = next.at
                delivered = next
                next.block()
            }
            now = until
        }
    }
}
