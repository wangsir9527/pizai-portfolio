package com.jev.probe.pet.skills

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.*
import com.jev.probe.pet.skills.builtin.ConversationCandidatePresenter
import com.jev.probe.pet.skills.builtin.ConversationSkill
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConversationSkillTest {
    @Test fun `ready plan preserves the complete source and displays candidates only`() = runTest {
        val shown = mutableListOf<Pair<List<String>, RuntimeContextKey>>()
        val skill = ConversationSkill(ConversationCandidatePresenter { candidates, source ->
            shown += candidates to source
        })
        val request = request(listOf("甲", "乙"))
        val ready = skill.prepare(request) as SkillPlan.Ready

        assertEquals(source, ready.action.source)
        assertEquals(request.candidates, ready.action.candidates)
        val receipt = skill.execute(ApprovedSkillPlan(ready) { true })

        assertEquals(listOf(request.candidates to source), shown)
        receipt as ExecutionReceipt.Succeeded
        assertEquals(ActionRequestId("suggestions"), receipt.actionId)
        assertEquals(ActionType.REPLY_PANEL, receipt.actionType)
        assertEquals(ReceiptSurface.REPLY_PANEL, receipt.surface)
        assertEquals(2, receipt.count)
        assertTrue(receipt.evidence.isEmpty())
    }

    @Test fun `empty candidates are rejected without a display plan`() {
        val skill = ConversationSkill(ConversationCandidatePresenter { _, _ -> fail("must not display") })
        val rejected = skill.prepare(request(emptyList())) as SkillPlan.Rejected
        assertEquals(SkillRejectionReason.EMPTY_CANDIDATES, rejected.reason)
    }

    @Test fun `authorization becoming stale after prepare produces zero ui effects`() = runTest {
        var displays = 0
        val skill = ConversationSkill(ConversationCandidatePresenter { _, _ -> displays++ })
        val ready = skill.prepare(request(listOf("候选"))) as SkillPlan.Ready
        var current = true
        val plan = ApprovedSkillPlan(ready) { current }
        current = false

        val receipt = skill.execute(plan)

        assertEquals(0, displays)
        assertEquals(ReceiptFailureReason.STALE_CONTEXT,
            (receipt as ExecutionReceipt.Failed).reason)
    }

    private fun request(candidates: List<String>) = SkillRequest.ConversationSuggestions(
        ActionRequestId("suggestions"), candidates, source)

    companion object {
        private val source = RuntimeContextKey("com.chat", 8, 3, "conversation", 5, "request")
    }
}
