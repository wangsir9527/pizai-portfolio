package com.jev.probe.pet.skills.builtin

import com.jev.probe.pet.core.ActionType
import com.jev.probe.pet.core.PetAction
import com.jev.probe.pet.core.RuntimeContextKey
import com.jev.probe.pet.runtime.ExecutionReceipt
import com.jev.probe.pet.runtime.ReceiptFailureReason
import com.jev.probe.pet.runtime.ReceiptSurface
import com.jev.probe.pet.skills.*

fun interface ConversationCandidatePresenter {
    fun showCandidates(candidates: List<String>, source: RuntimeContextKey)
}

/** Shows suggestions only. It never fills input, sends messages, or owns idempotency. */
class ConversationSkill(private val presenter: ConversationCandidatePresenter) : PetSkill {
    override fun prepare(request: SkillRequest): SkillPlan {
        request as SkillRequest.ConversationSuggestions
        if (request.candidates.isEmpty())
            return SkillPlan.Rejected(request.actionId, SkillRejectionReason.EMPTY_CANDIDATES)
        return SkillPlan.Ready(request.actionId,
            PetAction.ShowReplyCandidates(request.candidates.toList(), request.source))
    }

    override suspend fun execute(approved: ApprovedSkillPlan): ExecutionReceipt {
        val ready = approved.ready
        if (!approved.isStillCurrent()) return ExecutionReceipt.Failed(
            ready.actionId, ActionType.REPLY_PANEL, ReceiptFailureReason.STALE_CONTEXT)
        presenter.showCandidates(ready.action.candidates, ready.action.source)
        return ExecutionReceipt.Succeeded(
            ready.actionId,
            ActionType.REPLY_PANEL,
            evidence = emptyMap(),
            surface = ReceiptSurface.REPLY_PANEL,
            count = ready.action.candidates.size
        )
    }
}
