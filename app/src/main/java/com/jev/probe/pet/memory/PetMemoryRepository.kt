package com.jev.probe.pet.memory

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.ExecutionReceipt
import java.time.Instant

interface PetMemoryRepository {
    suspend fun load(): RuntimeSnapshot?
    /** The implementation must atomically commit every part of this batch. */
    suspend fun commit(batch: SafeCommitBatch): PersistResult
}

data class SafeCommitBatch(val version: Long, val snapshot: RuntimeSnapshot,
    val events: List<SafeEventRecord>, val receipts: List<SafeReceiptRecord>)
enum class PersistResult { COMMITTED, FAILED }

class PetMemoryWipeInProgressException : IllegalStateException("Pet memory wipe is in progress")

enum class SafeEventType { CHAT_OBSERVED, ANALYSIS_STARTED, ANALYSIS_COMPLETED, ANALYSIS_FAILED,
    PET_TAPPED, BUBBLE_DISMISSED, MODE_CHANGED }
enum class SafeReceiptResult { SUCCEEDED, FAILED }

/** Whitelist only. No event text, model output, or error detail reaches storage. */
class SafeEventRecord private constructor(
    val eventId: EventId, val type: SafeEventType, val occurredAt: Instant,
    val sourceConversationId: String?, val sourceGenerationId: Long?, val sourceRequestId: String?,
    val sentiment: SceneSentiment?, val sensitivity: SceneSensitivity?, val risk: SceneRisk?,
    val needsReply: Boolean?, val candidateCount: Int
) {
    override fun toString(): String = "SafeEventRecord(eventId=$eventId, type=$type, " +
        "occurredAt=$occurredAt, sourceConversationId=$sourceConversationId, " +
        "sourceGenerationId=$sourceGenerationId, sourceRequestId=$sourceRequestId, " +
        "sentiment=$sentiment, sensitivity=$sensitivity, risk=$risk, " +
        "needsReply=$needsReply, candidateCount=$candidateCount)"

    companion object {
        fun from(event: PetEvent): SafeEventRecord {
            val type = when (event) {
                is PetEvent.ChatObserved -> SafeEventType.CHAT_OBSERVED
                is PetEvent.AnalysisStarted -> SafeEventType.ANALYSIS_STARTED
                is PetEvent.AnalysisCompleted -> SafeEventType.ANALYSIS_COMPLETED
                is PetEvent.AnalysisFailed -> SafeEventType.ANALYSIS_FAILED
                is PetEvent.PetTapped -> SafeEventType.PET_TAPPED
                is PetEvent.BubbleDismissed -> SafeEventType.BUBBLE_DISMISSED
                is PetEvent.ModeChanged -> SafeEventType.MODE_CHANGED
            }
            val scene = (event as? PetEvent.AnalysisCompleted)?.scene
            return SafeEventRecord(event.eventId, type, event.occurredAt, event.source?.conversationId,
                event.source?.generationId, event.source?.requestId, scene?.sentiment,
                scene?.sensitivity, scene?.risk, scene?.needsReply,
                (event as? PetEvent.AnalysisCompleted)?.candidates?.size ?: 0)
        }
    }
}

class SafeReceiptRecord private constructor(
    val actionId: ActionRequestId, val actionType: ActionType, val result: SafeReceiptResult,
    val failureReason: com.jev.probe.pet.runtime.ReceiptFailureReason?, val surface: com.jev.probe.pet.runtime.ReceiptSurface?,
    val count: Int
) {
    override fun toString(): String = "SafeReceiptRecord(actionId=$actionId, actionType=$actionType, " +
        "result=$result, failureReason=$failureReason, surface=$surface, count=$count)"

    companion object {
        fun from(receipt: ExecutionReceipt): SafeReceiptRecord = when (receipt) {
            is ExecutionReceipt.Succeeded -> SafeReceiptRecord(receipt.actionId, receipt.actionType,
                SafeReceiptResult.SUCCEEDED, null, receipt.surface, receipt.count.coerceAtLeast(0))
            is ExecutionReceipt.Failed -> SafeReceiptRecord(receipt.actionId, receipt.actionType,
                SafeReceiptResult.FAILED, receipt.reason, null, 0)
        }
    }
}
