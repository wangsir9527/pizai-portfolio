package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.*

fun interface PetActionPlanner {
    fun plan(event: PetEvent, state: PetState, ids: PetIdGenerator, random: PetRandom): List<ActionRequest>
}

/** Synchronous local UI intents. Semantic text is supplied separately by PetBrain. */
class LocalPetActionPlanner : PetActionPlanner {
    override fun plan(event: PetEvent, state: PetState, ids: PetIdGenerator, random: PetRandom): List<ActionRequest> {
        val actions: List<PetAction> = when (event) {
            is PetEvent.ChatObserved -> listOf(PetAction.PlayAnimation(PetAnimation.CURIOUS))
            is PetEvent.AnalysisStarted -> listOf(PetAction.PlayAnimation(PetAnimation.THINKING))
            is PetEvent.AnalysisCompleted -> if (event.candidates.isEmpty())
                listOf(PetAction.PlayAnimation(PetAnimation.IDLE))
                else listOf(PetAction.ShowReplyCandidates(event.candidates, event.source))
            is PetEvent.AnalysisFailed -> listOf(PetAction.PlayAnimation(PetAnimation.CONCERNED))
            is PetEvent.PetTapped -> listOf(PetAction.SetOverlayPresence(true, true), PetAction.OpenReplyPanel)
            is PetEvent.BubbleDismissed -> listOf(PetAction.HidePetBubble)
            is PetEvent.ModeChanged -> listOf(PetAction.SetOverlayPresence(true, event.mode == PresenceMode.ACTIVE))
        }
        return actions.map { ActionRequest(ActionRequestId(ids.next()), it) }
    }
}
