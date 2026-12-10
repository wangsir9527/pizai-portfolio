package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.*
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PetOverlayHandoffTest {
    private class PausedUi : CoroutineDispatcher() {
        private val queued = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queued.addLast(block) }
        fun flush() { while (queued.isNotEmpty()) queued.removeFirst().run() }
    }

    @Test fun delayed_tap_expansion_cannot_move_a_new_hold() = runTest { verifyDelayedTap(false) }
    @Test fun delayed_tap_expansion_cannot_compete_with_a_new_drag() = runTest { verifyDelayedTap(true) }

    @Test fun queued_local_tap_cannot_reopen_a_hidden_scene() = runTest { verifyHiddenTap(false) }
    @Test fun old_local_tap_stays_stale_after_a_new_allowed_scene() = runTest { verifyHiddenTap(true) }

    private suspend fun TestScope.verifyHiddenTap(returnToAllowed: Boolean) {
        val ui = PausedUi()
        val f = OverlayDispatcherHarness(this, ui)
        val capture = PetCaptureUiAdapter(f.host, f.panel, { PresenceMode.ACTIVE }, { _, _ -> })
        f.gate.advanceSnapshot(f.base)
        var id = 0
        val runtime = f.runtime(LocalPetActionPlanner()) { "local-${++id}" }
        runtime.start()
        try {
            runtime.submit(PetEvent.PetTapped(EventId("old-tap"), f.now))
            runCurrent()
            f.gate.invalidate(3)
            capture.hide()
            if (returnToAllowed) capture.park()
            repeat(3) { ui.flush(); runCurrent() }
            assertFalse("Old local actions must not reopen the panel", f.content.isAttached)
            assertEquals(returnToAllowed, f.pet.isAttached)
            assertEquals(ReceiptFailureReason.STALE_CONTEXT,
                (f.receipts.first() as ExecutionReceipt.Failed).reason)
            if (returnToAllowed) {
                runtime.submit(PetEvent.PetTapped(EventId("fresh-tap"), f.now))
                runCurrent()
                repeat(3) { ui.flush(); runCurrent() }
                assertTrue(f.content.isAttached)
                assertTrue(f.receipts.last() is ExecutionReceipt.Succeeded)
            }
        } finally { runtime.stop(); f.host.detach() }
    }

    @Test fun same_chat_snapshot_refresh_keeps_a_fresh_local_tap_usable() = runTest {
        val ui = PausedUi()
        val f = OverlayDispatcherHarness(this, ui)
        f.gate.advanceSnapshot(f.base)
        var id = 0
        val runtime = f.runtime(LocalPetActionPlanner()) { "local-${++id}" }
        runtime.start()
        try {
            runtime.submit(PetEvent.PetTapped(EventId("tap"), f.now))
            runCurrent()
            f.gate.advanceSnapshot(f.base.copy(generationId = f.base.generationId + 1))
            repeat(3) { ui.flush(); runCurrent() }
            assertTrue(f.content.isAttached)
            assertEquals(2, f.receipts.size)
            assertTrue(f.receipts.all { it is ExecutionReceipt.Succeeded })
        } finally { runtime.stop(); f.host.detach() }
    }

    @Test fun mode_change_before_first_allowed_scene_never_attaches() = runTest {
        val ui = PausedUi()
        val f = OverlayDispatcherHarness(this, ui)
        f.host.detach()
        val runtime = f.runtime(LocalPetActionPlanner())
        runtime.start()
        try {
            runtime.submit(PetEvent.ModeChanged(EventId("mode"), f.now, PresenceMode.ACTIVE))
            runCurrent()
            ui.flush()
            runCurrent()
            assertFalse(f.pet.isAttached)
            assertTrue(f.receipts.single() is ExecutionReceipt.Failed)
        } finally { runtime.stop(); f.host.detach() }
    }

    private suspend fun TestScope.verifyDelayedTap(drag: Boolean) {
        val ui = PausedUi()
        val f = OverlayDispatcherHarness(this, ui)
        f.host.setMode(PresenceMode.LOW_DISTURBANCE)
        var id = 0
        val runtime = f.runtime(LocalPetActionPlanner()) { "tap-${++id}" }
        runtime.start()
        try {
            runtime.submit(PetEvent.PetTapped(EventId("tap"), f.now))
            runCurrent() // First approved action is waiting for the real UI dispatcher.
            f.host.onInteractionStart()
            if (drag) f.host.onDrag(200, 300)
            val before = f.host.currentPlacement
            ui.flush()
            runCurrent()
            ui.flush()
            runCurrent()
            f.motionClock.advanceBy(80)
            if (drag) {
                f.host.onDrag(210, 310)
                f.motionClock.advanceBy(240)
                assertEquals(210, f.host.currentPlacement!!.x)
                assertEquals(310, f.host.currentPlacement!!.y)
            } else assertEquals(before, f.host.currentPlacement)
            assertEquals(0, f.motionClock.pendingCount)
        } finally { runtime.stop(); f.host.detach() }
    }
}
