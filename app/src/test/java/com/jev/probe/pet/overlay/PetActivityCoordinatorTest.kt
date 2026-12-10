package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.*
import org.junit.Test

class PetActivityCoordinatorTest {
    @Test fun renderFailureCancelsTheIdleWaitAndClosedOwnerCannotStopTheNextOwner() {
        val f = fixture(); val c = coordinator(f)
        c.update(home); f.clock.advanceBy(22_240)
        val oldWait = f.clock.lastTask
        assertNotNull(f.pet.ambientFailureListener)
        val failure = requireNotNull(f.pet.ambientFailureListener)
        val stopped = f.host.currentPlacement
        failure()
        assertTrue(oldWait.cancelled)
        assertEquals(0, f.clock.pendingCount)
        c.update(home)
        c.update(home.copy(scene = PetScene.OTHER)); c.update(home)
        oldWait.deliverEvenIfCancelled(); f.clock.advanceBy(100_000)
        assertEquals(stopped, f.host.currentPlacement)
        assertNull(f.pet.lastAmbientPose)
        assertEquals(0, f.clock.pendingCount)
        c.close(); f.host.detach(); f.host.attach(PresenceMode.ACTIVE)
        val next = coordinator(f); next.update(home)
        val newWait = f.clock.lastTask
        failure()
        assertFalse(newWait.cancelled)
        assertEquals(1, f.clock.pendingCount)
        f.clock.advanceBy(20_000)
        assertEquals(AmbientPose.TURN_LEFT, f.pet.lastAmbientPose)
        next.close()
    }

    @Test fun failureFromClosedCoordinatorCannotCancelANewOwnerInTheSameAttachment() {
        val f = fixture(); val old = coordinator(f)
        old.update(home); f.clock.advanceBy(20_240)
        assertNotNull(f.pet.ambientFailureListener)
        val failure = requireNotNull(f.pet.ambientFailureListener)
        old.close()
        val next = coordinator(f); next.update(home)
        val newWait = f.clock.lastTask
        failure()
        assertFalse(newWait.cancelled)
        assertEquals(1, f.clock.pendingCount)
        assertTrue(f.failures.isEmpty())
        assertTrue(f.host.canRunAmbient)
        next.close()
    }
    private val home = PetActivityContext(PetScene.HOME, PetInputState.CLEAR,
        PresenceMode.ACTIVE, false, false, true, true)
    private fun fixture(): PetMotionTestFixture = PetMotionTestFixture().apply {
        saved += PetAnchor(360, 764); host.attach(PresenceMode.ACTIVE); saved.clear()
    }
    private fun coordinator(f: PetMotionTestFixture, random: () -> Float = { 0f }) =
        PetActivityCoordinator(f.host, f.clock, { f.clock.nowMs }, random)

    @Test fun repeatedContextDoesNotStarveFirstWalk() {
        val f = fixture(); val c = coordinator(f)
        c.update(home)
        assertEquals(1, f.clock.pendingCount)
        f.clock.advanceBy(10_000); c.update(home)
        assertEquals(1, f.clock.pendingCount)
        f.clock.advanceBy(10_000)
        assertEquals(AmbientPose.TURN_LEFT, f.pet.lastAmbientPose)
        f.clock.advanceBy(240)
        assertEquals(AmbientPose.WALK_LEFT, f.pet.lastAmbientPose)
        f.clock.advanceBy(2000)
        assertEquals(327, f.host.currentPlacement!!.x)
        assertEquals(AmbientPose.STAND, f.pet.lastAmbientPose)
        assertEquals(1, f.clock.pendingCount)
        c.close(); assertEquals(0, f.clock.pendingCount)
    }

    @Test fun sceneChangeAndCloseRejectForcedOldCallbacks() {
        val f = fixture(); val c = coordinator(f)
        c.update(home); val old = f.clock.lastTask
        c.update(home.copy(scene = PetScene.SENSITIVE))
        old.deliverEvenIfCancelled(); f.clock.advanceBy(100_000)
        assertNull(f.pet.lastAmbientPose); assertEquals(0, f.clock.pendingCount)
        c.update(home); val next = f.clock.lastTask
        c.close(); c.update(home); next.deliverEvenIfCancelled()
        assertNull(f.pet.lastAmbientPose); assertEquals(0, f.clock.pendingCount)
        assertEquals(328, f.host.currentPlacement!!.x)
    }

    @Test fun waitsRespectBothModesAndOnlyOneAutonomousTaskExists() {
        for ((mode, due) in listOf(PresenceMode.ACTIVE to 44_999L,
            PresenceMode.LOW_DISTURBANCE to 119_999L)) {
            val f = fixture(); f.host.setMode(mode)
            val c = coordinator(f) { 0.99999994f }
            c.update(home.copy(mode = mode))
            repeat(20) { c.update(home.copy(mode = mode)) }
            assertEquals(1, f.clock.pendingCount)
            assertEquals(due, f.clock.lastTask.due)
            c.close()
        }
    }

    @Test fun permissionAndGeometryChangesCancelTheOldRouteAndWait() {
        val f = fixture(); val c = coordinator(f)
        c.update(home); val old = f.clock.lastTask
        f.area = AvailableBounds(0, 24, 400, 780); f.host.onBoundsChanged()
        assertTrue(old.cancelled); assertEquals(1, f.clock.pendingCount)
        old.deliverEvenIfCancelled(); assertNull(f.pet.lastAmbientPose)
        f.clock.advanceBy(20_240); val step = f.clock.lastTask
        f.host.onInteractionStart()
        assertEquals(0, f.clock.pendingCount); assertNull(f.pet.lastAmbientPose)
        step.deliverEvenIfCancelled(); assertNull(f.pet.lastAmbientPose)
        f.host.onInteractionEnd(); assertEquals(1, f.clock.pendingCount)
        c.close()
    }

    @Test fun synchronousSurfaceReentryCannotContinueTheOldPlan() {
        val f = fixture(); val c = coordinator(f)
        f.pet.onAmbient = { if (it == AmbientPose.TURN_LEFT)
            c.update(home.copy(permitted = false)) }
        c.update(home); f.clock.advanceBy(30_000)
        assertEquals(328, f.host.currentPlacement!!.x)
        assertNull(f.pet.lastAmbientPose); assertEquals(0, f.clock.pendingCount)
        c.close()
    }

    @Test fun invalidRandomStopsTheRoundWithoutBusyRescheduling() {
        val f = fixture(); val c = coordinator(f) { Float.NaN }
        c.update(home); f.clock.advanceBy(100_000)
        assertEquals(0, f.clock.pendingCount); assertNull(f.pet.lastAmbientPose)
        c.close()
        var sample = 0f
        val next = coordinator(f) { sample }
        next.update(home); sample = Float.NaN; f.clock.advanceBy(20_000)
        assertEquals(0, f.clock.pendingCount); assertNull(f.pet.lastAmbientPose)
        next.close()
    }

    @Test fun finishedWalkIsFollowedBySpacedBlinkAndTailWithoutMoving() {
        val f = fixture(); val c = coordinator(f)
        c.update(home); f.clock.advanceBy(22_240)
        val stopped = f.host.currentPlacement
        f.clock.advanceBy(19_999); assertEquals(AmbientPose.STAND, f.pet.lastAmbientPose)
        f.clock.advanceBy(1); assertEquals(AmbientPose.BLINK, f.pet.lastAmbientPose)
        f.clock.advanceBy(20_000); assertEquals(AmbientPose.TAIL, f.pet.lastAmbientPose)
        assertEquals(stopped, f.host.currentPlacement); assertEquals(1, f.clock.pendingCount)
        c.close()
    }

    @Test fun listenerPreservesPreviousOwnerAndDoesNotClearALaterOwner() {
        val f = fixture(); var signals = 0
        val previous: () -> Unit = { signals++ }
        f.host.onActivityAvailabilityChanged = previous
        val c = coordinator(f); c.update(home)
        f.host.onInteractionStart(); assertTrue(signals > 0)
        c.close(); assertSame(previous, f.host.onActivityAvailabilityChanged)
        val next = coordinator(f)
        val later: () -> Unit = {}
        f.host.onActivityAvailabilityChanged = later
        next.close(); assertSame(later, f.host.onActivityAvailabilityChanged)
    }
}
