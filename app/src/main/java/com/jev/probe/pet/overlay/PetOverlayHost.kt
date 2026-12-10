package com.jev.probe.pet.overlay

import com.jev.probe.capture.ocr.OverlayVisibilityLease
import com.jev.probe.capture.ocr.OverlayVisibilityLeaseFactory
import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.core.PresenceMode
import java.util.concurrent.atomic.AtomicBoolean

data class PetAmbientGeometrySnapshot(val placement: WindowPlacement, val bounds: AvailableBounds,
    val sizePx: Int, val marginPx: Int, val edgeTravelPx: Int, val inputReservePx: Int,
    val mode: PresenceMode)

/** Coordinates the two real windows and owns screenshot visibility restoration. */
class PetOverlayHost(private val pet: PetWindowSurface, val panel: ReplyPanelController,
    private val resolver: OverlayBoundsResolver, private val bounds: AvailableBoundsProvider,
    private val position: PetPositionStore, private val spriteSizePx: Int,
    private val scheduler: FrameScheduler, nowMillis: () -> Long,
    private val onMotionFailure: (String) -> Unit,
    private val ambientMarginPx: Int = spriteSizePx / 8,
    private val ambientEdgeTravelPx: Int = spriteSizePx / 2,
    private val ambientInputReservePx: Int = (spriteSizePx.toLong() * 7 / 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
) : OverlayVisibilityLeaseFactory {
    private data class AmbientWalk(val area: AvailableBounds, val source: WindowPlacement,
        val route: PetWalkRoute, val onFinished: () -> Unit)
    private var ambientWalk: AmbientWalk? = null
    private var ambientTurn: ScheduledFrame? = null
    private var ambientPose: AmbientPose? = null
    private var ambientPresentationGeneration = 0L
    private var ambientRenderFailed = false
    private var ambientClearDepth = 0
    private var walkingPhase = false
    private var actionGeneration = 0L
    private var actionTask: ScheduledFrame? = null
    private var priorityAction = false
    private var lastAvailability = false
    private var collapsePersistsPosition = true
    /** Also signals external route invalidation (e.g. bounds), even if permission remains true. */
    var onActivityAvailabilityChanged: (() -> Unit)? = null
    var onSoundAvailabilityChanged: (() -> Unit)? = null
    private var lastSoundAvailability = false
    private var lastProactiveSoundAvailability = false
    private val animator = PetPositionAnimator(scheduler, nowMillis)
    private var motionGeneration = 0L
    private var collapseGeneration = 0L
    private var collapseTask: ScheduledFrame? = null
    private var temporarilyExpanded = false
    private var manuallyEdgeDocked = false
    private var interactionInProgress = false
    private var dragging = false
    private var settling = false
    private var suspending = false
    private var motionStopped = false
    private var mode = PresenceMode.LOW_DISTURBANCE
    private var desiredAttached = false
    private var desiredVisible = true
    private var anchor: PetAnchor? = null
    private var placement: WindowPlacement? = null
    private var petGeneration = 0L
    private var hiddenGeneration = 0L
    private var petWasVisible = false
    private var hideDepth = 0

    private val isEdgeDocked get() = mode == PresenceMode.LOW_DISTURBANCE || manuallyEdgeDocked
    private val restingMode get() = if (isEdgeDocked) PresenceMode.LOW_DISTURBANCE else mode

    val isAttached get() = pet.isAttached
    val canPresent get() = desiredAttached && !motionStopped
    val currentPlacement get() = placement
    /** Touch/panel/fixed-position exclusions only stop movement, not a user's sound. */
    val canPlaySound get() = desiredAttached && desiredVisible && !motionStopped &&
        pet.isAttached && pet.isVisible && hideDepth == 0 && !suspending
    /** User interaction excludes unsolicited sounds, while touch/preview keep their own permission. */
    val canPlayProactiveSound get() = canPlaySound && !interactionInProgress && !dragging &&
        (!settling || ambientWalk != null) && !panel.isInteractionOpen && !priorityAction
    /** External permission only: the coordinator owns its busy state; repeated starts are rejected separately. */
    val canRunAmbient get() = desiredAttached && desiredVisible && !motionStopped &&
        pet.isAttached && pet.isVisible && hideDepth == 0 && !suspending &&
        !interactionInProgress && !dragging && (!settling || ambientWalk != null) &&
        !panel.isInteractionOpen && !priorityAction && !ambientRenderFailed

    private fun publishAvailability(force: Boolean = false) {
        try {
            val next = canRunAmbient
            if (force || lastAvailability != next) {
                lastAvailability = next
                onActivityAvailabilityChanged?.invoke()
            }
        } finally {
            // Movement listeners retain their ordering/failure semantics but cannot skip sound safety.
            val sound = canPlaySound
            val proactiveSound = canPlayProactiveSound
            if (lastSoundAvailability != sound || lastProactiveSoundAvailability != proactiveSound) {
                lastSoundAvailability = sound
                lastProactiveSoundAvailability = proactiveSound
                onSoundAvailabilityChanged?.invoke()
            }
        }
    }

    /** LOW uses a prospective horizontal expansion; obtaining this snapshot never moves a window. */
    fun ambientGeometrySnapshot(): PetAmbientGeometrySnapshot? {
        if (!canRunAmbient || ambientEdgeTravelPx < 0 || ambientInputReservePx < 0) return null
        return runCatching {
            val current = placement ?: return null
            val area = bounds.current()
            val prospective = if (isEdgeDocked && !temporarilyExpanded)
                resolver.resolveExpanded(current.anchor, spriteSizePx, area) else current
            if (prospective.y != current.y || !safeWindow(prospective.x, prospective.y, area) ||
                prospective.width != spriteSizePx || prospective.height != spriteSizePx) return null
            PetAmbientGeometrySnapshot(prospective, area, spriteSizePx, ambientMarginPx,
                ambientEdgeTravelPx, ambientInputReservePx, mode)
        }.getOrNull()
    }

    fun startAmbientWalk(route: PetWalkRoute, onFinished: () -> Unit): Boolean {
        if (ambientClearDepth > 0 || !canRunAmbient || ambientWalk != null) return false
        val current = placement ?: return false
        val area = runCatching { bounds.current() }.getOrNull() ?: return false
        val source = if (isEdgeDocked && !temporarilyExpanded)
            resolver.resolveExpanded(current.anchor, spriteSizePx, area) else current
        if (source.y != current.y || !safeWindow(source.x, source.y, area) ||
            !safeWindow(route.target.x, route.target.y, area) || route.target.y != source.y ||
            route.durationMs !in 2000L..6000L ||
            !(route.pose == AmbientPose.WALK_LEFT && route.target.x < source.x ||
                route.pose == AmbientPose.WALK_RIGHT && route.target.x > source.x)) return false
        cancelMotionAndCollapse()
        val walk = AmbientWalk(area, source, route, onFinished)
        ambientWalk = walk
        publishAvailability()
        // The callback can synchronously preempt this request.
        if (ambientWalk !== walk) return true
        runAsyncMotion {
            if (source != current) {
                temporarilyExpanded = true
                settle(source, persist = false) { beginAmbientTurn(walk) }
            } else beginAmbientTurn(walk)
        }
        return true
    }

    private fun safeWindow(x: Int, y: Int, area: AvailableBounds): Boolean {
        if (spriteSizePx <= 0 || ambientMarginPx < 0) return false
        val margin = ambientMarginPx.toLong()
        return x.toLong() >= area.left.toLong() + margin &&
            y.toLong() >= area.top.toLong() + margin &&
            x.toLong() + spriteSizePx <= area.right.toLong() - margin &&
            y.toLong() + spriteSizePx <= area.bottom.toLong() - margin
    }

    private fun validWalk(walk: AmbientWalk): Boolean = ambientWalk === walk &&
        desiredAttached && pet.isAttached && pet.isVisible && !motionStopped && hideDepth == 0 &&
        !suspending && !interactionInProgress && !dragging && !panel.isInteractionOpen && !priorityAction &&
        bounds.current() == walk.area && safeWindow(walk.source.x, walk.source.y, walk.area) &&
        safeWindow(walk.route.target.x, walk.route.target.y, walk.area)

    private fun beginAmbientTurn(walk: AmbientWalk) {
        if (!validWalk(walk)) { stopAmbient(); return }
        presentAmbient(if (walk.route.pose == AmbientPose.WALK_LEFT) AmbientPose.TURN_LEFT else AmbientPose.TURN_RIGHT)
        if (!validWalk(walk)) return
        // A distinct 240ms turn precedes the route's 2–6s walking duration.
        val task = scheduler.schedule(240) {
            if (ambientWalk !== walk) return@schedule
            ambientTurn = null
            runAsyncMotion { beginAmbientMovement(walk) }
        }
        if (ambientWalk === walk) ambientTurn = task else task.cancel()
    }

    private fun beginAmbientMovement(walk: AmbientWalk) {
        if (!validWalk(walk)) { stopAmbient(); return }
        val current = placement ?: return
        walkingPhase = true
        presentAmbient(walk.route.pose)
        if (!validWalk(walk)) return
        animator.animate(PixelOffset(current.x, current.y), walk.route.target, { offset ->
            runAsyncMotion {
                if (!validWalk(walk) || !safeWindow(offset.x, offset.y, walk.area)) {
                    stopAmbient()
                } else applyPlacement(walk.source.copy(x = offset.x, y = offset.y,
                    anchor = resolver.footAnchor(offset.x, offset.y, spriteSizePx)))
            }
        }, {
            runAsyncMotion {
                if (!validWalk(walk)) { stopAmbient(); return@runAsyncMotion }
                walkingPhase = false
                presentAmbient(AmbientPose.STAND)
                if (!validWalk(walk)) return@runAsyncMotion
                position.save(requireNotNull(placement).anchor)
                ambientWalk = null
                collapsePersistsPosition = false
                scheduleCollapseIfIdle()
                walk.onFinished()
                publishAvailability()
            }
        }, durationMillis = walk.route.durationMs, linear = true)
    }

    fun presentAmbient(pose: AmbientPose?) {
        if (ambientClearDepth > 0) return
        if ((pose == AmbientPose.WALK_LEFT || pose == AmbientPose.WALK_RIGHT) &&
            (ambientWalk == null || !walkingPhase)) return
        if (pose != null && (motionStopped || !desiredAttached || !pet.isAttached || !pet.isVisible ||
                hideDepth > 0 || suspending || interactionInProgress || dragging ||
                panel.isInteractionOpen || priorityAction || ambientRenderFailed)) return
        if (ambientPose != pose) {
            val mine = ++ambientPresentationGeneration
            pet.setAmbientRenderFailureListener(if (pose == null) null else {
                { onAmbientRenderingFailed(mine) }
            })
        }
        ambientPose = pose
        pet.presentAmbient(pose)
    }

    private fun onAmbientRenderingFailed(mine: Long) {
        if (mine != ambientPresentationGeneration || ambientPose == null ||
            motionStopped || !desiredAttached || !pet.isAttached || !pet.isVisible || priorityAction) return
        // A failed renderer cannot safely retry autonomous work in the same window instance.
        // This latch is reset only after a genuinely new surface attachment succeeds.
        ambientRenderFailed = true
        cancelMotionAndCollapse()
        onMotionFailure("resource_render_failed")
        publishAvailability()
    }

    private fun clearAmbient() {
        // Clearing can synchronously reenter through the surface; it must not create a new owner.
        ambientClearDepth++
        try {
            ambientPresentationGeneration++
            pet.setAmbientRenderFailureListener(null)
            ambientWalk = null
            walkingPhase = false
            ambientTurn?.cancel()
            ambientTurn = null
            if (ambientPose != null) { ambientPose = null; pet.presentAmbient(null) }
        } finally { ambientClearDepth-- }
    }

    fun stopAmbient() {
        val hadAmbient = ambientWalk != null || ambientPose != null
        if (ambientWalk != null) cancelMotion()
        clearAmbient()
        publishAvailability(force = hadAmbient)
    }

    fun attach(mode: PresenceMode) {
        if (motionStopped) return
        if (pet.isAttached && desiredAttached) { setMode(mode); return }
        cancelMotionAndCollapse()
        temporarilyExpanded = false
        manuallyEdgeDocked = false
        this.mode = mode
        desiredAttached = true
        desiredVisible = true
        val area = bounds.current()
        val initial = anchor ?: position.load() ?: PetAnchor(area.right, area.top + area.height / 2)
        val next = resolver.resolve(initial, spriteSizePx, mode, area)
        if (!pet.isAttached) {
            petGeneration++
            pet.attach(next)
            ambientRenderFailed = false
        } else pet.update(next)
        placement = next
        anchor = next.anchor
        refreshDockPose()
        if (hideDepth > 0) pet.setVisible(false)
        panel.setCaptureHidden(hideDepth > 0)
        publishAvailability()
    }

    fun detach() {
        desiredAttached = false
        try {
            cancelMotionAndCollapse()
            interactionInProgress = false
            dragging = false
            temporarilyExpanded = false
            manuallyEdgeDocked = false
            cancelAction()
            petGeneration++
            placement = null
            try { panel.reset() } finally { pet.remove() }
        } finally {
            // A revoked/throwing window still invalidates audio permission immediately on return.
            publishAvailability()
        }
    }

    /** Terminal fence before runtime shutdown awaits background work. */
    fun prepareShutdown() {
        motionStopped = true
        desiredAttached = false
        cancelMotionAndCollapse()
        interactionInProgress = false
        dragging = false
        cancelAction()
        refreshDockPose()
        pet.pauseAnimations()
        publishAvailability()
    }

    fun setMode(mode: PresenceMode) {
        if (this.mode == mode) return
        cancelMotionAndCollapse()
        this.mode = mode
        temporarilyExpanded = false
        manuallyEdgeDocked = false
        if (pet.isAttached) onBoundsChanged()
        publishAvailability()
    }

    fun setPresence(visible: Boolean, expanded: Boolean) {
        if (motionStopped) return
        if (!visible) { detach(); return }
        if (!pet.isAttached) attach(mode)
        // Runtime tap delivery may lag behind the next DOWN; the current finger wins.
        if (expanded && isEdgeDocked && !interactionInProgress && !dragging) {
            cancelMotionAndCollapse()
            temporarilyExpanded = true
            collapsePersistsPosition = true
            val current = placement ?: return
            settle(resolver.resolveExpanded(current.anchor, spriteSizePx, bounds.current()),
                persist = false, afterSettled = ::scheduleCollapseIfIdle)
        }
    }

    private fun cancelAction() {
        actionGeneration++
        actionTask?.cancel()
        actionTask = null
        priorityAction = false
    }

    fun play(animation: PetAnimation) {
        if (motionStopped || !pet.isAttached) return
        cancelAction()
        val mine = actionGeneration
        priorityAction = animation != PetAnimation.IDLE
        cancelMotionAndCollapse()
        // A synchronous clear callback may select a newer action or shut this host down.
        if (mine != actionGeneration || motionStopped || !desiredAttached || !pet.isAttached) return
        try { pet.play(animation) } catch (error: Exception) {
            cancelAction()
            publishAvailability()
            throw error
        }
        if (mine != actionGeneration || motionStopped || !desiredAttached || !pet.isAttached) return
        val spec = PetAnimationCatalog.animation(animation)
        if (priorityAction && !spec.loop) {
            val task = scheduler.schedule(spec.frames.sumOf { it.durationMs }) {
                if (mine != actionGeneration || motionStopped || !desiredAttached || !pet.isAttached) return@schedule
                actionTask = null
                runAsyncMotion { play(PetAnimation.IDLE) }
            }
            if (mine == actionGeneration) actionTask = task else task.cancel()
        }
        refreshDockPose()
        scheduleCollapseIfIdle()
        publishAvailability()
    }

    fun onInteractionStart() {
        if (motionStopped) return
        interactionInProgress = true
        cancelMotionAndCollapse()
        refreshDockPose()
        publishAvailability()
    }
    fun onInteractionEnd() {
        interactionInProgress = false
        refreshDockPose()
        if (!dragging) scheduleCollapseIfIdle()
        publishAvailability()
    }
    fun onTouchFailure() {
        cancelMotionAndCollapse()
        interactionInProgress = false
        dragging = false
        refreshDockPose()
        onMotionFailure("touch_failed")
        publishAvailability()
    }
    fun onDragCancel() {
        cancelMotionAndCollapse()
        interactionInProgress = false
        dragging = false
        if (suspending || hideDepth > 0 || !desiredAttached || !pet.isAttached || !pet.isVisible) return
        val current = placement ?: return
        val target = if (temporarilyExpanded) resolver.resolveExpanded(current.anchor, spriteSizePx, bounds.current())
            else resolver.resolve(current.anchor, spriteSizePx, restingMode, bounds.current())
        settle(target, persist = false, afterSettled = ::scheduleCollapseIfIdle)
    }
    fun onPanelInteractionChanged(open: Boolean) {
        if (open) cancelMotionAndCollapse() else cancelCollapse()
        if (!open) scheduleCollapseIfIdle()
        publishAvailability()
    }

    fun onDrag(windowX: Int, windowY: Int) {
        if (!desiredAttached || !pet.isAttached || suspending || hideDepth > 0) return
        if (!dragging) cancelMotionAndCollapse()
        dragging = true
        interactionInProgress = true
        applyPlacement(resolver.clampDuringDrag(windowX, windowY, spriteSizePx, bounds.current()))
        publishAvailability()
    }

    fun onDragEnd(windowX: Int, windowY: Int) {
        if (!desiredAttached || !pet.isAttached || suspending || hideDepth > 0) return
        dragging = false
        interactionInProgress = false
        temporarilyExpanded = false
        collapsePersistsPosition = true
        val area = bounds.current()
        manuallyEdgeDocked = mode == PresenceMode.ACTIVE &&
            resolver.isNearEdgeAfterDrag(windowX, spriteSizePx, area)
        val next = resolver.snapAfterDrag(windowX, windowY, spriteSizePx, restingMode, area)
        settle(next, persist = true)
    }

    private fun applyPlacement(next: WindowPlacement) {
        pet.update(next)
        placement = next
        anchor = next.anchor
        refreshDockPose()
        panel.onBoundsChanged()
    }

    private fun refreshDockPose() {
        val current = placement ?: return
        if (!pet.isAttached) return
        val area = bounds.current()
        val side = if (current.anchor.x <= area.left + area.width / 2) DockSide.LEFT else DockSide.RIGHT
        val collapsed = resolver.resolve(current.anchor, spriteSizePx, PresenceMode.LOW_DISTURBANCE, area)
        val expanded = resolver.resolveExpanded(current.anchor, spriteSizePx, area)
        val distance = collapsed.x - expanded.x
        val amount = if (!isEdgeDocked || dragging || distance == 0) 0f
            else ((current.x - expanded.x).toFloat() / distance).coerceIn(0f, 1f)
        // Pose follows the existing position animation; it never owns another window or timer.
        pet.presentDock(side, amount, idle = !settling && !interactionInProgress && !motionStopped)
    }

    private fun cancelMotion() { motionGeneration++; animator.cancel(); settling = false }
    private fun cancelCollapse() {
        collapseGeneration++
        collapseTask?.cancel()
        collapseTask = null
    }
    private fun cancelMotionAndCollapse() { cancelCollapse(); cancelMotion(); clearAmbient() }

    private fun scheduleCollapseIfIdle() {
        if (collapseTask != null || !isEdgeDocked || !temporarilyExpanded ||
            interactionInProgress || dragging || settling || ambientWalk != null || priorityAction || panel.isInteractionOpen || hideDepth > 0 ||
            suspending || !desiredAttached || !pet.isAttached || !pet.isVisible) return
        val mine = collapseGeneration
        collapseTask = scheduler.schedule(8000) {
            if (mine != collapseGeneration) return@schedule
            collapseTask = null
            if (interactionInProgress || panel.isInteractionOpen || hideDepth > 0 || suspending ||
                !desiredAttached || !pet.isAttached) return@schedule
            temporarilyExpanded = false
            clearAmbient()
            val current = placement ?: return@schedule
            runAsyncMotion {
                settle(resolver.resolve(current.anchor, spriteSizePx, PresenceMode.LOW_DISTURBANCE,
                    bounds.current()), persist = collapsePersistsPosition)
            }
        }
    }

    private fun runAsyncMotion(block: () -> Unit) {
        try { block() } catch (_: Exception) {
            cancelMotionAndCollapse()
            onMotionFailure("window_update_failed")
            publishAvailability()
        }
    }

    private fun settle(target: WindowPlacement, persist: Boolean, afterSettled: () -> Unit = {}) {
        cancelMotion()
        val current = placement ?: return
        val mine = motionGeneration
        settling = true
        publishAvailability()
        refreshDockPose()
        var synchronous = true
        try {
            animator.animate(PixelOffset(current.x, current.y), PixelOffset(target.x, target.y), { offset ->
                if (mine == motionGeneration && desiredAttached && pet.isAttached && hideDepth == 0 && !suspending) {
                    val area = bounds.current()
                    val walk = ambientWalk
                    if (walk != null && area != walk.area) { stopAmbient(); return@animate }
                    val foot = resolver.footAnchor(offset.x, offset.y, spriteSizePx)
                    val next = if (offset == PixelOffset(target.x, target.y)) target else
                        target.copy(x = offset.x, y = offset.y, anchor = PetAnchor(
                            foot.x.coerceIn(area.left, area.right), foot.y.coerceIn(area.top, area.bottom)))
                    if (synchronous) applyPlacement(next)
                    else runAsyncMotion { applyPlacement(next) }
                }
            }) {
                if (mine == motionGeneration && desiredAttached && pet.isAttached && hideDepth == 0 && !suspending) {
                    settling = false
                    val finish = {
                        refreshDockPose()
                        if (persist) position.save(target.anchor)
                        afterSettled()
                        publishAvailability()
                    }
                    if (synchronous) finish() else runAsyncMotion(finish)
                }
            }
        } catch (error: Exception) { cancelMotionAndCollapse(); throw error }
        finally { synchronous = false }
    }

    fun onBoundsChanged() {
        if (!desiredAttached || !pet.isAttached) return
        cancelMotionAndCollapse()
        val area = bounds.current()
        val current = placement ?: return
        val next = when {
            dragging -> resolver.clampDuringDrag(current.x, current.y, spriteSizePx, area)
            temporarilyExpanded -> resolver.resolveExpanded(current.anchor, spriteSizePx, area)
            else -> resolver.resolve(current.anchor, spriteSizePx, restingMode, area)
        }
        applyPlacement(next)
        scheduleCollapseIfIdle()
        publishAvailability(force = true)
    }

    override fun acquire(): OverlayVisibilityLease {
        if (hideDepth == 0) {
            suspending = true
            cancelMotionAndCollapse()
            hiddenGeneration = petGeneration
            petWasVisible = pet.isAttached && pet.isVisible
            var petHidden = false
            try {
                if (petWasVisible) { pet.setVisible(false); petHidden = true }
                panel.setCaptureHidden(true)
            } catch (error: Throwable) {
                if (desiredAttached) runCatching { panel.setCaptureHidden(false) }
                if (desiredAttached && petHidden && pet.isAttached && petGeneration == hiddenGeneration)
                    runCatching { pet.setVisible(true) }
                suspending = false
                scheduleCollapseIfIdle()
                throw error
            }
        }
        hideDepth++
        suspending = false
        publishAvailability()
        val released = AtomicBoolean(false)
        return OverlayVisibilityLease {
            if (!released.compareAndSet(false, true)) return@OverlayVisibilityLease
            hideDepth--
            if (hideDepth != 0) return@OverlayVisibilityLease
            // Each restoration is independent; a revoked surface cannot strand the other.
            if (desiredAttached) runCatching { panel.setCaptureHidden(false) }
            if (desiredAttached && desiredVisible && pet.isAttached &&
                (petGeneration != hiddenGeneration || petWasVisible))
                runCatching { pet.setVisible(true) }
            if (desiredAttached && pet.isAttached) runCatching { onBoundsChanged() }
            publishAvailability()
        }
    }
}
