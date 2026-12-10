package com.jev.probe.capture.pipeline

import com.jev.probe.core.kb.ChatContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class KbAnalysisContextProvider(
    private val ioDispatcher: CoroutineDispatcher,
    private val buildContext: suspend (ChatSnapshotEnvelope) -> ChatContext
) : AnalysisContextProvider {
    override suspend fun build(envelope: ChatSnapshotEnvelope): ChatContext = withContext(ioDispatcher) {
        buildContext(envelope)
    }
}
