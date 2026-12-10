package com.jev.probe.pet.core

/** Deterministic value transition. Identity freshness is checked by PetRuntime before this is called. */
object PetReducer {
    fun reduce(state: PetState, event: PetEvent): PetState = when (event) {
        is PetEvent.ChatObserved -> {
            val active = state.context.source
            if (active?.requestId != null && active.copy(requestId = null) == event.source) state
            else state.copy(
                mood = if (event.latestFromUser) PetMood.CURIOUS else state.mood,
                activity = PetActivity.OBSERVING,
                context = state.context.copy(source = event.source, lastFailure = null)
            )
        }
        is PetEvent.AnalysisStarted -> state.copy(activity = PetActivity.ANALYZING,
            mood = PetMood.THINKING,
            context = state.context.copy(source = event.source, lastFailure = null))
        is PetEvent.AnalysisCompleted -> state.copy(
            activity = if (event.candidates.isEmpty()) PetActivity.IDLE else PetActivity.RESPONDING,
            mood = when {
                event.scene.risk == SceneRisk.HIGH || event.scene.sentiment == SceneSentiment.LOW -> PetMood.CONCERNED
                event.scene.sentiment == SceneSentiment.POSITIVE -> PetMood.PROUD
                else -> PetMood.CURIOUS
            },
            context = state.context.copy(source = event.source,
                isSensitiveScene = event.scene.sensitivity == SceneSensitivity.SENSITIVE,
                sceneRisk = event.scene.risk, lastFailure = null)
        )
        is PetEvent.AnalysisFailed -> state.copy(activity = PetActivity.IDLE,
            context = state.context.copy(source = event.source,
                lastFailure = RuntimeFailure(event.reason, event.retryable)))
        is PetEvent.PetTapped -> state.copy(lastInteractionAt = event.occurredAt,
            teasingAcceptance = (state.teasingAcceptance + 0.1f).coerceAtMost(1f),
            context = state.context.copy(dismissalStreak = 0, ignoredStreak = 0))
        is PetEvent.BubbleDismissed -> when (event.reason) {
            DismissReason.USER_CLOSED -> state.copy(
                teasingAcceptance = (state.teasingAcceptance - 0.15f).coerceAtLeast(0f),
                context = state.context.copy(dismissalStreak =
                    (state.context.dismissalStreak.coerceIn(0, 100) + 1).coerceAtMost(100))
            )
            DismissReason.TIMEOUT -> state.copy(context = state.context.copy(ignoredStreak =
                (state.context.ignoredStreak.coerceIn(0, 100) + 1).coerceAtMost(100)))
            DismissReason.REPLACED -> state
        }
        is PetEvent.ModeChanged -> state.copy(presenceMode = event.mode)
    }.normalized()
}
