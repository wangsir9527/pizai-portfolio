package com.jev.probe.pet.integration.chat

import com.jev.probe.capture.pipeline.*
import com.jev.probe.core.*
import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.*
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatEventSourceTest {
    @Test fun `snapshot and started advance gate synchronously before ordered runtime emission`() = runTest {
        val gate = MonotonicConversationGate()
        val sink = RecordingSink()
        val source = source(gate, sink)
        val envelope = envelope()

        source.onSnapshot(envelope)
        assertEquals(snapshotKey(envelope), gate.snapshot().current)
        val request = request(envelope, "r1")
        source.onAnalysis(AnalysisUpdate.Started(request))
        assertEquals(analysisKey(request), gate.snapshot().current)

        runCurrent()
        assertTrue(sink.events[0] is PetEvent.ChatObserved)
        assertTrue(sink.events[1] is PetEvent.AnalysisStarted)
        assertEquals(snapshotKey(envelope), sink.events[0].source)
        assertEquals(analysisKey(request), sink.events[1].source)
    }

    @Test fun `out of order partials finish once and notify brain only after runtime accepts`() = runTest {
        val gate = MonotonicConversationGate()
        val sink = RecordingSink()
        val completed = mutableListOf<Pair<PetEvent.AnalysisCompleted, GateSnapshot>>()
        val source = source(gate, sink, completion = AnalysisCompletionSink { event, snapshot ->
            completed += event to snapshot
        })
        val envelope = envelope()
        val request = request(envelope, "r1")
        source.onSnapshot(envelope)
        source.onAnalysis(AnalysisUpdate.Started(request))
        source.onAnalysis(AnalysisUpdate.RepliesReady(request, listOf(RankedReply("reply", 1.0))))
        source.onAnalysis(AnalysisUpdate.JudgmentReady(request, analysis()))
        source.onAnalysis(AnalysisUpdate.Finished(request))
        source.onAnalysis(AnalysisUpdate.Finished(request))

        runCurrent()

        val terminal = sink.events.filterIsInstance<PetEvent.AnalysisCompleted>()
        assertEquals(1, terminal.size)
        assertEquals(listOf("reply"), terminal.single().candidates)
        assertEquals(1, completed.size)
        assertEquals(terminal.single(), completed.single().first)
        assertEquals(gate.snapshot(), completed.single().second)
    }

    @Test fun `new opaque request invalidates old partials and each request has one terminal`() = runTest {
        val gate = MonotonicConversationGate()
        val sink = RecordingSink()
        val source = source(gate, sink)
        val envelope = envelope()
        val r1 = request(envelope, "z-old")
        val r2 = request(envelope, "a-new")
        source.onSnapshot(envelope)
        source.onAnalysis(AnalysisUpdate.Started(r1))
        source.onAnalysis(AnalysisUpdate.JudgmentReady(r1, analysis()))
        source.onAnalysis(AnalysisUpdate.Started(r2))
        source.onAnalysis(AnalysisUpdate.RepliesReady(r1, listOf(RankedReply("old", 1.0))))
        source.onAnalysis(AnalysisUpdate.Finished(r1))
        source.onAnalysis(AnalysisUpdate.Failed(r2,
            AnalysisFailure(AnalysisStage.JUDGMENT, "RAW-ERROR", "SocketTimeoutException", true)))
        source.onAnalysis(AnalysisUpdate.Finished(r2))

        runCurrent()

        assertTrue(sink.events.none { it is PetEvent.AnalysisCompleted && "old" in it.candidates })
        val failed = sink.events.filterIsInstance<PetEvent.AnalysisFailed>()
        assertEquals(1, failed.size)
        assertEquals(AnalysisFailureReason.TIMEOUT, failed.single().reason)
        assertFalse(failed.single().toString().contains("RAW-ERROR"))
    }

    @Test fun `navigation invalidates synchronously and a late terminal cannot reach runtime`() = runTest {
        val gate = MonotonicConversationGate()
        val sink = RecordingSink()
        val changes = mutableListOf<GateSnapshot>()
        val source = source(gate, sink, onContextChanged = changes::add)
        val envelope = envelope(epoch = 3)
        val request = request(envelope, "r1")
        source.onSnapshot(envelope)
        source.onAnalysis(AnalysisUpdate.Started(request))
        source.onNavigationInvalidated(4)
        assertNull(gate.snapshot().current)
        assertEquals(gate.snapshot(), changes.last())
        assertEquals(listOf(snapshotKey(envelope), analysisKey(request), null),
            changes.map { it.current })
        source.onAnalysis(AnalysisUpdate.JudgmentReady(request, analysis()))
        source.onAnalysis(AnalysisUpdate.RepliesReady(request, listOf(RankedReply("late", 1.0))))
        source.onAnalysis(AnalysisUpdate.Finished(request))

        runCurrent()

        assertTrue(sink.events.none { it is PetEvent.AnalysisCompleted })
    }

    @Test fun `new epoch boundary tombstones previous epoch but admits its next snapshot`() = runTest {
        val gate = MonotonicConversationGate()
        val source = source(gate, RecordingSink())
        source.onSnapshot(envelope(epoch = 3))

        source.onNavigationInvalidated(4)
        assertNull(gate.snapshot().current)
        source.onSnapshot(envelope(epoch = 4))

        assertEquals(4L, gate.snapshot().current?.windowEpoch)
    }

    @Test fun `consecutive hidden boundaries cannot revive old epoch and later epoch still enters`() = runTest {
        val gate = MonotonicConversationGate()
        val source = source(gate, RecordingSink())
        source.onSnapshot(envelope(epoch = 3))

        source.onNavigationInvalidated(4)
        source.onNavigationInvalidated(5)
        source.onSnapshot(envelope(epoch = 3))
        assertNull(gate.snapshot().current)
        source.onSnapshot(envelope(epoch = 5))

        assertEquals(5L, gate.snapshot().current?.windowEpoch)
    }

    @Test fun `bounded observer never launches per update when runtime sink is suspended`() = runTest {
        val gate = MonotonicConversationGate()
        val blocker = CompletableDeferred<Unit>()
        val sink = object : PetEventSink {
            override suspend fun emit(event: PetEvent): SubmitResult {
                blocker.await()
                return SubmitResult.Accepted
            }
        }
        val overflows = mutableListOf<GateSnapshot>()
        val source = source(gate, sink, capacity = 2, onOverflow = overflows::add)
        val envelope = envelope()
        val request = request(envelope, "r1")
        source.onSnapshot(envelope)
        runCurrent() // Consumer is now suspended in the one runtime call.
        source.onAnalysis(AnalysisUpdate.Started(request))
        repeat(10) { source.onAnalysis(AnalysisUpdate.ContextReady(request, it, it, false)) }

        assertTrue(overflows.isNotEmpty())
        assertTrue(overflows.all { it == GateSnapshot(gate.snapshot().revision, analysisKey(request)) })
        assertEquals(analysisKey(request), gate.snapshot().current)
        blocker.complete(Unit)
        runCurrent()
    }

    private fun TestScope.source(
        gate: ActiveConversationGate,
        sink: PetEventSink,
        completion: AnalysisCompletionSink = AnalysisCompletionSink { _, _ -> },
        capacity: Int = 16,
        onOverflow: (GateSnapshot) -> Unit = {},
        onContextChanged: (GateSnapshot) -> Unit = {}
    ) = ChatEventSource(
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        gate = gate,
        sink = sink,
        completion = completion,
        privacy = object : BehaviorPrivacyAuthorization {
            override fun mayUseCurrentScene() = true
            override fun mayUseMemory() = false
        },
        mapper = ChatAnalysisPetMapper(),
        now = { Instant.EPOCH },
        ids = object : PetIdGenerator {
            var next = 0
            override fun next() = "event-${++next}"
        },
        capacity = capacity,
        onOverflow = onOverflow,
        onContextChanged = onContextChanged
    )

    private fun envelope(epoch: Long = 1) = ChatSnapshotEnvelope(
        "c", 1, "com.tencent.mm", ChatSnapshot("title", listOf(Msg("other", "message"))), 7, epoch
    )

    private fun request(envelope: ChatSnapshotEnvelope, id: String) =
        AnalysisRequest(AnalysisToken(envelope.conversationId, envelope.generationId, id), envelope, "friend")

    private fun analysis() = Analysis(
        Choice("casual_chat", 0.9, emptyMap()), Score(1.0, 0.9, 9),
        Choice("nothing", 0.9, emptyMap()), 0.2,
        Choice("say_less", 0.9, emptyMap()), 0.8, null, emptyList(), 1
    )

    private class RecordingSink : PetEventSink {
        val events = mutableListOf<PetEvent>()
        override suspend fun emit(event: PetEvent): SubmitResult {
            events += event
            return SubmitResult.Accepted
        }
    }
}
