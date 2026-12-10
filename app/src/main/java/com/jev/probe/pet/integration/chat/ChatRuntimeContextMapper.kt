package com.jev.probe.pet.integration.chat

import com.jev.probe.capture.pipeline.AnalysisRequest
import com.jev.probe.capture.pipeline.ChatSnapshotEnvelope
import com.jev.probe.pet.core.RuntimeContextKey

fun snapshotKey(envelope: ChatSnapshotEnvelope): RuntimeContextKey = RuntimeContextKey(
    envelope.packageName,
    envelope.windowId,
    envelope.windowEpoch,
    envelope.conversationId,
    envelope.generationId,
    null
)

fun analysisKey(request: AnalysisRequest): RuntimeContextKey {
    val envelope = request.envelope
    require(request.token.conversationId == envelope.conversationId)
    require(request.token.generationId == envelope.generationId)
    require(request.token.requestId.isNotBlank())
    return RuntimeContextKey(
        envelope.packageName,
        envelope.windowId,
        envelope.windowEpoch,
        envelope.conversationId,
        envelope.generationId,
        request.token.requestId
    )
}
