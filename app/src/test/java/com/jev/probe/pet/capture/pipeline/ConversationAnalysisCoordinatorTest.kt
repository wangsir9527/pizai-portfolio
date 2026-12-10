package com.jev.probe.pet.capture.pipeline

import com.jev.probe.capture.pipeline.*
import com.jev.probe.core.Analysis
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.core.RankedReply
import com.jev.probe.core.kb.ChatContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationAnalysisCoordinatorTest {
    @Test fun non_cancellable_old_result_cannot_commit_after_new_generation() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val gateway = FakeGateway(
            judge = { request ->
                if (request.envelope.generationId == 1L) withContext(NonCancellable) { delay(1_000) }
                judgment()
            },
            replies = { request ->
                if (request.envelope.generationId == 1L) withContext(NonCancellable) { delay(1_000) }
                emptyList()
            }
        )
        val coordinator = coordinator(gateway, updates)
        val first = envelope("conversation-1", 1)
        val second = envelope("conversation-2", 2)
        coordinator.advanceTo(first)
        coordinator.analyze(first, "friend")
        runCurrent()
        coordinator.advanceTo(second)
        coordinator.analyze(second, "friend")
        advanceUntilIdle()
        assertTrue(updates.filterIsInstance<AnalysisUpdate.JudgmentReady>().all { it.request.token.generationId == 2L })
        assertTrue(updates.none { it.request.token.generationId == 1L &&
            (it is AnalysisUpdate.JudgmentReady || it is AnalysisUpdate.RepliesReady || it is AnalysisUpdate.Failed || it is AnalysisUpdate.Finished) })
    }

    @Test fun replies_arriving_first_wait_for_judgment() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val gate = CompletableDeferred<Unit>()
        val coordinator = coordinator(FakeGateway(judge = { gate.await(); judgment() }, replies = { listOf(RankedReply("候选", 0.9)) }), updates)
        val envelope = envelope("conversation-1", 1)
        coordinator.advanceTo(envelope)
        coordinator.analyze(envelope, "friend")
        runCurrent()
        assertTrue(updates.none { it is AnalysisUpdate.RepliesReady })
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(updates.indexOfFirst { it is AnalysisUpdate.JudgmentReady } < updates.indexOfFirst { it is AnalysisUpdate.RepliesReady })
    }

    @Test fun failed_judgment_discards_early_replies_and_finishes_once() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val gate = CompletableDeferred<Unit>()
        val coordinator = coordinator(FakeGateway(judge = { gate.await(); judgment(error = "Bearer secret-123\n聊天原文") }, replies = { listOf(RankedReply("候选", 0.9)) }), updates)
        val envelope = envelope("conversation-1", 1)
        coordinator.advanceTo(envelope)
        coordinator.analyze(envelope, "friend")
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(updates.none { it is AnalysisUpdate.RepliesReady })
        assertEquals(1, updates.count { it is AnalysisUpdate.Failed && it.failure.stage == AnalysisStage.JUDGMENT })
        assertEquals(1, updates.count { it is AnalysisUpdate.Finished })
    }

    @Test fun new_request_in_same_generation_invalidates_old_request_and_finished_keeps_current_token() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val coordinator = coordinator(FakeGateway(judge = { if (++calls == 1) withContext(NonCancellable) { gate.await() }; judgment() }), updates)
        val envelope = envelope("conversation-1", 1)
        coordinator.advanceTo(envelope)
        val first = coordinator.analyze(envelope, "friend")!!
        runCurrent()
        val second = coordinator.analyze(envelope, "friend")!!
        assertNotEquals(first.requestId, second.requestId)
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(updates.none { it.request.token == first &&
            (it is AnalysisUpdate.JudgmentReady || it is AnalysisUpdate.RepliesReady || it is AnalysisUpdate.Failed || it is AnalysisUpdate.Finished) })
        assertTrue(coordinator.isCurrent(second))
        coordinator.invalidate()
        assertFalse(coordinator.isCurrent(second))
        assertNull(coordinator.analyze(envelope, "friend"))
    }

    @Test fun both_routes_failing_emit_bounded_failures_and_finish_once() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val coordinator = coordinator(FakeGateway(
            judge = { error("secret judgment body") },
            replies = { error("secret reply body") }), updates)
        val current = envelope("conversation-1", 1)
        coordinator.advanceTo(current)
        coordinator.analyze(current, "friend")
        advanceUntilIdle()
        assertEquals(1, updates.count { it is AnalysisUpdate.Failed && it.failure.stage == AnalysisStage.JUDGMENT })
        assertEquals(1, updates.count { it is AnalysisUpdate.Failed && it.failure.stage == AnalysisStage.REPLIES })
        assertEquals(1, updates.count { it is AnalysisUpdate.Finished })
        assertFalse(updates.filterIsInstance<AnalysisUpdate.Failed>().any { it.failure.userMessage.contains("secret") })
    }

    @Test fun cancelling_both_routes_cannot_emit_failed_or_finished() = runTest {
        val updates = mutableListOf<AnalysisUpdate>()
        val gate = CompletableDeferred<Unit>()
        val coordinator = coordinator(FakeGateway(
            judge = { withContext(NonCancellable) { gate.await() }; error("late") },
            replies = { withContext(NonCancellable) { gate.await() }; error("late") }), updates)
        val current = envelope("conversation-1", 1)
        coordinator.advanceTo(current)
        coordinator.analyze(current, "friend")
        runCurrent()
        coordinator.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(updates.none { it is AnalysisUpdate.Failed || it is AnalysisUpdate.Finished })
    }

    private fun TestScope.coordinator(gateway: ConversationAnalysisGateway, updates: MutableList<AnalysisUpdate>): ConversationAnalysisCoordinator {
        var id = 0
        return ConversationAnalysisCoordinator(
            scope = this,
            mainDispatcher = StandardTestDispatcher(testScheduler),
            gateway = gateway,
            contextProvider = AnalysisContextProvider { null },
            requestIds = RequestIdSource { "request-${++id}" },
            observer = ChatPipelineObserverRecorder(updates)
        )
    }

    private fun envelope(id: String, generation: Long) = ChatSnapshotEnvelope(id, generation, "com.tencent.mm", ChatSnapshot("小王", listOf(Msg("other", "甲"))), 7, generation)
    private fun judgment(error: String? = null) = Analysis(null, null, null, null, null, null, null, emptyList(), 1, error)

    private class FakeGateway(
        val judge: suspend (AnalysisRequest) -> Analysis = { Analysis(null, null, null, null, null, null, null, emptyList(), 1) },
        val replies: suspend (AnalysisRequest) -> List<RankedReply> = { emptyList() }
    ) : ConversationAnalysisGateway {
        override suspend fun judge(request: AnalysisRequest, context: ChatContext?) = judge.invoke(request)
        override suspend fun draftAndRank(request: AnalysisRequest, context: ChatContext?) = replies.invoke(request)
    }

    private class ChatPipelineObserverRecorder(val updates: MutableList<AnalysisUpdate>) : ChatPipelineObserver {
        override fun onAnalysis(update: AnalysisUpdate) { updates.add(update) }
    }
}
