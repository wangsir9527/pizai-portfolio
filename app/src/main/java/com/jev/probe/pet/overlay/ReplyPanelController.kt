package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.ActionRequestId
import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.pet.core.DismissReason
import com.jev.probe.pet.core.EventId
import com.jev.probe.pet.core.PetEvent
import com.jev.probe.pet.core.RuntimeContextKey
import java.time.Instant
import java.util.UUID

/** Owns exactly one content surface; closing it removes the actual overlay window. */
class ReplyPanelController(
    private val surface: ContentWindowSurface,
    private val scheduler: FrameScheduler,
    private val eventId: () -> EventId = { EventId(UUID.randomUUID().toString()) },
    private val now: () -> Instant = Instant::now,
    private val onBubbleDismissed: (PetEvent.BubbleDismissed) -> Unit = {},
    private val bubbleDurationMs: Long = 4_000
) {
    private data class BubbleDisplay(val id: EventId, var completed: Boolean = false,
        var timeout: ScheduledFrame? = null)
    private data class RetainedCandidates(val values: List<String>, val percents: List<Int>,
        val source: RuntimeContextKey)
    private var display: BubbleDisplay? = null
    private var retainedCandidates: RetainedCandidates? = null
    private var desired: ContentWindowModel? = null
    private var mode: ContentWindowMode? = null
    private var captureHidden = false
    private var desiredVisible = true
    private var panelModel = ReplyPanelUiModel()
    private var menuReturn: ContentWindowModel? = null
    private var lastInteractionOpen = false
    var onFillCandidate: ((String, RuntimeContextKey) -> Unit)? = null
    var onCopyCandidate: ((String) -> Unit)? = null
    var onReanalyze: (() -> Unit)? = null
    var onInteractionChanged: ((Boolean) -> Unit)? = null
    val isInteractionOpen get() = surface.isAttached && mode == ContentWindowMode.INTERACTIVE_PANEL

    val isAttached get() = surface.isAttached
    val isVisible get() = surface.isVisible
    val currentModel get() = desired
    val canShowCandidates get() = panelModel.errorMessage == null

    fun open() = show(ContentWindowMode.INTERACTIVE_PANEL, ContentWindowModel.Panel(panelModel))

    fun render(model: ReplyPanelUiModel) {
        panelModel = model
        if (mode == ContentWindowMode.INTERACTIVE_PANEL)
            show(ContentWindowMode.INTERACTIVE_PANEL, ContentWindowModel.Panel(model))
    }

    fun showCandidates(candidates: List<String>, source: RuntimeContextKey) {
        val retained = retainedCandidates?.takeIf { it.source == source && it.values == candidates }
        retainedCandidates = null
        panelModel = panelModel.copy(candidates = candidates.toList(),
            candidatePercents = retained?.percents.orEmpty(), candidateSource = source)
        open()
    }

    /** Keeps ranked replies invisible until runtime approves them or the user explicitly opens. */
    fun retainCandidates(candidates: List<String>, percents: List<Int>, source: RuntimeContextKey) {
        retainedCandidates = RetainedCandidates(candidates.toList(), percents.toList(), source)
    }

    fun discardRetainedCandidates() { retainedCandidates = null }

    fun openRetainedCandidates() {
        retainedCandidates?.let { retained ->
            panelModel = panelModel.copy(candidates = retained.values,
                candidatePercents = retained.percents, candidateSource = retained.source)
            retainedCandidates = null
        }
        open()
    }

    fun showConfirmation(targetActionId: ActionRequestId, prompt: String) =
        show(ContentWindowMode.INTERACTIVE_PANEL, ContentWindowModel.Confirmation(targetActionId, prompt))

    fun showMenu() {
        if (desired !is ContentWindowModel.Menu)
            menuReturn = desired?.takeIf { it is ContentWindowModel.Panel || it is ContentWindowModel.Confirmation }
        show(ContentWindowMode.INTERACTIVE_PANEL, ContentWindowModel.Menu())
    }

    fun dismissMenu() {
        if (desired !is ContentWindowModel.Menu) return
        val previous = menuReturn
        menuReturn = null
        if (previous == null) close() else show(ContentWindowMode.INTERACTIVE_PANEL, previous)
    }

    fun showPetBubble(text: String, style: BubbleStyle) {
        cancelBubble()
        show(ContentWindowMode.NON_TOUCHABLE_BUBBLE, ContentWindowModel.Bubble(text, style))
        // A failed add never creates a display session or timeout feedback.
        val session = BubbleDisplay(eventId())
        display = session
        session.timeout = scheduler.schedule(bubbleDurationMs) {
            if (display !== session || session.completed) return@schedule
            session.completed = true
            display = null
            try { hidePetBubble() } finally {
                onBubbleDismissed(PetEvent.BubbleDismissed(session.id, now(), DismissReason.TIMEOUT))
            }
        }
    }

    fun hidePetBubble() {
        if (mode == ContentWindowMode.NON_TOUCHABLE_BUBBLE) close()
    }

    fun close() {
        cancelBubble()
        try {
            surface.remove()
            menuReturn = null
            desired = null
            mode = null
        } finally { publishInteractionState() }
    }

    fun reset() {
        close()
        retainedCandidates = null
        panelModel = ReplyPanelUiModel()
    }

    fun setVisible(visible: Boolean) {
        desiredVisible = visible
        if (surface.isAttached) surface.setVisible(visible && !captureHidden)
    }

    fun setCaptureHidden(hidden: Boolean) {
        if (captureHidden == hidden) return
        if (surface.isAttached) surface.setVisible(desiredVisible && !hidden)
        captureHidden = hidden
    }

    fun onBoundsChanged() { if (surface.isAttached) surface.reposition() }

    private fun show(nextMode: ContentWindowMode, model: ContentWindowModel) {
        try {
            if (nextMode != ContentWindowMode.NON_TOUCHABLE_BUBBLE) cancelBubble()
            if (surface.isAttached && mode == nextMode) {
                surface.update(model)
                desired = model
                return
            }
            if (surface.isAttached) surface.remove()
            desired = null
            mode = null
            surface.show(nextMode, model, desiredVisible && !captureHidden)
            desired = model
            mode = nextMode
        } finally { publishInteractionState() }
    }

    private fun publishInteractionState() {
        val open = isInteractionOpen
        if (lastInteractionOpen == open) return
        lastInteractionOpen = open
        onInteractionChanged?.invoke(open)
    }

    private fun cancelBubble() {
        display?.also { it.completed = true; it.timeout?.cancel() }
        display = null
    }
}
