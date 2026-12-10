package com.jev.probe.capture.pipeline

import androidx.annotation.MainThread
import com.jev.probe.core.Analysis
import com.jev.probe.core.RankedReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConversationAnalysisCoordinator(
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher,
    private val gateway: ConversationAnalysisGateway,
    private val contextProvider: AnalysisContextProvider,
    private val requestIds: RequestIdSource,
    private val observer: ChatPipelineObserver
) {
    @Volatile private var current: ChatSnapshotEnvelope? = null
    @Volatile private var activeToken: AnalysisToken? = null
    private var job: Job? = null

    @MainThread fun advanceTo(envelope: ChatSnapshotEnvelope) {
        if (current == envelope) return
        job?.cancel()
        activeToken = null
        current = envelope
    }

    @MainThread fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken? {
        if (current != envelope) return null
        job?.cancel()
        val token = AnalysisToken(envelope.conversationId, envelope.generationId, requestIds.next())
        activeToken = token
        val request = AnalysisRequest(token, envelope, relationship)
        observer.onAnalysis(AnalysisUpdate.Started(request))
        job = scope.launch(mainDispatcher) { runRequest(request) }
        return token
    }

    @MainThread fun invalidate() {
        job?.cancel()
        job = null
        activeToken = null
        current = null
    }

    @MainThread fun isCurrent(token: AnalysisToken): Boolean =
        activeToken == token && current?.conversationId == token.conversationId &&
            current?.generationId == token.generationId

    @MainThread fun cancel() = invalidate()

    private suspend fun runRequest(request: AnalysisRequest) {
        val contextResult = try {
            Result.success(contextProvider.build(request.envelope))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        val context = contextResult.getOrNull()
        emitIfCurrent(AnalysisUpdate.ContextReady(request, context?.notes?.size ?: 0, context?.history?.size ?: 0, contextResult.isFailure))
        if (!isCurrent(request.token)) return

        coroutineScope {
            val judgment = async {
                try { Result.success(gateway.judge(request, context)) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Result.failure(error) }
            }
            val replies = async {
                try { Result.success(gateway.draftAndRank(request, context)) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Result.failure(error) }
            }
            try {
                val judgmentResult = judgment.await()
                val analysis = judgmentResult.getOrNull()
                if (analysis != null && analysis.error == null) {
                    emitIfCurrent(AnalysisUpdate.JudgmentReady(request, analysis))
                } else {
                    emitIfCurrent(AnalysisUpdate.Failed(request, failure(AnalysisStage.JUDGMENT, judgmentResult.exceptionOrNull(), analysis?.error != null)))
                }
                val replyResult = replies.await()
                if (replyResult.isSuccess && analysis != null && analysis.error == null) {
                    emitIfCurrent(AnalysisUpdate.RepliesReady(request, replyResult.getOrThrow()))
                } else if (replyResult.isFailure) {
                    emitIfCurrent(AnalysisUpdate.Failed(request, failure(AnalysisStage.REPLIES, replyResult.exceptionOrNull(), false)))
                }
                emitIfCurrent(AnalysisUpdate.Finished(request))
            } finally {
                judgment.cancel()
                replies.cancel()
            }
        }
    }

    private suspend fun emitIfCurrent(update: AnalysisUpdate) = withContext(mainDispatcher) {
        if (isCurrent(update.request.token)) observer.onAnalysis(update)
    }

    private fun failure(stage: AnalysisStage, error: Throwable?, modelError: Boolean): AnalysisFailure =
        AnalysisFailure(
            stage,
            if (stage == AnalysisStage.JUDGMENT) "分析失败，请稍后重试" else "候选回复暂不可用，请稍后重试",
            if (modelError) "MODEL_ERROR" else error?.javaClass?.simpleName ?: "UNKNOWN",
            true
        )
}
