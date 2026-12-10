package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetOverlayHostTest {
    private val motionClock = TimedOverlayScheduler()
    private val pet = FakePetWindowSurface()
    private val content = FakeContentWindowSurface()
    private val panel = ReplyPanelController(content, FakeBubbleScheduler())
    private val store = object : PetPositionStore {
        var anchor: PetAnchor? = null
        override fun load() = anchor
        override fun save(anchor: PetAnchor) { this.anchor = anchor }
    }
    private val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 0.9375f),
        AvailableBoundsProvider { AvailableBounds(0, 24, 1080, 2200) }, store, 64,
        motionClock, { motionClock.nowMs }, { error(it) })

    @Test fun screenshot_lease_restores_exact_previous_visibility_once() {
        host.attach(PresenceMode.LOW_DISTURBANCE)
        panel.open()
        val lease = host.acquire()
        assertFalse(pet.isVisible)
        assertFalse(content.isVisible)
        lease.close()
        lease.close()
        assertTrue(pet.isVisible)
        assertTrue(content.isVisible)
        assertEquals(1, pet.restoreCalls)
        assertEquals(1, content.restoreCalls)
    }

    @Test fun nested_leases_restore_only_after_last_close() {
        host.attach(PresenceMode.ACTIVE)
        val first = host.acquire()
        val second = host.acquire()
        first.close()
        assertFalse(pet.isVisible)
        second.close()
        assertTrue(pet.isVisible)
        assertEquals(1, pet.restoreCalls)
    }

    @Test fun second_hide_failure_rolls_back_first_surface() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        content.failNextHide = true
        runCatching { host.acquire() }.onSuccess { error("expected hide failure") }
        assertTrue(pet.isVisible)
        assertTrue(content.isVisible)
        assertEquals(1, pet.restoreCalls)
    }

    @Test fun detach_during_capture_prevents_late_lease_from_reopening_any_window() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        val old = host.acquire()
        host.detach()
        old.close()
        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)
    }

    @Test fun one_restore_exception_does_not_skip_other_surface() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        val lease = host.acquire()
        pet.failNextRestore = true
        lease.close()
        assertTrue(content.isVisible)
        assertEquals(1, content.restoreCalls)
    }

    @Test fun new_attachment_during_capture_stays_hidden_until_last_close() {
        host.attach(PresenceMode.ACTIVE)
        val lease = host.acquire()
        host.detach()
        host.attach(PresenceMode.LOW_DISTURBANCE)
        assertFalse(pet.isVisible)
        lease.close()
        assertTrue(pet.isVisible)
    }

    @Test fun content_remove_failure_does_not_strand_pet_window() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        content.failNextRemove = true
        runCatching { host.detach() }
        assertFalse(pet.isAttached)
    }

    @Test fun screenshot_lease_never_opens_content_that_was_not_attached() {
        host.attach(PresenceMode.ACTIVE)
        val lease = host.acquire()
        lease.close()
        assertFalse(content.isAttached)
        assertEquals(0, content.showCalls)
    }

    @Test fun old_lease_cannot_revive_surfaces_after_two_detaches_and_intermediate_attach() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        val lease = host.acquire()
        host.detach()
        host.attach(PresenceMode.LOW_DISTURBANCE)
        assertFalse(pet.isVisible)
        host.detach()
        lease.close()
        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)
    }

    @Test fun watcher_signal_reclamps_pet_and_repositions_attached_content_once_per_change() {
        var area = AvailableBounds(0, 24, 1080, 2200)
        val content = FakeContentWindowSurface()
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        val pet = FakePetWindowSurface()
        val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 0.9375f),
            AvailableBoundsProvider { area }, object : PetPositionStore {
                override fun load() = PetAnchor(1050, 2100)
                override fun save(anchor: PetAnchor) = Unit
            }, 64, motionClock, { motionClock.nowMs }, { error(it) })
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        val originalY = pet.lastPlacement!!.y
        val watcher = OverlayBoundsWatcher(AvailableBoundsProvider { area }, host::onBoundsChanged)
        watcher.prime()
        area = AvailableBounds(0, 24, 1080, 1200)
        watcher.signal()
        watcher.signal()
        assertTrue(pet.lastPlacement!!.y < originalY)
        assertEquals(1, content.repositionCalls)
    }

    @Test fun screenshot_restores_attached_but_previously_invisible_content_as_invisible() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        panel.setVisible(false)
        val lease = host.acquire()
        lease.close()
        assertTrue(content.isAttached)
        assertFalse(content.isVisible)
    }

    @Test fun content_created_during_screenshot_is_never_initially_visible_then_shows_at_release() {
        host.attach(PresenceMode.ACTIVE)
        val lease = host.acquire()
        panel.open()
        assertEquals(listOf(false), content.visibleAtShow)
        assertFalse(content.isVisible)
        lease.close()
        assertTrue(content.isVisible)
    }

    @Test fun content_rebuilt_then_closed_during_capture_stays_removed_after_old_lease() {
        host.attach(PresenceMode.ACTIVE)
        panel.open()
        val lease = host.acquire()
        panel.close()
        panel.open()
        panel.close()
        lease.close()
        assertFalse(content.isAttached)
        assertEquals(2, content.showCalls)
    }

    @Test fun latest_desired_invisible_state_wins_for_content_created_during_capture() {
        host.attach(PresenceMode.ACTIVE)
        val lease = host.acquire()
        panel.open()
        panel.setVisible(false)
        lease.close()
        assertTrue(content.isAttached)
        assertFalse(content.isVisible)
    }
}
