package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.ActionRequestId
import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.core.RuntimeContextKey

interface PetWindowSurface {
    /** Owns a registered window, including the interval before its first draw. */
    val isAttached: Boolean
    val isVisible: Boolean
    fun attach(placement: WindowPlacement)
    fun update(placement: WindowPlacement)
    fun play(animation: PetAnimation)
    fun presentAmbient(pose: AmbientPose?)
    /** The current presentation owns this listener; clearing it fences late image callbacks. */
    fun setAmbientRenderFailureListener(listener: (() -> Unit)?)
    fun presentDock(side: DockSide, amount: Float, idle: Boolean)
    fun pauseAnimations()
    fun setVisible(visible: Boolean)
    fun remove()
}

enum class DockSide { LEFT, RIGHT }

enum class ContentWindowMode { NON_TOUCHABLE_BUBBLE, INTERACTIVE_PANEL }
enum class PetMenuAction { ANALYZE, VOICE_CHAT, OCR_ONCE, SAVE_CONTACT, SETTINGS, HIDE_ONCE, CANCEL }
data class ReplyPanelUiModel(
    val analysisStarted: Boolean = false,
    val loading: Boolean = false,
    val contextNoteCount: Int = 0,
    val contextHistoryCount: Int = 0,
    val contextSummary: String? = null,
    val captureNote: String? = null,
    val dangerText: String? = null,
    val intentText: String? = null,
    val candidates: List<String> = emptyList(),
    val candidatePercents: List<Int> = emptyList(),
    val candidateSource: RuntimeContextKey? = null,
    val errorMessage: String? = null
) {
    val analysisActionLabel get() = if (analysisStarted) "重新分析" else "分析当前对话"
}
sealed interface ContentWindowModel {
    data class Bubble(val text: String, val style: BubbleStyle) : ContentWindowModel
    data class Panel(val model: ReplyPanelUiModel) : ContentWindowModel
    data class Confirmation(val targetActionId: ActionRequestId, val prompt: String) : ContentWindowModel
    data class Menu(val actions: List<PetMenuAction> = PetMenuAction.entries) : ContentWindowModel
}
interface ContentWindowSurface {
    /** Owns a registered window, including the interval before its first draw. */
    val isAttached: Boolean
    val isVisible: Boolean
    fun show(mode: ContentWindowMode, model: ContentWindowModel, initiallyVisible: Boolean)
    fun update(model: ContentWindowModel)
    fun reposition()
    fun setVisible(visible: Boolean)
    fun remove()
}

interface PetPositionStore {
    fun load(): PetAnchor?
    fun save(anchor: PetAnchor)
}
