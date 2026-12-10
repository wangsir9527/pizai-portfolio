package com.jev.probe.pet.skills

import com.jev.probe.pet.core.ActionType
import com.jev.probe.pet.core.PetAction
import com.jev.probe.pet.core.RuntimeContextKey
import com.jev.probe.pet.runtime.ApprovedDispatch
import com.jev.probe.pet.runtime.ExecutionReceipt
import com.jev.probe.pet.runtime.ReceiptFailureReason
import com.jev.probe.pet.skills.builtin.ConversationSkill

/** The concrete production registry. Add a real skill here only when it has an executable surface. */
class PetSkillRegistry(private val conversation: ConversationSkill) {
    fun prepare(
        request: SkillRequest.ConversationSuggestions,
        expected: RuntimeContextKey? = request.source
    ): SkillPlan = if (expected != request.source) {
        SkillPlan.Rejected(request.actionId, SkillRejectionReason.STALE_CONTEXT)
    } else {
        conversation.prepare(request)
    }

    suspend fun executeConversation(approved: ApprovedDispatch): ExecutionReceipt {
        val action = approved.request.action as? PetAction.ShowReplyCandidates
            ?: return failed(approved, ReceiptFailureReason.DISPATCH_ERROR)
        val request = SkillRequest.ConversationSuggestions(
            approved.request.id, action.candidates, action.source)
        return when (val plan = prepare(request, approved.expected)) {
            is SkillPlan.Ready -> conversation.execute(
                ApprovedSkillPlan(plan, approved::isStillCurrent))
            is SkillPlan.Rejected -> failed(approved, when (plan.reason) {
                SkillRejectionReason.EMPTY_CANDIDATES -> ReceiptFailureReason.DISPATCH_ERROR
                SkillRejectionReason.STALE_CONTEXT -> ReceiptFailureReason.STALE_CONTEXT
            })
        }
    }

    private fun failed(approved: ApprovedDispatch, reason: ReceiptFailureReason) =
        ExecutionReceipt.Failed(approved.request.id, ActionType.REPLY_PANEL, reason)
}
