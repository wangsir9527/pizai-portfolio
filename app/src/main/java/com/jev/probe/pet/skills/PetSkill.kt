package com.jev.probe.pet.skills

import com.jev.probe.pet.core.ActionRequestId
import com.jev.probe.pet.core.PetAction
import com.jev.probe.pet.core.RuntimeContextKey
import com.jev.probe.pet.runtime.ExecutionReceipt

enum class SkillRejectionReason { EMPTY_CANDIDATES, STALE_CONTEXT }

sealed interface SkillRequest {
    data class ConversationSuggestions(
        val actionId: ActionRequestId,
        val candidates: List<String>,
        val source: RuntimeContextKey
    ) : SkillRequest {
        init { require(source.requestId != null) }
    }
}

sealed interface SkillPlan {
    data class Ready(
        val actionId: ActionRequestId,
        val action: PetAction.ShowReplyCandidates
    ) : SkillPlan

    data class Rejected(
        val actionId: ActionRequestId,
        val reason: SkillRejectionReason
    ) : SkillPlan
}

/** Created only after the runtime-sealed dispatch reaches the unique UI dispatcher. */
class ApprovedSkillPlan internal constructor(
    val ready: SkillPlan.Ready,
    private val current: () -> Boolean
) {
    internal fun isStillCurrent(): Boolean = current()
}

interface PetSkill {
    fun prepare(request: SkillRequest): SkillPlan
    suspend fun execute(approved: ApprovedSkillPlan): ExecutionReceipt
}
