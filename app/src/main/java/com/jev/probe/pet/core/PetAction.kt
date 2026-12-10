package com.jev.probe.pet.core

sealed interface PetAction {
    val type: ActionType
    data class PlayAnimation(val animation: PetAnimation) : PetAction { override val type = ActionType.ANIMATION }
    data class ShowPetBubble(val text: String, val style: BubbleStyle = BubbleStyle.NORMAL) : PetAction {
        override val type = ActionType.PET_BUBBLE
    }
    data object HidePetBubble : PetAction { override val type = ActionType.PET_BUBBLE }
    data class SetOverlayPresence(val visible: Boolean, val expanded: Boolean = false) : PetAction {
        override val type = ActionType.OVERLAY
    }
    data object OpenReplyPanel : PetAction { override val type = ActionType.REPLY_PANEL }
    data class ShowReplyCandidates(val candidates: List<String>, val source: RuntimeContextKey) : PetAction {
        override val type = ActionType.REPLY_PANEL
        init { require(source.requestId != null) }
    }
    data class RequestConfirmation(val description: String) : PetAction { override val type = ActionType.CONFIRMATION }
}

/** Callers cannot attach an origin, permission, risk, or budget to an action. */
data class ActionRequest(val id: ActionRequestId, val action: PetAction)
data class ActionProposal(val request: ActionRequest, val expected: RuntimeContextKey) {
    init { require(expected.requestId != null) }
}
