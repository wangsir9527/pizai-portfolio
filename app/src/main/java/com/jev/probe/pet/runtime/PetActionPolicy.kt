package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

sealed interface PolicyDecision {
    data class Allowed(val actionType: ActionType, val budgetCost: Int, val cooldown: Duration) : PolicyDecision
    data class Denied(val reason: ReceiptFailureReason) : PolicyDecision
}

/** Policy metadata is derived only from the sealed action and runtime-owned origin. */
class PetActionPolicy(private val zone: ZoneId, private val dailyBudget: Int = 3) {
    init { require(dailyBudget >= 0) }

    fun refreshDailyBudget(state: PetState, now: Instant): PetState {
        val today = now.atZone(zone).toLocalDate()
        val stored = state.proactiveBudgetDay
        return when {
            stored == null -> state.copy(proactiveBudgetDay = today)
            today.isAfter(stored) -> state.copy(proactiveBudgetDay = today, proactiveBudget = dailyBudget)
            else -> state
        }
    }

    fun evaluate(action: PetAction, trustedOrigin: TrustedOrigin, latestState: PetState,
        now: Instant, granted: Set<PetPermission>,
        reservations: Map<ActionRequestId, ProactiveReservation> = emptyMap()): PolicyDecision {
        val state = refreshDailyBudget(latestState, now)
        // Confirmation is a UI surface only. Its display never proves that the target action ran.
        if (action is PetAction.RequestConfirmation && PetPermission.CONFIRMATION_UI !in granted)
            return PolicyDecision.Denied(ReceiptFailureReason.DENIED_PERMISSION)
        val proactive = trustedOrigin != TrustedOrigin.USER_INITIATED
        val text = action is PetAction.ShowPetBubble || action is PetAction.RequestConfirmation ||
            action is PetAction.ShowReplyCandidates
        if (proactive && text && (state.context.isSensitiveScene || state.context.sceneRisk == SceneRisk.HIGH || state.mood == PetMood.CONCERNED))
            return PolicyDecision.Denied(ReceiptFailureReason.SENSITIVE_SCENE)
        if (proactive && text && (state.context.dismissalStreak >= 3 || state.context.ignoredStreak >= 3))
            return PolicyDecision.Denied(ReceiptFailureReason.USER_FEEDBACK)
        val cost = if (proactive && action is PetAction.ShowPetBubble) 1 else 0
        val cooldown = if (proactive && action is PetAction.ShowPetBubble)
            Duration.ofMinutes(if (state.presenceMode == PresenceMode.ACTIVE) 10 else 30)
            else Duration.ZERO
        if (cost < 0 || cooldown.isNegative) return PolicyDecision.Denied(ReceiptFailureReason.DISPATCH_ERROR)
        // A clock rollback must not move the accounting period behind the persisted budget day.
        val effectiveDay = state.proactiveBudgetDay ?: now.atZone(zone).toLocalDate()
        val reserved = reservations.values.filter { it.day == effectiveDay }.sumOf { it.budgetCost }
        if (cost > state.proactiveBudget - reserved)
            return PolicyDecision.Denied(ReceiptFailureReason.BUDGET_EXHAUSTED)
        if (proactive && text && state.cooldowns[action.type]?.isAfter(now) == true)
            return PolicyDecision.Denied(ReceiptFailureReason.COOLDOWN)
        return PolicyDecision.Allowed(action.type, cost, cooldown)
    }

    /** PetRuntime calls this only after matching ID, key, revision, and validated evidence. */
    fun commitSucceeded(state: PetState, allowed: PolicyDecision.Allowed, now: Instant): PetState {
        val refreshed = refreshDailyBudget(state, now)
        return refreshed.copy(
            proactiveBudget = (refreshed.proactiveBudget - allowed.budgetCost).coerceAtLeast(0),
            cooldowns = if (allowed.cooldown.isZero) refreshed.cooldowns else
                refreshed.cooldowns + (allowed.actionType to now.plus(allowed.cooldown))
        )
    }
}
