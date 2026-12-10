package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.RuntimeHealth
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class BrainInvocationPolicyTest {
    private val now = Instant.parse("2026-09-24T00:00:00Z")
    private val policy = BrainInvocationPolicy()

    @Test fun `budget cooldown feedback health and privacy skip model invocation`() {
        val base = PetState(proactiveBudget = 2)
        val cases = listOf(
            base.copy(proactiveBudget = 0) to BrainInvocationDecision.BUDGET_EXHAUSTED,
            base.copy(cooldowns = mapOf(ActionType.PET_BUBBLE to now.plusSeconds(1))) to BrainInvocationDecision.COOLDOWN,
            base.copy(context = base.context.copy(dismissalStreak = 3)) to BrainInvocationDecision.USER_FEEDBACK,
            base.copy(context = base.context.copy(ignoredStreak = 3)) to BrainInvocationDecision.USER_FEEDBACK
        )
        cases.forEach { (state, expected) ->
            assertEquals(expected, policy.evaluate(state, RuntimeHealth.READY, now, mayUseCurrentScene = true))
        }
        assertEquals(BrainInvocationDecision.RUNTIME_UNAVAILABLE,
            policy.evaluate(base, RuntimeHealth.STARTING, now, true))
        assertEquals(BrainInvocationDecision.RUNTIME_UNAVAILABLE,
            policy.evaluate(base, RuntimeHealth.STORAGE_DEGRADED, now, true))
        assertEquals(BrainInvocationDecision.RUNTIME_UNAVAILABLE,
            policy.evaluate(base, RuntimeHealth.CLOSED, now, true))
        assertEquals(BrainInvocationDecision.PRIVACY_DENIED,
            policy.evaluate(base, RuntimeHealth.READY, now, false))
    }

    @Test fun `active presence cannot bypass feedback limits`() {
        val state = PetState(
            presenceMode = PresenceMode.ACTIVE,
            proactiveBudget = 3,
            context = PetContext(dismissalStreak = 3)
        )
        assertEquals(BrainInvocationDecision.USER_FEEDBACK,
            policy.evaluate(state, RuntimeHealth.READY, now, true))
    }

    @Test fun `ordinary authorized ready state is allowed`() {
        assertEquals(BrainInvocationDecision.ALLOWED,
            policy.evaluate(PetState(proactiveBudget = 1), RuntimeHealth.READY, now, true))
    }
}
