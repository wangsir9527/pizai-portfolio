package com.jev.probe.capture.pipeline

import com.jev.probe.core.Analysis
import com.jev.probe.core.RankedReply
import com.jev.probe.core.kb.ChatContext

data class AnalysisToken(val conversationId: String, val generationId: Long, val requestId: String)
data class AnalysisRequest(val token: AnalysisToken, val envelope: ChatSnapshotEnvelope, val relationship: String)
enum class AnalysisStage { JUDGMENT, REPLIES }
data class AnalysisFailure(val stage: AnalysisStage, val userMessage: String, val failureReason: String, val retryable: Boolean)

sealed interface AnalysisUpdate {
    val request: AnalysisRequest
    data class Started(override val request: AnalysisRequest) : AnalysisUpdate
    data class ContextReady(override val request: AnalysisRequest, val noteCount: Int, val historyCount: Int, val degraded: Boolean) : AnalysisUpdate
    data class JudgmentReady(override val request: AnalysisRequest, val analysis: Analysis) : AnalysisUpdate
    data class RepliesReady(override val request: AnalysisRequest, val replies: List<RankedReply>) : AnalysisUpdate
    data class Failed(override val request: AnalysisRequest, val failure: AnalysisFailure) : AnalysisUpdate
    data class Finished(override val request: AnalysisRequest) : AnalysisUpdate
}

fun interface RequestIdSource { fun next(): String }
interface ConversationAnalysisGateway {
    suspend fun judge(request: AnalysisRequest, context: ChatContext?): Analysis
    suspend fun draftAndRank(request: AnalysisRequest, context: ChatContext?): List<RankedReply>
}
fun interface AnalysisContextProvider { suspend fun build(envelope: ChatSnapshotEnvelope): ChatContext? }
