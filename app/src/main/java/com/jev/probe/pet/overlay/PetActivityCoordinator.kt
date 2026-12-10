package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode

/** Owns the single autonomous wait; the host owns movement and action timing. */
class PetActivityCoordinator(private val host: PetOverlayHost,
    private val scheduler: FrameScheduler, private val nowMillis: () -> Long,
    private val random: () -> Float) : AutoCloseable {
    private var context: PetActivityContext? = null
    private var pending: ScheduledFrame? = null
    private var generation = 0L
    private var busy = false
    private var stopping = false
    private var closed = false
    private var nextActivity = 0
    private val previousListener = host.onActivityAvailabilityChanged
    // Close restores only our own slot. A later composition wrapper remains its owner's responsibility.
    private val listener: () -> Unit = {
        if (!stopping) {
            if (!closed) revoke()
            previousListener?.invoke()
            scheduleNext()
        }
    }

    init { host.onActivityAvailabilityChanged = listener }

    fun update(context: PetActivityContext) {
        if (closed || this.context == context) return
        this.context = context
        nextActivity = 0
        revoke()
        scheduleNext()
    }

    private fun eligible(): PetActivityContext? = context?.takeIf {
        !closed && !stopping && host.canRunAmbient && it.input == PetInputState.CLEAR &&
            !it.fixedPosition && !it.interactive && it.unlocked && it.permitted &&
            (it.scene == PetScene.HOME ||
                it.scene == PetScene.CHAT && it.mode == PresenceMode.ACTIVE)
    }

    private fun revoke() {
        generation++
        pending?.cancel()
        pending = null
        busy = false
        stopping = true
        try { host.stopAmbient() } finally { stopping = false }
    }

    private fun scheduleNext() {
        if (pending != null || busy) return
        val active = eligible() ?: return
        val delay = try { PetActivityPolicy.nextDelayMs(active.mode, random()) }
            catch (_: IllegalArgumentException) { return }
        val mine = generation
        val due = nowMillis() + delay
        val task = scheduler.schedule(delay) {
            if (closed || mine != generation || nowMillis() < due) return@schedule
            pending = null
            try { perform(mine) } catch (_: Exception) {
                // Resource failures are recorded by the rendering surface. Cancel this round;
                // never substitute a standing sprite or keep moving without real frames.
                revoke()
            }
        }
        if (!closed && mine == generation && !busy) pending = task else task.cancel()
    }

    private fun perform(mine: Long) {
        val active = eligible() ?: return
        val geometry = host.ambientGeometrySnapshot() ?: return
        if (geometry.mode != active.mode) return
        if (nextActivity == 0) {
            val route = PetActivityPolicy.route(active, geometry.placement, geometry.bounds,
                geometry.sizePx, geometry.marginPx, random(), geometry.edgeTravelPx,
                geometry.inputReservePx) ?: return
            busy = true
            val accepted = host.startAmbientWalk(route) {
                if (closed || mine != generation) return@startAmbientWalk
                busy = false
                nextActivity = 1
                scheduleNext()
            }
            if (mine == generation && !accepted) busy = false
        } else {
            // Never expand a docked LOW pet just to blink, wag its tail, or turn its head.
            if (geometry.placement == host.currentPlacement) {
                val pose = listOf(AmbientPose.BLINK, AmbientPose.TAIL,
                    AmbientPose.TURN_LEFT, AmbientPose.TURN_RIGHT)[nextActivity - 1]
                host.presentAmbient(pose)
            }
            if (closed || mine != generation) return
            nextActivity = (nextActivity + 1) % 5
            scheduleNext()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        revoke()
        if (host.onActivityAvailabilityChanged === listener)
            host.onActivityAvailabilityChanged = previousListener
    }
}
