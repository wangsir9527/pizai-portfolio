package com.jev.probe.pet.capture.pipeline

import com.jev.probe.capture.pipeline.*
import com.jev.probe.core.Analysis
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AnalysisFailureSafetyTest {
    @Test fun raw_model_error_never_reaches_ui_or_diagnostic_reason() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val envelope = ChatSnapshotEnvelope("conversation-1", 1, "com.tencent.mm", ChatSnapshot("小王", listOf(Msg("other", "聊天原文"))), 7, 1)
        val coordinator = ConversationAnalysisCoordinator(
            this, StandardTestDispatcher(testScheduler),
            object : ConversationAnalysisGateway {
                override suspend fun judge(request: AnalysisRequest, context: com.jev.probe.core.kb.ChatContext?) =
                    Analysis(null, null, null, null, null, null, null, emptyList(), 1, "Bearer secret-123\n聊天原文")
                override suspend fun draftAndRank(request: AnalysisRequest, context: com.jev.probe.core.kb.ChatContext?) =
                    throw IllegalStateException("Bearer secret-123\n聊天原文")
            },
            AnalysisContextProvider { null }, RequestIdSource { "request-1" },
            object : ChatPipelineObserver { override fun onAnalysis(update: AnalysisUpdate) { updates.add(update) } }
        )
        coordinator.advanceTo(envelope)
        coordinator.analyze(envelope, "friend")
        advanceUntilIdle()
        val failures = updates.filterIsInstance<AnalysisUpdate.Failed>()
        assertTrue(failures.size == 2)
        val visibleOrLogged = failures.joinToString { it.failure.userMessage + it.failure.failureReason }
        assertFalse(visibleOrLogged.contains("secret-123"))
        assertFalse(visibleOrLogged.contains("聊天原文"))
    }
}
