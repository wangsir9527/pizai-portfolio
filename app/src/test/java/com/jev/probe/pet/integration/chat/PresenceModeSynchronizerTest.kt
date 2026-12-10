package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.PetActionPolicy
import com.jev.probe.pet.runtime.PolicyDecision
import com.jev.probe.pet.runtime.TrustedOrigin
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceModeSynchronizerTest {
    @Test fun `running low active active low produces two increments with matching policy`() {
        val now = Instant.parse("2026-09-24T04:00:00Z")
        val policy = PetActionPolicy(ZoneId.of("Asia/Shanghai"))
        var preference = PresenceMode.LOW_DISTURBANCE
        var state = PetState(presenceMode = PresenceMode.LOW_DISTURBANCE)
        val submitted = mutableListOf<PresenceMode>()
        var nextId = 0
        val synchronizer = PresenceModeSynchronizer({ preference }, submitted::add)
        fun accept(mode: PresenceMode) {
            state = PetReducer.reduce(state,
                PetEvent.ModeChanged(EventId("mode-${++nextId}"), now, mode))
            synchronizer.complete(mode, accepted = true)
        }
        synchronizer.acknowledge(PresenceMode.LOW_DISTURBANCE)

        assertEquals(PresenceMode.LOW_DISTURBANCE, synchronizer.sync())
        preference = PresenceMode.ACTIVE
        val visibleActive = synchronizer.sync()
        accept(PresenceMode.ACTIVE)
        assertEquals(PresenceMode.ACTIVE, synchronizer.sync())
        assertEquals(state.presenceMode, visibleActive)
        assertEquals(Duration.ofMinutes(10), cooldown(policy, state, now))
        preference = PresenceMode.LOW_DISTURBANCE
        val visibleLow = synchronizer.sync()
        accept(PresenceMode.LOW_DISTURBANCE)
        assertEquals(state.presenceMode, visibleLow)
        assertEquals(Duration.ofMinutes(30), cooldown(policy, state, now))
        assertEquals(listOf(PresenceMode.ACTIVE, PresenceMode.LOW_DISTURBANCE), submitted)
    }

    @Test fun `failed runtime admission retries only at the next synchronization boundary`() {
        var preference = PresenceMode.LOW_DISTURBANCE
        val submitted = mutableListOf<PresenceMode>()
        val synchronizer = PresenceModeSynchronizer({ preference }, submitted::add)
        synchronizer.acknowledge(PresenceMode.LOW_DISTURBANCE)

        preference = PresenceMode.ACTIVE
        synchronizer.sync()
        synchronizer.sync()
        assertEquals(listOf(PresenceMode.ACTIVE), submitted)

        synchronizer.complete(PresenceMode.ACTIVE, accepted = false)
        assertEquals(listOf(PresenceMode.ACTIVE), submitted)
        synchronizer.sync()
        assertEquals(listOf(PresenceMode.ACTIVE, PresenceMode.ACTIVE), submitted)
    }

    @Test fun `rapid low active low serializes admissions without stale acknowledgement`() {
        var preference = PresenceMode.LOW_DISTURBANCE
        val submitted = mutableListOf<PresenceMode>()
        val observed = mutableListOf<PresenceMode>()
        val synchronizer = PresenceModeSynchronizer(
            { preference }, submitted::add, observed::add)
        synchronizer.acknowledge(PresenceMode.LOW_DISTURBANCE)

        preference = PresenceMode.ACTIVE
        synchronizer.sync()
        preference = PresenceMode.LOW_DISTURBANCE
        assertEquals(PresenceMode.LOW_DISTURBANCE, synchronizer.sync())
        assertEquals(listOf(PresenceMode.ACTIVE), submitted)

        synchronizer.complete(PresenceMode.ACTIVE, accepted = true)
        assertEquals(listOf(PresenceMode.ACTIVE, PresenceMode.LOW_DISTURBANCE), submitted)
        synchronizer.complete(PresenceMode.LOW_DISTURBANCE, accepted = true)
        synchronizer.sync()
        assertEquals(listOf(PresenceMode.ACTIVE, PresenceMode.LOW_DISTURBANCE), submitted)
        assertEquals(listOf(PresenceMode.ACTIVE, PresenceMode.LOW_DISTURBANCE), observed)
    }

    @Test fun `failing ui observation cannot block runtime admission or its retry state`() {
        var preference = PresenceMode.LOW_DISTURBANCE
        val submitted = mutableListOf<PresenceMode>()
        val failures = mutableListOf<String>()
        val synchronizer = PresenceModeSynchronizer(
            { preference },
            submitted::add,
            { throw IllegalStateException("private window detail") },
            failures::add
        )
        synchronizer.acknowledge(PresenceMode.LOW_DISTURBANCE)

        preference = PresenceMode.ACTIVE
        assertEquals(PresenceMode.ACTIVE, synchronizer.sync())
        assertEquals(listOf(PresenceMode.ACTIVE), submitted)
        assertEquals(listOf("IllegalStateException"), failures)

        synchronizer.complete(PresenceMode.ACTIVE, accepted = false)
        synchronizer.sync()
        assertEquals(listOf(PresenceMode.ACTIVE, PresenceMode.ACTIVE), submitted)
        assertEquals(listOf("IllegalStateException"), failures)
    }

    private fun cooldown(policy: PetActionPolicy, state: PetState, now: Instant): Duration {
        val decision = policy.evaluate(PetAction.ShowPetBubble("hello", BubbleStyle.NORMAL),
            TrustedOrigin.LOCAL_PROACTIVE, state, now, emptySet()) as PolicyDecision.Allowed
        return decision.cooldown
    }
}
