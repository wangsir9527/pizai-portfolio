package com.jev.probe.capture.pipeline

import com.jev.probe.core.Analysis
import com.jev.probe.core.RankedReply
import com.jev.probe.core.kb.ChatContext
import com.jev.probe.jev.JudgeClient
import com.jev.probe.jev.ReplyClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ConversationModelGateway(
    private val ioDispatcher: CoroutineDispatcher,
    private val judgeClient: JudgeClient,
    private val replyClient: ReplyClient,
    private val gateDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val isCurrent: (AnalysisToken) -> Boolean = { true }
) : ConversationAnalysisGateway {
    override suspend fun judge(request: AnalysisRequest, context: ChatContext?): Analysis {
        ensureCurrent(request.token)
        val result = withContext(ioDispatcher) {
            judgeClient.judge(request.envelope.snapshot, request.relationship, context)
        }
        ensureCurrent(request.token)
        return result
    }

    override suspend fun draftAndRank(
        request: AnalysisRequest,
        context: ChatContext?
    ): List<RankedReply> {
        ensureCurrent(request.token)
        val result = withContext(ioDispatcher) {
            val candidates = replyClient.draft(request.envelope.snapshot, request.relationship, context)
            ensureCurrent(request.token)
            judgeClient.rank(request.envelope.snapshot, request.relationship, candidates, context)
        }
        ensureCurrent(request.token)
        return result
    }

    private suspend fun ensureCurrent(token: AnalysisToken) = withContext(gateDispatcher) {
        if (!isCurrent(token)) throw CancellationException("stale analysis")
    }
}
