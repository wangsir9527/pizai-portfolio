package com.jev.probe.pet.personality

import com.jev.probe.pet.core.*
import org.junit.Assert.*
import org.junit.Test

class PersonalityPolicyTest {
    private val decision = BehaviorDecision(BehaviorIntent.SPEAK, PetMood.MISCHIEVOUS,
        PetAnimation.MISCHIEVOUS, "unsafe free text", PetTone.NEUTRAL, 0.95f)

    @Test fun `sensitive low and high risk scenes silence arbitrary tone text`() {
        val policy = PersonalityPolicy()
        val scenes = listOf(
            SceneSummary(sensitivity = SceneSensitivity.SENSITIVE),
            SceneSummary(sentiment = SceneSentiment.LOW),
            SceneSummary(risk = SceneRisk.HIGH)
        )
        scenes.forEach { scene ->
            val safe = policy.sanitize(decision, scene, PetState())
            assertNull(safe.message)
            assertEquals(BehaviorIntent.ANIMATE, safe.intent)
            assertEquals(PetAnimation.CONCERNED, safe.animation)
        }
    }

    @Test fun `low confidence or empty message cannot reuse previous words`() {
        val policy = PersonalityPolicy()
        assertEquals(BehaviorIntent.SILENT, policy.sanitize(decision.copy(confidence = 0.1f),
            SceneSummary(), PetState()).intent)
        val empty = policy.sanitize(decision.copy(message = null), SceneSummary(), PetState())
        assertNull(empty.message)
        assertTrue(empty.intent != BehaviorIntent.SPEAK)
    }

    @Test fun `teasing speech requires close relationship and explicit acceptance`() {
        val teasing = decision.copy(tone = PetTone.TEASING, message = "就这？")
        listOf(
            PetState(intimacy = 10, teasingAcceptance = 1f),
            PetState(intimacy = 59, teasingAcceptance = 1f),
            PetState(intimacy = 80, teasingAcceptance = 0.69f)
        ).forEach { state ->
            val safe = PersonalityPolicy().sanitize(teasing, SceneSummary(), state)
            assertNull(safe.message)
            assertTrue(safe.intent != BehaviorIntent.SPEAK)
        }
        val allowed = PersonalityPolicy().sanitize(teasing, SceneSummary(),
            PetState(intimacy = 80, teasingAcceptance = 0.7f))
        assertEquals(BehaviorIntent.SPEAK, allowed.intent)
        assertEquals("就这？", allowed.message)
    }
}
