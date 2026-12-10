package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.*
import org.junit.Test

class PetOverlayMotionTest {
    @Test fun shutdown_during_capture_never_restores_the_open_panel() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.panel.open()
        val lease = f.host.acquire()
        f.host.prepareShutdown()
        lease.close()
        assertTrue(f.content.isAttached)
        assertFalse(f.content.isVisible)
        assertEquals(0, f.content.restoreCalls)
        f.host.detach()
    }

    @Test fun failed_panel_removal_during_capture_keeps_ownership_without_late_restore() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.panel.open()
        val lease = f.host.acquire()
        f.content.failNextRemove = true
        assertThrows(IllegalStateException::class.java) { f.host.detach() }
        lease.close()
        assertTrue(f.content.isAttached)
        assertFalse(f.content.isVisible)
        assertEquals(0, f.content.restoreCalls)
        f.host.detach()
        f.host.attach(PresenceMode.ACTIVE)
        f.panel.open()
        assertTrue("A fresh attachment must not remain capture-hidden", f.content.isVisible)
    }

    @Test fun shutdown_preparation_blocks_motion_and_late_capture_restore() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onDragEnd(30, 200)
        val old = f.clock.lastTask
        val lease = f.host.acquire()
        f.host.prepareShutdown()
        lease.close()
        f.host.setPresence(true, true)
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(1000)
        assertEquals(0, f.clock.pendingCount)
        assertFalse(f.pet.isVisible)
        assertTrue(f.saved.isEmpty())
        f.host.detach()
        f.host.attach(PresenceMode.ACTIVE)
        assertFalse(f.pet.isAttached)
    }

    @Test fun collapse_start_failure_is_reported_without_throwing_from_timer() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.setPresence(true, true)
        f.clock.advanceBy(240)
        f.pet.failNextUpdate = true
        f.clock.advanceBy(8000)
        assertEquals(listOf("window_update_failed"), f.failures)
        assertEquals(0, f.clock.pendingCount)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun final_placement_uses_the_same_safe_anchor_as_persistence() {
        val f = PetMotionTestFixture()
        f.area = AvailableBounds(10, 20, 58, 90)
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onDragEnd(2, 30)
        f.clock.advanceBy(240)
        assertEquals(f.saved.single(), f.host.currentPlacement!!.anchor)
        assertTrue(f.host.currentPlacement!!.anchor.x in 10..58)
    }

    @Test fun synchronous_update_failure_still_reaches_the_action_caller() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.pet.failNextUpdate = true
        assertThrows(IllegalStateException::class.java) { f.host.onDragEnd(30, 200) }
        assertEquals(0, f.clock.pendingCount)
        assertTrue(f.failures.isEmpty())
    }

    @Test fun timer_starts_after_expansion_and_waits_for_touch_release() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.setPresence(true, true)
        f.clock.advanceBy(240)
        f.host.onInteractionStart()
        f.clock.advanceBy(10000)
        assertEquals(328, f.host.currentPlacement!!.x)
        f.host.onInteractionEnd()
        f.clock.advanceBy(7999)
        assertEquals(328, f.host.currentPlacement!!.x)
        f.clock.advanceBy(241)
        assertEquals(360, f.host.currentPlacement!!.x)
    }

    @Test fun bounds_change_invalidates_old_snap_and_uses_latest_drag_anchor() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onInteractionStart()
        f.host.onDrag(30, 650)
        f.host.onDragEnd(30, 650)
        val old = f.clock.lastTask
        f.area = AvailableBounds(0, 24, 400, 400)
        f.host.onBoundsChanged()
        val current = f.host.currentPlacement
        old.deliverEvenIfCancelled()
        assertEquals(current, f.host.currentPlacement)
        assertTrue(f.host.currentPlacement!!.y + 64 <= 392)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun bounds_change_during_drag_clamps_without_docking() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.onDrag(200, 650)
        f.area = AvailableBounds(0, 24, 400, 400)
        f.host.onBoundsChanged()
        assertEquals(200, f.host.currentPlacement!!.x)
        assertEquals(328, f.host.currentPlacement!!.y)
    }

    @Test fun detach_invalidates_timer_and_does_not_resurrect_or_save() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onDragEnd(30, 200)
        val old = f.clock.lastTask
        f.host.detach()
        assertEquals(0, f.clock.pendingCount)
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(1000)
        assertFalse(f.pet.isAttached)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun screenshot_lease_cancels_motion_and_release_does_not_replay_it() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onDragEnd(30, 200)
        val old = f.clock.lastTask
        val lease = f.host.acquire()
        assertFalse(f.pet.isVisible)
        assertEquals(0, f.clock.pendingCount)
        old.deliverEvenIfCancelled()
        assertTrue(f.saved.isEmpty())
        lease.close()
        val current = f.host.currentPlacement
        old.deliverEvenIfCancelled()
        assertEquals(current, f.host.currentPlacement)
    }

    @Test fun capture_hide_cancel_does_not_schedule_a_new_motion() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.setPresence(true, true)
        f.clock.advanceBy(240)
        f.pet.onHide = f.host::onDragCancel
        val lease = f.host.acquire()
        assertEquals(0, f.clock.pendingCount)
        f.clock.advanceBy(20000)
        assertFalse(f.pet.isVisible)
        lease.close()
        f.clock.advanceBy(8240)
        assertEquals(360, f.host.currentPlacement!!.x)
    }

    @Test fun touch_interrupts_snap_without_saving_old_target() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onDragEnd(30, 200)
        val old = f.clock.lastTask
        f.clock.advanceBy(80)
        f.host.onInteractionStart()
        val current = f.host.currentPlacement
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(1000)
        assertEquals(current, f.host.currentPlacement)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun cancel_ends_interaction_and_allows_new_drag() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.onInteractionStart()
        f.host.onDrag(200, 300)
        f.host.onDragCancel()
        f.clock.advanceBy(240)
        assertTrue(f.saved.isEmpty())
        f.host.onInteractionStart()
        f.host.onDrag(30, 200)
        f.host.onDragEnd(30, 200)
        f.clock.advanceBy(240)
        assertEquals(-24, f.host.currentPlacement!!.x)
        assertEquals(1, f.saved.size)
    }

    @Test fun failed_update_cancels_remaining_frames() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onDragEnd(30, 200)
        f.pet.failNextUpdate = true
        f.clock.advanceBy(16)
        assertEquals(listOf("window_update_failed"), f.failures)
        assertEquals(0, f.clock.pendingCount)
        f.clock.advanceBy(1000)
        assertTrue(f.saved.isEmpty())
        assertTrue(f.pet.isAttached)
    }

    @Test fun repeated_mode_sync_does_not_cancel_temporary_expansion() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.setPresence(true, true)
        f.clock.advanceBy(240)
        assertEquals(328, f.host.currentPlacement!!.x)
        f.clock.advanceBy(7000)
        f.host.setMode(PresenceMode.LOW_DISTURBANCE)
        f.host.setPresence(true, false)
        assertEquals(328, f.host.currentPlacement!!.x)
        f.clock.advanceBy(1240)
        assertEquals(360, f.host.currentPlacement!!.x)
    }

    @Test fun panel_holds_expansion_and_close_starts_fresh_eight_seconds() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        f.host.setPresence(true, true)
        f.clock.advanceBy(240)
        f.panel.open()
        f.clock.advanceBy(20000)
        assertEquals(328, f.host.currentPlacement!!.x)
        f.panel.close()
        f.clock.advanceBy(7999)
        assertEquals(328, f.host.currentPlacement!!.x)
        f.clock.advanceBy(241)
        assertEquals(360, f.host.currentPlacement!!.x)
    }

    @Test fun active_preference_survives_unexpanded_presence_action() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.setPresence(true, false)
        f.clock.advanceBy(20000)
        assertEquals(328, f.host.currentPlacement!!.x)
    }

    @Test fun drag_end_animates_then_saves_only_final_anchor() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onInteractionStart()
        f.host.onDrag(30, 200)
        f.host.onDragEnd(30, 200)
        assertEquals(30, f.host.currentPlacement!!.x)
        assertTrue(f.saved.isEmpty())
        f.clock.advanceBy(240)
        assertEquals(-24, f.host.currentPlacement!!.x)
        assertEquals(listOf(PetAnchor(8, 264)), f.saved)
    }

    @Test fun active_drag_release_away_from_an_edge_keeps_the_full_body() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onInteractionStart()
        f.host.onDrag(160, 200)
        f.host.onDragEnd(160, 200)
        f.clock.advanceBy(240)
        assertEquals(160, f.host.currentPlacement!!.x)
        assertEquals(listOf(PetAnchor(192, 264)), f.saved)
    }
}
