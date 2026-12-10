package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PetActionPolicyTest {
    private val now = Instant.parse("2026-09-24T04:00:00Z")
    private val policy = PetActionPolicy(ZoneId.of("Asia/Shanghai"))
    private val bubble = PetAction.ShowPetBubble("hello")

    @Test fun `permission is checked before confirmation`() {
        val denied = policy.evaluate(PetAction.RequestConfirmation("open app"), TrustedOrigin.USER_INITIATED,
            PetState(), now, emptySet())
        assertEquals(ReceiptFailureReason.DENIED_PERMISSION, (denied as PolicyDecision.Denied).reason)
        val allowed = policy.evaluate(PetAction.RequestConfirmation("open app"), TrustedOrigin.USER_INITIATED,
            PetState(), now, setOf(PetPermission.CONFIRMATION_UI))
        assertTrue(allowed is PolicyDecision.Allowed)
        assertEquals(0, (allowed as PolicyDecision.Allowed).budgetCost)
    }

    @Test fun `feedback budget and cooldown block proactive text`() {
        val normal = PetState(proactiveBudget = 2, proactiveBudgetDay = LocalDate.of(2026, 9, 24))
        assertEquals(ReceiptFailureReason.USER_FEEDBACK,
            (policy.evaluate(bubble, TrustedOrigin.MODEL_PROACTIVE,
                normal.copy(context = PetContext(dismissalStreak = 3)), now, emptySet()) as PolicyDecision.Denied).reason)
        assertEquals(ReceiptFailureReason.BUDGET_EXHAUSTED,
            (policy.evaluate(bubble, TrustedOrigin.MODEL_PROACTIVE,
                normal.copy(proactiveBudget = 0), now, emptySet()) as PolicyDecision.Denied).reason)
        assertEquals(ReceiptFailureReason.COOLDOWN,
            (policy.evaluate(bubble, TrustedOrigin.MODEL_PROACTIVE,
                normal.copy(cooldowns = mapOf(ActionType.PET_BUBBLE to now.plusSeconds(1))), now, emptySet()) as PolicyDecision.Denied).reason)
    }

    @Test fun `budget resets only for a later Beijing date and reservations occupy it`() {
        val day = LocalDate.of(2026, 9, 24)
        val yesterday = PetState(proactiveBudget = 0, proactiveBudgetDay = day)
        val next = policy.refreshDailyBudget(yesterday, Instant.parse("2026-09-24T16:00:00Z"))
        assertEquals(3, next.proactiveBudget)
        assertEquals(day.plusDays(1), next.proactiveBudgetDay)
        val rollback = policy.refreshDailyBudget(next, now)
        assertEquals(next, rollback)
        val reserved = mapOf(ActionRequestId("a") to ProactiveReservation(day.plusDays(1), ActionType.PET_BUBBLE, 3))
        assertEquals(ReceiptFailureReason.BUDGET_EXHAUSTED,
            (policy.evaluate(bubble, TrustedOrigin.MODEL_PROACTIVE, next,
                Instant.parse("2026-09-24T17:00:00Z"), emptySet(), reserved) as PolicyDecision.Denied).reason)
    }

    @Test fun `only validated success changes budget and cooldown`() {
        val state = PetState(proactiveBudget = 2, proactiveBudgetDay = LocalDate.of(2026, 9, 24))
        val approved = policy.evaluate(bubble, TrustedOrigin.MODEL_PROACTIVE, state, now, emptySet()) as PolicyDecision.Allowed
        val committed = policy.commitSucceeded(state, approved, now)
        assertEquals(1, committed.proactiveBudget)
        assertTrue(committed.cooldowns.getValue(ActionType.PET_BUBBLE).isAfter(now))
        assertEquals(2, state.proactiveBudget)
    }

    @Test fun `a model confirmation description is still free text in sensitive scene`() {
        val sensitive = PetState(context = PetContext(isSensitiveScene = true))
        val result = policy.evaluate(PetAction.RequestConfirmation("arbitrary model text"),
            TrustedOrigin.MODEL_PROACTIVE, sensitive, now, setOf(PetPermission.CONFIRMATION_UI))
        assertEquals(ReceiptFailureReason.SENSITIVE_SCENE, (result as PolicyDecision.Denied).reason)
    }

    @Test fun `proactive candidate text is withheld in high risk scene`() {
        val source = RuntimeContextKey("com.chat", 1, 2, "c", 3, "r")
        val highRisk = PetState(context = PetContext(sceneRisk = SceneRisk.HIGH))
        val result = policy.evaluate(PetAction.ShowReplyCandidates(listOf("model sentence"), source),
            TrustedOrigin.LOCAL_PROACTIVE, highRisk, now, emptySet())
        assertEquals(ReceiptFailureReason.SENSITIVE_SCENE, (result as PolicyDecision.Denied).reason)
    }

    @Test fun `clock rollback cannot hide reservations from effective budget day`() {
        val budgetDay = LocalDate.of(2026, 9, 24)
        val state = PetState(proactiveBudget = 3, proactiveBudgetDay = budgetDay)
        val reservations = (1..3).associate { index ->
            ActionRequestId("reserved$index") to ProactiveReservation(budgetDay, ActionType.PET_BUBBLE, 1)
        }
        val rollback = Instant.parse("2026-09-23T04:00:00Z")
        val result = policy.evaluate(bubble, TrustedOrigin.MODEL_PROACTIVE, state, rollback,
            emptySet(), reservations)
        assertEquals(ReceiptFailureReason.BUDGET_EXHAUSTED, (result as PolicyDecision.Denied).reason)
    }
}
