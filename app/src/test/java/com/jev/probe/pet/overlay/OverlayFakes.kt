package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PetAnimation

internal class FakePetWindowSurface : PetWindowSurface {
    private var attached = false
    private var visible = false
    override val isAttached get() = attached
    override val isVisible get() = visible
    var restoreCalls = 0
    var playCalls = 0
    var lastAnimation: PetAnimation? = null
    var lastAmbientPose: AmbientPose? = null
    var failNextPlay = false
    var failNextAttach = false
    var failNextHide = false
    var failNextRestore = false
    var failNextRemove = false
    var failNextUpdate = false
    var onHide: (() -> Unit)? = null
    var onAmbient: ((AmbientPose?) -> Unit)? = null
    var ambientFailureListener: (() -> Unit)? = null
    var lastPlacement: WindowPlacement? = null
    var onLongPress: (() -> Unit)? = null
    fun longPress() = requireNotNull(onLongPress).invoke()
    override fun attach(placement: WindowPlacement) {
        if (failNextAttach) { failNextAttach = false; throw IllegalStateException("permission revoked") }
        attached = true
        visible = true
        lastPlacement = placement
    }
    override fun update(placement: WindowPlacement) {
        if (failNextUpdate) { failNextUpdate = false; throw IllegalStateException("update failed") }
        lastPlacement = placement
    }
    override fun play(animation: PetAnimation) {
        if (failNextPlay) { failNextPlay = false; throw IllegalStateException("private secret exception text") }
        playCalls++
        lastAnimation = animation
    }
    override fun presentDock(side: DockSide, amount: Float, idle: Boolean) = Unit
    override fun presentAmbient(pose: AmbientPose?) { lastAmbientPose = pose; onAmbient?.invoke(pose) }
    override fun setAmbientRenderFailureListener(listener: (() -> Unit)?) { ambientFailureListener = listener }
    override fun pauseAnimations() = Unit
    override fun setVisible(visible: Boolean) {
        if (!visible && failNextHide) { failNextHide = false; throw IllegalStateException("hide failed") }
        if (visible && failNextRestore) { failNextRestore = false; throw IllegalStateException("restore failed") }
        if (visible) restoreCalls++
        this.visible = visible
        if (!visible) onHide?.invoke()
    }
    override fun remove() {
        if (failNextRemove) { failNextRemove = false; throw IllegalStateException("remove failed") }
        attached = false; visible = false
    }
}

internal class FakeContentWindowSurface : ContentWindowSurface {
    private var attached = false
    private var visible = false
    override val isAttached get() = attached
    override val isVisible get() = visible
    var mode: ContentWindowMode? = null
    var model: ContentWindowModel? = null
    var showCalls = 0
    val visibleAtShow = mutableListOf<Boolean>()
    var removeCalls = 0
    var restoreCalls = 0
    var repositionCalls = 0
    var failNextShow = false
    var failNextHide = false
    var failNextRestore = false
    var failNextRemove = false
    var onMenuAction: ((PetMenuAction) -> Unit)? = null
    fun selectMenuAction(action: PetMenuAction) = requireNotNull(onMenuAction).invoke(action)
    override fun show(mode: ContentWindowMode, model: ContentWindowModel, initiallyVisible: Boolean) {
        if (failNextShow) { failNextShow = false; throw IllegalStateException("show failed") }
        check(!isAttached) { "content must remove before a new add" }
        attached = true
        visible = initiallyVisible
        visibleAtShow += visible
        this.mode = mode
        this.model = model
        showCalls++
    }
    override fun update(model: ContentWindowModel) { check(isAttached); this.model = model }
    override fun reposition() { repositionCalls++ }
    override fun setVisible(visible: Boolean) {
        if (!visible && failNextHide) { failNextHide = false; throw IllegalStateException("hide failed") }
        if (visible && failNextRestore) { failNextRestore = false; throw IllegalStateException("restore failed") }
        if (visible) restoreCalls++
        this.visible = visible
    }
    override fun remove() {
        if (failNextRemove) { failNextRemove = false; throw IllegalStateException("remove failed") }
        if (isAttached) removeCalls++; attached = false; visible = false; mode = null; model = null
    }
}

internal class FakeBubbleScheduler : FrameScheduler {
    internal class Task(val block: () -> Unit, var cancelled: Boolean = false) : ScheduledFrame {
        override fun cancel() { cancelled = true }
        fun fire() = block()
    }
    val tasks = mutableListOf<Task>()
    override fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame =
        Task(block).also(tasks::add)
    fun fireLatest() = tasks.last().fire()
}
