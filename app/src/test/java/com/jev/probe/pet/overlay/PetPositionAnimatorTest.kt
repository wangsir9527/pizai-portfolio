package com.jev.probe.pet.overlay

import org.junit.Assert.*
import org.junit.Test

class PetPositionAnimatorTest {
    @Test fun walkUsesRequestedDurationAndLinearHalfwayPosition() {
        val clock = TimedOverlayScheduler()
        var offset = PixelOffset(0, 0)
        var finished = 0
        PetPositionAnimator(clock, { clock.nowMs }).animate(PixelOffset(0, 0), PixelOffset(100, 0),
            { offset = it }, { finished++ }, durationMillis = 2000, linear = true)
        clock.advanceBy(1000)
        assertEquals(50, offset.x)
        assertEquals(0, finished)
        clock.advanceBy(1000)
        assertEquals(100, offset.x)
        assertEquals(1, finished)
    }
    @Test fun cancelled_callback_cannot_move_or_finish() {
        val clock = TimedOverlayScheduler()
        val positions = mutableListOf<PixelOffset>()
        var finishes = 0
        val animator = PetPositionAnimator(clock, { clock.nowMs })
        animator.animate(PixelOffset(0, 0), PixelOffset(100, 0), positions::add) { finishes++ }
        val stale = clock.lastTask
        animator.cancel()
        stale.deliverEvenIfCancelled()
        clock.advanceBy(1000)
        assertEquals(listOf(PixelOffset(0, 0)), positions)
        assertEquals(0, finishes)
        assertEquals(0, clock.pendingCount)
    }

    @Test fun restart_discards_old_target() {
        val clock = TimedOverlayScheduler()
        val positions = mutableListOf<PixelOffset>()
        var oldFinishes = 0
        val animator = PetPositionAnimator(clock, { clock.nowMs })
        animator.animate(PixelOffset(0, 0), PixelOffset(100, 0), positions::add) { oldFinishes++ }
        val stale = clock.lastTask
        animator.animate(PixelOffset(0, 0), PixelOffset(-100, 0), positions::add)
        stale.deliverEvenIfCancelled()
        clock.advanceBy(240)
        assertEquals(PixelOffset(-100, 0), positions.last())
        assertEquals(0, oldFinishes)
    }

    @Test fun position_callback_can_cancel_without_scheduling_again() {
        val clock = TimedOverlayScheduler()
        val animator = PetPositionAnimator(clock, { clock.nowMs })
        animator.animate(PixelOffset(0, 0), PixelOffset(100, 0), { animator.cancel() })
        assertEquals(0, clock.pendingCount)
    }

    @Test fun equal_endpoints_finish_without_timer() {
        val clock = TimedOverlayScheduler()
        var finishes = 0
        val positions = mutableListOf<PixelOffset>()
        PetPositionAnimator(clock, { clock.nowMs }).animate(PixelOffset(10, 20),
            PixelOffset(10, 20), positions::add) { finishes++ }
        assertEquals(listOf(PixelOffset(10, 20)), positions)
        assertEquals(1, finishes)
        assertEquals(0, clock.pendingCount)
    }

    @Test fun clock_rollback_never_moves_backwards() {
        val clock = TimedOverlayScheduler()
        var now = 0L
        val positions = mutableListOf<PixelOffset>()
        PetPositionAnimator(clock, { now }).animate(PixelOffset(0, 0), PixelOffset(100, 0), positions::add)
        now = 120
        clock.advanceBy(16)
        val reached = positions.last().x
        now = 30
        clock.advanceBy(16)
        assertTrue(positions.last().x >= reached)
        now = 240
        clock.advanceBy(16)
        assertEquals(PixelOffset(100, 0), positions.last())
    }

    @Test fun snap_decelerates_reaches_exact_end_and_finishes_once() {
        val clock = TimedOverlayScheduler()
        val positions = mutableListOf<PixelOffset>()
        var finished = 0
        val animator = PetPositionAnimator(clock, { clock.nowMs })
        animator.animate(PixelOffset(0, 10), PixelOffset(100, 20), positions::add) { finished++ }
        assertEquals(PixelOffset(0, 10), positions.single())
        clock.advanceBy(120)
        assertTrue(positions.last().x in 80..95)
        clock.advanceBy(120)
        assertEquals(PixelOffset(100, 20), positions.last())
        assertEquals(1, finished)
        assertEquals(0, clock.pendingCount)
        clock.advanceBy(1000)
        assertEquals(1, finished)
    }
}
