package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.ActionType
import com.jev.probe.pet.core.PetState
import com.jev.probe.pet.runtime.RuntimeHealth
import java.time.Instant

enum class BrainInvocationDecision {
    ALLOWED,
    BUDGET_EXHAUSTED,
    COOLDOWN,
    USER_FEEDBACK,
    RUNTIME_UNAVAILABLE,
    PRIVACY_DENIED
}

/** Cheap local gates that must pass before any model or memory work starts. */
class BrainInvocationPolicy {
    fun evaluate(
        state: PetState,
        health: RuntimeHealth,
        now: Instant,
        mayUseCurrentScene: Boolean
    ): BrainInvocationDecision = when {
        health != RuntimeHealth.READY -> BrainInvocationDecision.RUNTIME_UNAVAILABLE
        !mayUseCurrentScene -> BrainInvocationDecision.PRIVACY_DENIED
        state.proactiveBudget <= 0 -> BrainInvocationDecision.BUDGET_EXHAUSTED
        state.cooldowns[ActionType.PET_BUBBLE]?.isAfter(now) == true ->
            BrainInvocationDecision.COOLDOWN
        state.context.dismissalStreak >= 3 || state.context.ignoredStreak >= 3 ->
            BrainInvocationDecision.USER_FEEDBACK
        else -> BrainInvocationDecision.ALLOWED
    }
}
