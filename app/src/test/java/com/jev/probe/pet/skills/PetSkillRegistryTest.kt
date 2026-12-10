package com.jev.probe.pet.skills

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.*
import com.jev.probe.pet.skills.builtin.ConversationCandidatePresenter
import com.jev.probe.pet.skills.builtin.ConversationSkill
import org.junit.Assert.*
import org.junit.Test

class PetSkillRegistryTest {
    @Test fun `registry exposes only the concrete conversation suggestions skill`() {
        val registry = PetSkillRegistry(ConversationSkill(ConversationCandidatePresenter { _, _ -> }))
        val plan = registry.prepare(SkillRequest.ConversationSuggestions(
            ActionRequestId("id"), listOf("reply"), source))
        assertTrue(plan is SkillPlan.Ready)
    }

    @Test fun `mismatched approved source is rejected without preparing candidate display`() {
        var displays = 0
        val registry = PetSkillRegistry(ConversationSkill(ConversationCandidatePresenter { _, _ -> displays++ }))
        val request = SkillRequest.ConversationSuggestions(ActionRequestId("id"),
            listOf("secret"), source)

        val rejected = registry.prepare(request, source.copy(requestId = "new-request"))

        assertEquals(0, displays)
        assertEquals(SkillRejectionReason.STALE_CONTEXT,
            (rejected as SkillPlan.Rejected).reason)
    }

    companion object {
        private val source = RuntimeContextKey("com.chat", 8, 3, "conversation", 5, "request")
    }
}
