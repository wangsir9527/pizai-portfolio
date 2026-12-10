package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.*
import org.junit.Test

class PetAmbientHostTest {
    @Test fun renderingFailureFreezesTheRouteAndOnlyANewAttachmentRestoresAmbient() {
        val f = active()
        f.host.startAmbientWalk(route(f)) {}
        f.clock.advanceBy(640)
        assertNotNull("Host must own the surface failure boundary", f.pet.ambientFailureListener)
        val failure = requireNotNull(f.pet.ambientFailureListener)
        val oldPosition = f.clock.lastTask
        val stopped = f.host.currentPlacement
        failure(); failure()
        assertEquals(listOf("resource_render_failed"), f.failures)
        assertFalse(f.host.canRunAmbient)
        assertNull(f.pet.lastAmbientPose)
        assertTrue(oldPosition.cancelled)
        oldPosition.deliverEvenIfCancelled(); f.clock.advanceBy(10_000)
        assertEquals(stopped, f.host.currentPlacement)
        assertEquals(0, f.clock.pendingCount)
        assertTrue(f.saved.isEmpty())
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onBoundsChanged()
        f.host.play(PetAnimation.THINKING); f.host.play(PetAnimation.IDLE)
        assertFalse("Existing attachment must stay paused for ambient", f.host.canRunAmbient)
        assertFalse(f.host.startAmbientWalk(route(f)) {})
        f.host.detach(); f.host.attach(PresenceMode.ACTIVE)
        assertTrue(f.host.canRunAmbient)
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        val newTurn = f.clock.lastTask
        failure()
        assertFalse(newTurn.cancelled)
        assertEquals(AmbientPose.TURN_LEFT, f.pet.lastAmbientPose)
        assertEquals(listOf("resource_render_failed"), f.failures)
    }

    @Test fun staleRenderingFailureAfterAnalysisCannotCancelTheNewAction() {
        val f = active()
        f.host.startAmbientWalk(route(f)) {}
        f.clock.advanceBy(240)
        assertNotNull(f.pet.ambientFailureListener)
        val failure = requireNotNull(f.pet.ambientFailureListener)
        f.host.play(PetAnimation.WAVE)
        val newAction = f.clock.lastTask
        failure()
        assertFalse(newAction.cancelled)
        assertEquals(PetAnimation.WAVE, f.pet.lastAnimation)
        assertTrue(f.failures.isEmpty())
        f.clock.advanceBy(660)
        assertEquals(PetAnimation.IDLE, f.pet.lastAnimation)
        assertTrue(f.host.canRunAmbient)
    }

    @Test fun staleRenderingFailureAfterShutdownDoesNotPublishOrReviveActivity() {
        val f = active()
        f.host.startAmbientWalk(route(f)) {}
        assertNotNull(f.pet.ambientFailureListener)
        val failure = requireNotNull(f.pet.ambientFailureListener)
        f.host.prepareShutdown(); f.host.detach()
        var signals = 0
        f.host.onActivityAvailabilityChanged = { signals++ }
        failure()
        assertEquals(0, signals)
        assertTrue(f.failures.isEmpty())
        assertEquals(0, f.clock.pendingCount)
        assertFalse(f.host.canRunAmbient)
    }
    private fun active() = PetMotionTestFixture().also { it.host.attach(PresenceMode.ACTIVE) }
    private fun route(f: PetMotionTestFixture) = requireNotNull(f.host.currentPlacement).let {
        PetWalkRoute(PixelOffset(it.x - 40, it.y), 2000, AmbientPose.WALK_LEFT)
    }

    @Test fun lateWalkFrameCannotMoveAfterTouch() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        f.clock.advanceBy(500)
        val old = f.clock.lastTask
        f.host.onInteractionStart()
        val stopped = f.host.currentPlacement
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(5000)
        assertEquals(stopped, f.host.currentPlacement)
        assertNull(f.pet.lastAmbientPose)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun turnPrecedesLinearWalkAndFinishPersistsOnlyOnce() {
        val f = active()
        val start = f.host.currentPlacement!!
        var finishes = 0
        assertTrue(f.host.startAmbientWalk(route(f)) { finishes++ })
        assertEquals(AmbientPose.TURN_LEFT, f.pet.lastAmbientPose)
        assertEquals(start, f.host.currentPlacement)
        f.clock.advanceBy(240)
        assertEquals(AmbientPose.WALK_LEFT, f.pet.lastAmbientPose)
        f.clock.advanceBy(1000)
        assertEquals(start.x - 20, f.host.currentPlacement!!.x)
        assertTrue(f.saved.isEmpty())
        f.clock.advanceBy(1000)
        val stale = f.clock.lastTask
        stale.deliverEvenIfCancelled()
        assertEquals(start.x - 40, f.host.currentPlacement!!.x)
        assertEquals(AmbientPose.STAND, f.pet.lastAmbientPose)
        assertEquals(listOf(PetAnchor(start.x - 8, start.y + 64)), f.saved)
        assertEquals(1, finishes)
    }

    @Test fun lowExpandsBeforeTurningAndCollapsesAfterEightSeconds() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        val start = f.host.currentPlacement!!
        assertTrue(f.host.startAmbientWalk(PetWalkRoute(PixelOffset(288, start.y), 2000,
            AmbientPose.WALK_LEFT)) {})
        assertNull(f.pet.lastAmbientPose)
        f.clock.advanceBy(239)
        assertNull(f.pet.lastAmbientPose)
        f.clock.advanceBy(1)
        assertEquals(328, f.host.currentPlacement!!.x)
        assertEquals(AmbientPose.TURN_LEFT, f.pet.lastAmbientPose)
        f.clock.advanceBy(240)
        assertEquals(AmbientPose.WALK_LEFT, f.pet.lastAmbientPose)
        f.clock.advanceBy(2000)
        assertEquals(AmbientPose.STAND, f.pet.lastAmbientPose)
        assertEquals(1, f.saved.size)
        f.clock.advanceBy(7999)
        assertEquals(288, f.host.currentPlacement!!.x)
        f.clock.advanceBy(241)
        assertEquals(360, f.host.currentPlacement!!.x)
        assertNull(f.pet.lastAmbientPose)
    }

    @Test fun activeManualEdgeDockExpandsForWalkThenReturnsToPeek() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.ACTIVE)
        f.host.onInteractionStart()
        f.host.onDrag(30, 348)
        f.host.onDragEnd(30, 348)
        f.clock.advanceBy(240)
        assertEquals(-24, f.host.currentPlacement!!.x)

        val geometry = requireNotNull(f.host.ambientGeometrySnapshot())
        assertEquals(PresenceMode.ACTIVE, geometry.mode)
        assertEquals(8, geometry.placement.x)
        assertTrue(f.host.startAmbientWalk(PetWalkRoute(PixelOffset(48, geometry.placement.y),
            2000, AmbientPose.WALK_RIGHT)) {})
        f.clock.advanceBy(240)
        assertEquals(8, f.host.currentPlacement!!.x)
        assertEquals(AmbientPose.TURN_RIGHT, f.pet.lastAmbientPose)
        f.clock.advanceBy(2240)
        assertEquals(48, f.host.currentPlacement!!.x)
        assertEquals(AmbientPose.STAND, f.pet.lastAmbientPose)
        f.clock.advanceBy(7999)
        assertEquals(48, f.host.currentPlacement!!.x)
        f.clock.advanceBy(241)
        assertEquals(-24, f.host.currentPlacement!!.x)
        assertNull(f.pet.lastAmbientPose)
    }

    @Test fun panelAndAnalysisImmediatelyPreemptWalk() {
        listOf<(PetMotionTestFixture) -> Unit>({ it.panel.open() }, { it.host.play(PetAnimation.THINKING) })
            .forEach { preempt ->
                val f = active()
                assertTrue(f.host.startAmbientWalk(route(f)) {})
                f.clock.advanceBy(500)
                preempt(f)
                val stopped = f.host.currentPlacement
                f.clock.advanceBy(4000)
                assertEquals(stopped, f.host.currentPlacement)
                assertNull(f.pet.lastAmbientPose)
                assertFalse(f.host.canRunAmbient)
                assertTrue(f.saved.isEmpty())
            }
    }

    @Test fun nestedLeaseCancelsAndOnlyFinalReleaseRestoresEligibility() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        val first = f.host.acquire()
        val second = f.host.acquire()
        assertNull(f.pet.lastAmbientPose)
        assertFalse(f.host.canRunAmbient)
        first.close()
        assertFalse(f.host.canRunAmbient)
        second.close()
        assertTrue(f.host.canRunAmbient)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun boundsChangeWithoutNotificationCancelsAtNextFrame() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        f.clock.advanceBy(500)
        val stopped = f.host.currentPlacement
        f.area = AvailableBounds(0, 24, 350, 800)
        f.clock.advanceBy(4000)
        assertEquals(stopped, f.host.currentPlacement)
        assertNull(f.pet.lastAmbientPose)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun updateFailureStopsAndReportsOneFixedReason() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        f.clock.advanceBy(240)
        f.pet.failNextUpdate = true
        f.clock.advanceBy(4000)
        assertEquals(listOf("window_update_failed"), f.failures)
        assertNull(f.pet.lastAmbientPose)
        assertTrue(f.saved.isEmpty())
        assertEquals(0, f.clock.pendingCount)
    }

    @Test fun detachShutdownAndModeChangeFenceOldTurn() {
        listOf<(PetMotionTestFixture) -> Unit>({ it.host.detach() }, { it.host.prepareShutdown() },
            { it.host.setMode(PresenceMode.LOW_DISTURBANCE) }).forEach { stop ->
            val f = active()
            assertTrue(f.host.startAmbientWalk(route(f)) {})
            val old = f.clock.lastTask
            stop(f)
            val stopped = f.host.currentPlacement
            old.deliverEvenIfCancelled()
            f.clock.advanceBy(4000)
            assertEquals(stopped, f.host.currentPlacement)
            assertNull(f.pet.lastAmbientPose)
            assertTrue(f.saved.isEmpty())
        }
    }

    @Test fun nonLoopActionRestoresIdleAtRealDurationAndOldCompletionCannotClearNewAction() {
        val f = active()
        f.host.play(PetAnimation.WAVE)
        assertFalse(f.host.canRunAmbient)
        f.clock.advanceBy(659)
        assertEquals(PetAnimation.WAVE, f.pet.lastAnimation)
        f.clock.advanceBy(1)
        assertEquals(PetAnimation.IDLE, f.pet.lastAnimation)
        assertTrue(f.host.canRunAmbient)
        f.host.play(PetAnimation.WAVE)
        val old = f.clock.lastTask
        f.host.play(PetAnimation.THINKING)
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(10000)
        assertEquals(PetAnimation.THINKING, f.pet.lastAnimation)
        assertFalse(f.host.canRunAmbient)
        f.host.play(PetAnimation.IDLE)
        assertTrue(f.host.canRunAmbient)
    }

    @Test fun rejectsMalformedRoutesAndRepeatedStart() {
        val f = active()
        val r = route(f)
        listOf(r.copy(durationMs = 240), r.copy(pose = AmbientPose.STAND),
            r.copy(target = r.target.copy(y = r.target.y + 1)),
            r.copy(target = PixelOffset(-1, r.target.y)), r.copy(pose = AmbientPose.WALK_RIGHT))
            .forEach { assertFalse(f.host.startAmbientWalk(it) {}) }
        assertTrue(f.host.startAmbientWalk(r) {})
        assertFalse(f.host.startAmbientWalk(r) {})
    }

    @Test fun lowSnapshotPreparesPolicyRouteWithoutMovingWindow() {
        val f = PetMotionTestFixture()
        f.host.attach(PresenceMode.LOW_DISTURBANCE)
        val current = f.host.currentPlacement
        val snapshot = requireNotNull(f.host.ambientGeometrySnapshot())
        assertEquals(328, snapshot.placement.x)
        assertEquals(348, snapshot.placement.y)
        assertEquals(AvailableBounds(0, 24, 400, 800), snapshot.bounds)
        assertEquals(64, snapshot.sizePx)
        assertEquals(8, snapshot.marginPx)
        assertEquals(32, snapshot.edgeTravelPx)
        assertEquals(112, snapshot.inputReservePx)
        assertEquals(PresenceMode.LOW_DISTURBANCE, snapshot.mode)
        assertEquals(current, f.host.currentPlacement)
        val r = PetActivityPolicy.route(PetActivityContext(PetScene.HOME, PetInputState.CLEAR,
            snapshot.mode, false, false, true, true), snapshot.placement, snapshot.bounds,
            snapshot.sizePx, snapshot.marginPx, 0.4f, snapshot.edgeTravelPx, snapshot.inputReservePx)
        assertNotNull(r)
    }

    @Test fun snapshotFailsClosedWhenHiddenTouchingOrBoundsTooSmall() {
        val f = PetMotionTestFixture()
        assertNull(f.host.ambientGeometrySnapshot())
        f.host.attach(PresenceMode.ACTIVE)
        assertNotNull(f.host.ambientGeometrySnapshot())
        val lease = f.host.acquire()
        assertNull(f.host.ambientGeometrySnapshot())
        lease.close()
        f.host.onInteractionStart()
        assertNull(f.host.ambientGeometrySnapshot())
        f.host.onInteractionEnd()
        f.area = AvailableBounds(0, 24, 30, 70)
        assertNull(f.host.ambientGeometrySnapshot())
    }

    @Test fun reentrantSurfacePreemptionDuringTurnCannotResurrectWalkPose() {
        val f = active()
        f.pet.onAmbient = { if (it == AmbientPose.TURN_LEFT) f.host.onInteractionStart() }
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        f.clock.advanceBy(5000)
        assertNull(f.pet.lastAmbientPose)
        assertTrue(f.saved.isEmpty())
        assertEquals(0, f.clock.pendingCount)
    }

    @Test fun stoppingCompletedStandClearsPoseWithoutCancelingNewAction() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        f.clock.advanceBy(2240)
        f.host.stopAmbient()
        assertNull(f.pet.lastAmbientPose)
        assertEquals(1, f.saved.size)
    }

    @Test fun ownWalkKeepsExternalPermissionAndTouchPublishesPreemption() {
        val f = active()
        val signals = mutableListOf<Boolean>()
        f.host.onActivityAvailabilityChanged = { signals += f.host.canRunAmbient }
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        assertTrue(f.host.canRunAmbient)
        assertTrue(signals.isEmpty())
        f.host.onInteractionStart()
        f.host.onInteractionEnd()
        assertEquals(listOf(false, true), signals)
    }

    @Test fun boundsInvalidationPublishesEvenWhenNewGeometryStillPermitsAmbient() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        var signals = 0
        f.host.onActivityAvailabilityChanged = { signals++ }
        f.host.onBoundsChanged()
        assertEquals(1, signals)
        assertTrue(f.host.canRunAmbient)
        assertNull(f.pet.lastAmbientPose)
    }

    @Test fun unknownBoundsReturnsNoSnapshot() {
        val clock = TimedOverlayScheduler()
        val pet = FakePetWindowSurface()
        var unknown = false
        val host = PetOverlayHost(pet, ReplyPanelController(FakeContentWindowSurface(), clock),
            OverlayBoundsResolver(8, 40, 1f), AvailableBoundsProvider {
                if (unknown) error("bounds unavailable") else AvailableBounds(0, 24, 400, 800)
            }, object : PetPositionStore {
                override fun load(): PetAnchor? = null
                override fun save(anchor: PetAnchor) = Unit
            }, 64, clock, { clock.nowMs }, {})
        host.attach(PresenceMode.ACTIVE)
        unknown = true
        assertNull(host.ambientGeometrySnapshot())
    }

    @Test fun arbitraryWalkPoseCannotStartGaitWithoutMovement() {
        val f = active()
        f.host.presentAmbient(AmbientPose.WALK_LEFT)
        assertNull(f.pet.lastAmbientPose)
        f.host.presentAmbient(AmbientPose.BLINK)
        assertEquals(AmbientPose.BLINK, f.pet.lastAmbientPose)
    }

    @Test fun externalStopNotificationMayReenterStopWithoutRecursion() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        val old = f.clock.lastTask
        var signals = 0
        f.host.onActivityAvailabilityChanged = { signals++; f.host.stopAmbient() }
        f.host.stopAmbient()
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(5000)
        assertEquals(1, signals)
        assertNull(f.pet.lastAmbientPose)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun completionCanStartNewRouteAndLateOldFrameCannotCompleteIt() {
        val f = active()
        var finishes = 0
        var secondStarted = false
        assertTrue(f.host.startAmbientWalk(route(f)) {
            finishes++
            val current = f.host.currentPlacement!!
            secondStarted = f.host.startAmbientWalk(PetWalkRoute(PixelOffset(current.x + 20, current.y),
                2000, AmbientPose.WALK_RIGHT)) { finishes++ }
        })
        f.clock.advanceBy(2200)
        val old = f.clock.lastTask
        f.clock.advanceBy(40)
        assertTrue(secondStarted)
        assertEquals(AmbientPose.TURN_RIGHT, f.pet.lastAmbientPose)
        old.deliverEvenIfCancelled()
        assertEquals(1, finishes)
        f.clock.advanceBy(2240)
        assertEquals(2, finishes)
        assertEquals(2, f.saved.size)
    }

    @Test fun synchronousSchedulerCannotResurrectFinishedRoute() {
        var now = 0L
        val tasks = mutableListOf<ScheduledFrame>()
        val scheduler = FrameScheduler { delay, block ->
            now += delay
            block()
            ScheduledFrame {}.also(tasks::add)
        }
        val pet = FakePetWindowSurface()
        val saved = mutableListOf<PetAnchor>()
        val host = PetOverlayHost(pet, ReplyPanelController(FakeContentWindowSurface(), scheduler),
            OverlayBoundsResolver(8, 40, 1f), AvailableBoundsProvider { AvailableBounds(0, 24, 400, 800) },
            object : PetPositionStore {
                override fun load(): PetAnchor? = null
                override fun save(anchor: PetAnchor) { saved += anchor }
            }, 64, scheduler, { now }, { error(it) })
        host.attach(PresenceMode.ACTIVE)
        var finished = 0
        assertTrue(host.startAmbientWalk(PetWalkRoute(PixelOffset(288, 348), 2000, AmbientPose.WALK_LEFT)) {
            finished++
        })
        assertEquals(1, finished)
        assertEquals(listOf(PetAnchor(320, 412)), saved)
        assertEquals(AmbientPose.STAND, pet.lastAmbientPose)
        host.stopAmbient()
        assertNull(pet.lastAmbientPose)
    }

    @Test fun actionSelectedDuringAmbientClearSupersedesOuterAction() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        f.pet.onAmbient = { if (it == null) f.host.play(PetAnimation.WAVE) }
        f.host.play(PetAnimation.THINKING)
        assertEquals(PetAnimation.WAVE, f.pet.lastAnimation)
        f.clock.advanceBy(659)
        assertEquals(PetAnimation.WAVE, f.pet.lastAnimation)
        assertFalse(f.host.canRunAmbient)
        f.clock.advanceBy(1)
        assertEquals(PetAnimation.IDLE, f.pet.lastAnimation)
        assertTrue(f.host.canRunAmbient)
    }

    @Test fun shutdownDuringAmbientClearPreventsOuterActionPlayback() {
        val f = active()
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        val playCalls = f.pet.playCalls
        f.pet.onAmbient = { if (it == null) f.host.prepareShutdown() }
        f.host.play(PetAnimation.THINKING)
        f.clock.advanceBy(10000)
        assertEquals(playCalls, f.pet.playCalls)
        assertFalse(f.host.canRunAmbient)
        assertNull(f.pet.lastAmbientPose)
        assertEquals(0, f.clock.pendingCount)
    }

    @Test fun ambientClearRejectsReentrantRouteAndPoseWithoutResurrectingTimers() {
        val f = active()
        val start = f.host.currentPlacement
        assertTrue(f.host.startAmbientWalk(route(f)) {})
        val old = f.clock.lastTask
        var accepted: Boolean? = null
        f.pet.onAmbient = {
            if (it == null) {
                accepted = f.host.startAmbientWalk(route(f)) {}
                f.host.presentAmbient(AmbientPose.BLINK)
            }
        }
        f.host.stopAmbient()
        assertEquals(false, accepted)
        assertNull(f.pet.lastAmbientPose)
        old.deliverEvenIfCancelled()
        f.clock.advanceBy(5000)
        assertEquals(start, f.host.currentPlacement)
        assertNull(f.pet.lastAmbientPose)
        assertEquals(0, f.clock.pendingCount)
        assertTrue(f.saved.isEmpty())
        assertTrue(f.host.canRunAmbient)
        assertTrue(f.host.startAmbientWalk(route(f)) {})
    }
}
