package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PetRuntimeTest {
    private val now = Instant.parse("2026-09-24T04:00:00Z")
    private val base = RuntimeContextKey("com.chat", 3, 2, "conversation", 4)
    private val r1 = base.copy(requestId = "r1")
    private val r2 = base.copy(requestId = "r2")
    private val noPlan = PetActionPlanner { _, _, _, _ -> emptyList() }

    private class Memory : PetMemoryRepository {
        var saved: RuntimeSnapshot? = null
        val batches = mutableListOf<SafeCommitBatch>()
        val durableEvents = mutableListOf<SafeEventRecord>()
        val durableReceipts = mutableListOf<SafeReceiptRecord>()
        var hold: CompletableDeferred<Unit>? = null
        var fail = false
        var throwOnLoad = false
        var throwOnCommit = false
        var cancelNextCommit = false
        var loadHold: CompletableDeferred<Unit>? = null
        var loadCalls = 0
        val scripted = ArrayDeque<PersistResult>()
        override suspend fun load(): RuntimeSnapshot? {
            loadCalls++
            loadHold?.await()
            if (throwOnLoad) throw IllegalStateException("private load error")
            return saved
        }
        override suspend fun commit(batch: SafeCommitBatch): PersistResult {
            batches += batch
            hold?.await()
            if (cancelNextCommit) {
                cancelNextCommit = false
                throw CancellationException("dependency timeout")
            }
            if (throwOnCommit) throw IllegalStateException("private commit error")
            if (fail) return PersistResult.FAILED
            val scriptedResult = scripted.removeFirstOrNull()
            if (scriptedResult == PersistResult.FAILED) return PersistResult.FAILED
            saved = batch.snapshot
            durableEvents += batch.events
            durableReceipts += batch.receipts
            return PersistResult.COMMITTED
        }
    }

    private class Effects : PetActionDispatcher {
        val calls = mutableListOf<ApprovedDispatch>()
        var hold: CompletableDeferred<Unit>? = null
        var receipt: (ApprovedDispatch) -> ExecutionReceipt = {
            val surface = when (it.request.action.type) {
                ActionType.ANIMATION -> ReceiptSurface.PET
                ActionType.PET_BUBBLE -> ReceiptSurface.BUBBLE
                ActionType.OVERLAY -> ReceiptSurface.OVERLAY
                ActionType.REPLY_PANEL -> ReceiptSurface.REPLY_PANEL
                ActionType.CONFIRMATION -> ReceiptSurface.CONFIRMATION
            }
            ExecutionReceipt.Succeeded(it.request.id, it.request.action.type, surface = surface, count = 1)
        }
        override suspend fun dispatch(approved: ApprovedDispatch): ExecutionReceipt {
            calls += approved
            hold?.await()
            return receipt(approved)
        }
    }

    private fun runtime(scope: kotlinx.coroutines.CoroutineScope, gate: ActiveConversationGate,
        memory: Memory, effects: Effects, current: () -> Instant = { now }) =
        PetRuntime(scope, gate, memory, effects, noPlan,
        PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { current() }, PetIdGenerator { "generated" },
        PetRandom { 0.5f })

    @Test fun `held effect cannot block a later conversation state transition`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1)))
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("a1"), PetAction.PlayAnimation(PetAnimation.THINKING)), r1))))
        runCurrent()
        assertEquals(1, effects.calls.size)
        gate.advanceSnapshot(base.copy(windowEpoch = 3, generationId = 5))
        val newer = base.copy(windowEpoch = 3, generationId = 5)
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.ChatObserved(EventId("new"), now, newer, false)))
        assertEquals(newer, runtime.state.value.context.source)
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(newer, runtime.state.value.context.source)
        runtime.stop()
    }

    @Test fun `budget reservation must be committed before proactive bubble is dispatched`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        memory.hold = CompletableDeferred()
        val proposal = ActionProposal(ActionRequest(ActionRequestId("bubble"), PetAction.ShowPetBubble("SECRET_TEXT")), r1)
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(proposal)))
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        assertTrue(memory.batches.any { it.snapshot.pendingReservations.containsKey(ActionRequestId("bubble")) })
        assertFalse(memory.batches.toString().contains("SECRET_TEXT"))
        memory.hold!!.complete(Unit)
        runCurrent()
        assertEquals(1, effects.calls.size)
        runtime.stop()
    }

    @Test fun `same ids are deduplicated in flight and after restart`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        val event = PetEvent.AnalysisStarted(EventId("e"), now, r1)
        assertEquals(SubmitResult.Accepted, runtime.submit(event))
        assertEquals(SubmitResult.Duplicate, runtime.submit(event))
        val proposal = ActionProposal(ActionRequest(ActionRequestId("a"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1)
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(proposal)))
        assertEquals(SubmitResult.Duplicate, runtime.submit(listOf(proposal)))
        runCurrent()
        assertEquals(1, effects.calls.size)
        effects.hold!!.complete(Unit)
        runCurrent()
        runtime.stop()
        val second = runtime(this, gate, memory, Effects())
        second.start()
        assertEquals(SubmitResult.Duplicate, second.submit(event))
        assertEquals(SubmitResult.Duplicate, second.submit(listOf(proposal)))
        second.stop()
    }

    @Test fun `same generation newer request rejects late completion and proposal`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects()
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start1"), now, r1))
        gate.advanceAnalysis(r2)
        runtime.submit(PetEvent.AnalysisStarted(EventId("start2"), now, r2))
        assertEquals(SubmitResult.StaleContext, runtime.submit(PetEvent.AnalysisCompleted(EventId("old"), now, r1,
            SceneSummary(), listOf("old"))))
        assertEquals(SubmitResult.StaleContext, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("old-action"), PetAction.ShowReplyCandidates(listOf("old"), r1)), r1))))
        assertEquals(r2, runtime.state.value.context.source)
        assertTrue(effects.calls.isEmpty())
        runtime.stop()
    }

    @Test fun `failed reservation degrades storage and prevents proactive dispatch`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        memory.fail = true
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"), PetAction.ShowPetBubble("hello")), r1)))
        runCurrent()
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        assertTrue(effects.calls.isEmpty())
        assertEquals(SubmitResult.StorageDegraded, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("more"), PetAction.ShowPetBubble("more")), r1))))
        runtime.stop()
    }

    @Test fun `wrong receipt id and unknown evidence never spend budget`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { receipt = {
            ExecutionReceipt.Succeeded(ActionRequestId("wrong"), ActionType.PET_BUBBLE, mapOf("unknown" to "text"))
        } }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"), PetAction.ShowPetBubble("hello")), r1)))
        runCurrent()
        assertEquals(3, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `bubble receipt with wrong UI surface is not accepted as success`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { receipt = {
            ExecutionReceipt.Succeeded(it.request.id, ActionType.PET_BUBBLE,
                surface = ReceiptSurface.PET, count = 1)
        } }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("hello")), r1)))
        runCurrent()
        assertEquals(3, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `stop ends admitted submissions and rejects future calls`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        val runtime = runtime(this, gate, Memory(), Effects().apply { hold = CompletableDeferred() })
        runtime.start()
        val pending = async { runtime.submit(PetEvent.ChatObserved(EventId("e"), now, base, false)) }
        runCurrent()
        assertTrue(pending.isCompleted)
        runtime.stop()
        assertEquals(RuntimeHealth.CLOSED, runtime.health.value)
        assertEquals(SubmitResult.Closed, runtime.submit(PetEvent.ChatObserved(EventId("later"), now, base, false)))
        runtime.stop()
    }

    @Test fun `old gate revision cannot commit a late bubble even if key returns`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        assertEquals(1, effects.calls.size)
        gate.advanceAnalysis(r2)
        gate.advanceAnalysis(r1)
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(3, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `restart keeps an unresolved reservation in today's budget without replay`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val firstEffects = Effects().apply { hold = CompletableDeferred() }
        val first = runtime(this, gate, memory, firstEffects)
        first.start()
        first.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        first.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("reserved"),
            PetAction.ShowPetBubble("original")), r1)))
        runCurrent()
        assertEquals(1, firstEffects.calls.size)
        first.stop()
        assertTrue(memory.saved!!.pendingReservations.containsKey(ActionRequestId("reserved")))

        val nextEffects = Effects()
        var currentTime = now
        val next = runtime(this, gate, memory, nextEffects) { currentTime }
        next.start()
        assertEquals(SubmitResult.Duplicate, next.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("reserved"), PetAction.ShowPetBubble("original")), r1))))
        (1..3).forEach { index ->
            next.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("new$index"),
                PetAction.ShowPetBubble("new$index")), r1)))
            runCurrent()
            currentTime = currentTime.plusSeconds(31 * 60L)
        }
        assertEquals(2, nextEffects.calls.size)
        next.stop()
    }

    @Test fun `dispatcher exception is structured failure without budget charge`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { receipt = { throw IllegalStateException("private error") } }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        assertEquals(3, runtime.state.value.proactiveBudget)
        assertFalse(memory.batches.toString().contains("private error"))
        runtime.stop()
    }

    @Test fun `actor event id window keeps only newest 256`() = runTest {
        val gate = MonotonicConversationGate()
        val memory = Memory()
        val runtime = runtime(this, gate, memory, Effects())
        runtime.start()
        (1..257).forEach { index ->
            runtime.submit(PetEvent.ModeChanged(EventId("e$index"), now, PresenceMode.ACTIVE))
            runCurrent()
        }
        assertEquals(256, memory.saved!!.recentEventIds.size)
        assertEquals("e2", memory.saved!!.recentEventIds.first().value)
        runtime.stop()
    }

    @Test fun `held IO writer cannot block a new conversation event`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        val memory = Memory().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, Effects())
        runtime.start()
        runtime.submit(PetEvent.ChatObserved(EventId("a"), now, base, false))
        runCurrent()
        val newer = base.copy(windowEpoch = 3, generationId = 5)
        gate.advanceSnapshot(newer)
        assertEquals(SubmitResult.Accepted,
            runtime.submit(PetEvent.ChatObserved(EventId("b"), now, newer, false)))
        assertEquals(newer, runtime.state.value.context.source)
        memory.hold!!.complete(Unit)
        runCurrent()
        runtime.stop()
    }

    @Test fun `a held effect has a bounded pending action set`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        (1..64).forEach { index ->
            assertEquals(SubmitResult.Accepted, runtime.submit(listOf(ActionProposal(
                ActionRequest(ActionRequestId("a$index"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1))))
            runCurrent()
        }
        assertEquals(SubmitResult.Backpressure, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("overflow"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1))))
        runtime.stop()
    }

    @Test fun `load and commit exceptions yield degraded health without private error text`() = runTest {
        val gate = MonotonicConversationGate()
        val loadFailure = Memory().apply { throwOnLoad = true }
        val failedStart = runtime(this, gate, loadFailure, Effects())
        failedStart.start()
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, failedStart.health.value)
        failedStart.stop()

        val memory = Memory().apply { throwOnCommit = true }
        val runtime = runtime(this, gate, memory, Effects())
        runtime.start()
        runtime.submit(PetEvent.ModeChanged(EventId("mode"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        assertFalse(memory.batches.toString().contains("private commit error"))
        runtime.stop()
    }

    @Test fun `cancelled waiter does not cancel an already queued event`() = runTest {
        val gate = MonotonicConversationGate()
        val runtime = runtime(this, gate, Memory(), Effects())
        runtime.start()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            runtime.submit(PetEvent.ModeChanged(EventId("mode"), now, PresenceMode.ACTIVE))
        }
        waiting.cancel()
        runCurrent()
        assertEquals(PresenceMode.ACTIVE, runtime.state.value.presenceMode)
        runtime.stop()
    }

    @Test fun `stop cancels held effect and IO workers`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory().apply { hold = CompletableDeferred() }
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("a"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runCurrent()
        assertEquals(1, effects.calls.size)
        runtime.stop()
        assertEquals(RuntimeHealth.CLOSED, runtime.health.value)
    }

    @Test fun `submits beyond the main channel capacity all settle`() = runTest {
        val gate = MonotonicConversationGate()
        val runtime = runtime(this, gate, Memory(), Effects())
        runtime.start()
        val submissions = (1..80).map { index ->
            async(start = CoroutineStart.UNDISPATCHED) {
                runtime.submit(PetEvent.ModeChanged(EventId("mode$index"), now, PresenceMode.ACTIVE))
            }
        }
        runCurrent()
        assertTrue(submissions.all { it.isCompleted })
        assertTrue(submissions.all { it.await() == SubmitResult.Accepted })
        runtime.stop()
    }

    @Test fun `local pet tap remains usable after chat window invalidation`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects()
        val runtime = PetRuntime(this, gate, Memory(), effects, LocalPetActionPlanner(),
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            object : PetIdGenerator { var n = 0; override fun next() = "local-${++n}" },
            PetRandom { 0.5f })
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        val before = effects.calls.size
        gate.invalidate(3)
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.PetTapped(EventId("tap"), now)))
        runCurrent()
        assertEquals(before + 2, effects.calls.size)
        runtime.stop()
    }

    @Test fun `close command resolves an admitted submission queued after it`() = runTest {
        val runtime = runtime(this, MonotonicConversationGate(), Memory(), Effects())
        runtime.start()
        // Inject Close to reproduce the exact actor boundary without relying on thread timing.
        val commandsField = PetRuntime::class.java.getDeclaredField("commands").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val commands = commandsField.get(runtime) as Channel<Any>
        val commandType = PetRuntime::class.java.declaredClasses.single { it.simpleName == "Command" }
        val closeType = commandType.declaredClasses.single { it.simpleName == "Close" }
        val constructor = closeType.declaredConstructors.single().apply { isAccessible = true }
        val closed = CompletableDeferred<Unit>()
        commands.send(constructor.newInstance(closed))
        closed.await()
        assertEquals(SubmitResult.Closed, withTimeout(100) {
            runtime.submit(PetEvent.ModeChanged(EventId("late"), now, PresenceMode.ACTIVE))
        })
        runtime.stop()
        runtime.stop()
    }

    @Test fun `cancellation before channel admission does not enqueue event`() = runTest {
        val delegate = MonotonicConversationGate()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pause = AtomicBoolean(false)
        val gate = object : ActiveConversationGate by delegate {
            override fun snapshot(): GateSnapshot {
                if (pause.get()) {
                    entered.countDown()
                    release.await()
                }
                return delegate.snapshot()
            }
        }
        val runtime = runtime(this, gate, Memory(), Effects())
        runtime.start()
        pause.set(true)
        val submitting = async(Dispatchers.Default) {
            runtime.submit(PetEvent.ModeChanged(EventId("cancelled"), now, PresenceMode.ACTIVE))
        }
        assertTrue(withContext(Dispatchers.IO) { entered.await(2, TimeUnit.SECONDS) })
        submitting.cancel()
        release.countDown()
        submitting.join()
        runCurrent()
        assertEquals(PresenceMode.LOW_DISTURBANCE, runtime.state.value.presenceMode)
        runtime.stop()
    }

    @Test fun `duplicate snapshot after analysis start keeps request identity and completion`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val runtime = runtime(this, gate, Memory(), Effects())
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        assertEquals(SubmitResult.Accepted,
            runtime.submit(PetEvent.ChatObserved(EventId("rescan"), now, base, false)))
        assertEquals(r1, runtime.state.value.context.source)
        assertEquals(PetActivity.ANALYZING, runtime.state.value.activity)
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.AnalysisCompleted(EventId("done"),
            now, r1, SceneSummary(), emptyList())))
        runtime.stop()
    }

    @Test fun `candidate action source must equal outer expected across every identity field`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects()
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        val wrongSources = listOf(r1.copy(requestId = "old"), r1.copy(windowId = 99),
            r1.copy(windowEpoch = 1), r1.copy(generationId = 3))
        wrongSources.forEachIndexed { index, source ->
            val result = runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bad$index"),
                PetAction.ShowReplyCandidates(listOf("old"), source)), r1)))
            assertEquals(SubmitResult.StaleContext, result)
        }
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        runtime.stop()
    }

    @Test fun `in flight action id survives eviction from recent window`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("original"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runCurrent()
        (1..256).forEach { index ->
            runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("other$index"),
                PetAction.ShowPetBubble("text")), r1)))
            runCurrent()
        }
        assertEquals(SubmitResult.Duplicate, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("original"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1))))
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(1, effects.calls.count { it.request.id == ActionRequestId("original") })
        runtime.stop()
    }

    @Test fun `restored unresolved reservation id cannot be resubmitted outside recent window`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory().apply {
            saved = RuntimeSnapshot(PetState(context = PetContext(source = r1)), 4, emptyList(),
                (1..256).map { ActionRequestId("recent$it") },
                mapOf(ActionRequestId("unresolved") to ProactiveReservation(
                    LocalDate.of(2026, 9, 24), ActionType.PET_BUBBLE, 1)))
        }
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        assertEquals(SubmitResult.Duplicate, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("unresolved"), PetAction.ShowPetBubble("again")), r1))))
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        runtime.stop()
    }

    @Test fun `failed earlier commit revokes a later successful reservation ack`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        memory.hold = CompletableDeferred()
        memory.scripted.addAll(listOf(PersistResult.FAILED, PersistResult.COMMITTED))
        runtime.submit(PetEvent.ModeChanged(EventId("first"), now, PresenceMode.ACTIVE))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("after-failure"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        memory.hold!!.complete(Unit)
        runCurrent()
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        assertTrue(effects.calls.isEmpty())
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("after-failure") && it.reason == ReceiptFailureReason.STORAGE_DEGRADED })
        runtime.stop()
    }

    @Test fun `full IO queue rolls back reservation and gives failed receipt`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        memory.hold = CompletableDeferred()
        repeat(65) { index ->
            runtime.submit(PetEvent.ModeChanged(EventId("fill$index"), now, PresenceMode.ACTIVE))
        }
        runCurrent()
        assertEquals(SubmitResult.StorageDegraded, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("overflow"), PetAction.ShowPetBubble("text")), r1))))
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        assertTrue(receipts.any { it is ExecutionReceipt.Failed && it.actionId == ActionRequestId("overflow") })
        memory.hold!!.complete(Unit)
        runCurrent()
        runtime.submit(PetEvent.ModeChanged(EventId("after"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertFalse(memory.saved!!.pendingReservations.containsKey(ActionRequestId("overflow")))
        assertTrue(memory.batches.any { batch -> batch.receipts.any {
            it.actionId == ActionRequestId("overflow") } })
        runtime.stop()
    }

    @Test fun `full IO queue does not dispatch a zero cost proactive animation`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        memory.hold = CompletableDeferred()
        repeat(65) { index ->
            runtime.submit(PetEvent.ModeChanged(EventId("fill$index"), now, PresenceMode.ACTIVE))
        }
        runCurrent()
        assertEquals(SubmitResult.StorageDegraded, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("animation-overflow"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1))))
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        memory.hold!!.complete(Unit)
        runCurrent()
        runtime.stop()
    }

    @Test fun `queued bubble is rechecked after scene becomes sensitive`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("held"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("should stay hidden")), r1)))
        runCurrent()
        runtime.submit(PetEvent.AnalysisCompleted(EventId("sensitive"), now, r1,
            SceneSummary(sensitivity = SceneSensitivity.SENSITIVE), emptyList()))
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(ActionRequestId("held")), effects.calls.map { it.request.id })
        runtime.stop()
    }

    @Test fun `queued bubble is rechecked after three ignored shown bubbles`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("held"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("should stay hidden")), r1)))
        runCurrent()
        repeat(3) { index -> runtime.submit(PetEvent.BubbleDismissed(EventId("timeout$index"),
            now, DismissReason.TIMEOUT)) }
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(ActionRequestId("held")), effects.calls.map { it.request.id })
        runtime.stop()
    }

    @Test fun `second bubble waits for first receipt cooldown before effect starts`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("first"),
            PetAction.ShowPetBubble("one")), r1)))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("second"),
            PetAction.ShowPetBubble("two")), r1)))
        runCurrent()
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(ActionRequestId("first")), effects.calls.map { it.request.id })
        assertEquals(2, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `planner exception rejects command and actor serves next event`() = runTest {
        val planner = PetActionPlanner { event, _, _, _ ->
            if (event is PetEvent.PetTapped) throw IllegalStateException("planner secret")
            emptyList()
        }
        val runtime = PetRuntime(this, MonotonicConversationGate(), Memory(), Effects(), planner,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            PetIdGenerator { "id" }, PetRandom { 0.5f })
        runtime.start()
        val failure = withTimeout(100) { runtime.submit(PetEvent.PetTapped(EventId("tap"), now)) }
        assertTrue(failure != SubmitResult.Accepted)
        assertEquals(SubmitResult.Accepted, withTimeout(100) {
            runtime.submit(PetEvent.ModeChanged(EventId("next"), now, PresenceMode.ACTIVE))
        })
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `empty and repeated generated action ids reject without partial effects`() = runTest {
        val gate = MonotonicConversationGate()
        val emptyEffects = Effects()
        val empty = PetRuntime(this, gate, Memory(), emptyEffects, LocalPetActionPlanner(),
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            PetIdGenerator { "" }, PetRandom { 0.5f })
        empty.start()
        assertTrue(withTimeout(100) { empty.submit(PetEvent.PetTapped(EventId("empty"), now)) }
            != SubmitResult.Accepted)
        assertTrue(emptyEffects.calls.isEmpty())
        withTimeout(100) { empty.stop() }

        val repeatedEffects = Effects()
        val repeated = PetRuntime(this, gate, Memory(), repeatedEffects, LocalPetActionPlanner(),
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            PetIdGenerator { "same" }, PetRandom { 0.5f })
        repeated.start()
        assertTrue(withTimeout(100) { repeated.submit(PetEvent.PetTapped(EventId("repeat"), now)) }
            != SubmitResult.Accepted)
        runCurrent()
        assertTrue(repeatedEffects.calls.isEmpty())
        withTimeout(100) { repeated.stop() }
    }

    @Test fun `clock exception rejects event without killing actor`() = runTest {
        var failClock = true
        val runtime = PetRuntime(this, MonotonicConversationGate(), Memory(), Effects(), noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (failClock) throw IllegalStateException("clock secret")
                now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        runtime.start()
        assertTrue(withTimeout(100) { runtime.submit(PetEvent.ModeChanged(EventId("first"), now,
            PresenceMode.ACTIVE)) } != SubmitResult.Accepted)
        failClock = false
        assertEquals(SubmitResult.Accepted, withTimeout(100) {
            runtime.submit(PetEvent.ModeChanged(EventId("second"), now, PresenceMode.ACTIVE))
        })
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `dispatcher local cancellation fails one action and continues worker`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effects = Effects().apply { receipt = {
            if (it.request.id == ActionRequestId("first")) throw CancellationException("effect timeout")
            ExecutionReceipt.Succeeded(it.request.id, ActionType.ANIMATION,
                surface = ReceiptSurface.PET, count = 1)
        } }
        val runtime = runtime(this, gate, Memory(), effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        repeat(2) { index ->
            val id = if (index == 0) "first" else "second"
            runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId(id),
                PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        }
        runCurrent()
        assertEquals(listOf(ActionRequestId("first"), ActionRequestId("second")),
            effects.calls.map { it.request.id })
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `repository local cancellation fails one batch and continues IO worker`() = runTest {
        val memory = Memory().apply { cancelNextCommit = true }
        val runtime = runtime(this, MonotonicConversationGate(), memory, Effects())
        runtime.start()
        runtime.submit(PetEvent.ModeChanged(EventId("first"), now, PresenceMode.ACTIVE))
        runtime.submit(PetEvent.ModeChanged(EventId("second"), now, PresenceMode.LOW_DISTURBANCE))
        runCurrent()
        assertEquals(EventId("second"), memory.saved?.recentEventIds?.last())
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `stop cancels a suspended shared initialization without starting workers`() = runTest {
        val memory = Memory().apply { loadHold = CompletableDeferred() }
        val runtime = runtime(this, MonotonicConversationGate(), memory, Effects())
        val first = backgroundScope.async { runCatching { runtime.start() } }
        val second = backgroundScope.async { runCatching { runtime.start() } }
        runCurrent()
        assertEquals(1, memory.loadCalls)
        withTimeout(100) { runtime.stop() }
        runCurrent()
        assertTrue(first.isCompleted)
        assertTrue(second.isCompleted)
        assertEquals(RuntimeHealth.CLOSED, runtime.health.value)
        assertEquals(SubmitResult.Closed, runtime.submit(PetEvent.ModeChanged(EventId("late"), now,
            PresenceMode.ACTIVE)))
    }

    @Test fun `load cancellation is not converted into a ready degraded runtime`() = runTest {
        val memory = Memory().apply { loadHold = CompletableDeferred() }
        val runtime = runtime(this, MonotonicConversationGate(), memory, Effects())
        val starting = backgroundScope.async { runCatching { runtime.start() } }
        runCurrent()
        memory.loadHold!!.cancel(CancellationException("load cancelled"))
        runCurrent()
        assertTrue(starting.isCompleted)
        assertEquals(RuntimeHealth.CLOSED, runtime.health.value)
        assertEquals(SubmitResult.Closed, runtime.submit(PetEvent.ModeChanged(EventId("late"), now,
            PresenceMode.ACTIVE)))
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `restored future day reservations still occupy budget after clock rollback`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val effectiveDay = LocalDate.of(2026, 9, 25)
        val memory = Memory().apply {
            saved = RuntimeSnapshot(PetState(context = PetContext(source = r1),
                proactiveBudget = 3, proactiveBudgetDay = effectiveDay), 4, emptyList(), emptyList(),
                (1..3).associate { index -> ActionRequestId("held$index") to
                    ProactiveReservation(effectiveDay, ActionType.PET_BUBBLE, 1) })
        }
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects) { now }
        runtime.start()
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("extra"), PetAction.ShowPetBubble("text")), r1))))
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        assertEquals(effectiveDay, runtime.state.value.proactiveBudgetDay)
        runtime.stop()
    }

    @Test fun `reservation ack after midnight expires old action before dispatch`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        var wall = Instant.parse("2026-09-24T15:59:00Z")
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects) { wall }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), wall, r1))
        runCurrent()
        memory.hold = CompletableDeferred()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("before-midnight"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        wall = Instant.parse("2026-09-24T16:01:00Z")
        memory.hold!!.complete(Unit)
        runCurrent()
        assertTrue(effects.calls.isEmpty())
        assertEquals(LocalDate.of(2026, 9, 25), runtime.state.value.proactiveBudgetDay)
        assertEquals(3, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `old day in flight success does not spend the new day budget`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        var wall = Instant.parse("2026-09-24T15:59:00Z")
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, Memory(), effects) { wall }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), wall, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("in-flight"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        assertEquals(1, effects.calls.size)
        wall = Instant.parse("2026-09-24T16:01:00Z")
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(LocalDate.of(2026, 9, 25), runtime.state.value.proactiveBudgetDay)
        assertEquals(3, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `effect authorization exception terminates that action and serves next`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        var failAfter = Int.MAX_VALUE
        val effects = Effects().apply {
            hold = CompletableDeferred()
            receipt = {
                if (it.request.id == ActionRequestId("first"))
                    ExecutionReceipt.Failed(it.request.id, it.request.action.type,
                        ReceiptFailureReason.DISPATCH_ERROR)
                else ExecutionReceipt.Succeeded(it.request.id, it.request.action.type,
                    surface = ReceiptSurface.PET, count = 1)
            }
        }
        val runtime = PetRuntime(this, gate, Memory(), effects, noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (failAfter-- == 0) throw IllegalStateException("clock fault")
                now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        repeat(2) { index ->
            val id = if (index == 0) "first" else "second"
            runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId(id),
                PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        }
        runCurrent()
        failAfter = 2 // first receipt and its safe write use two reads before next authorization.
        effects.hold!!.complete(Unit)
        runCurrent()
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("second") })
        failAfter = Int.MAX_VALUE
        assertEquals(RuntimeHealth.READY, runtime.health.value)
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("third"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1))))
        runCurrent()
        assertEquals(listOf(ActionRequestId("first"), ActionRequestId("third")),
            effects.calls.map { it.request.id })
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `receipt processing clock fault preserves displayed action reservation and worker`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        var failClock = false
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = PetRuntime(this, gate, memory, effects, noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (failClock) throw IllegalStateException("clock fault")
                now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        failClock = true
        effects.hold!!.complete(Unit)
        runCurrent()
        assertTrue(receipts.any { it is ExecutionReceipt.Succeeded &&
            it.actionId == ActionRequestId("bubble") })
        failClock = false
        runtime.submit(PetEvent.ModeChanged(EventId("after"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertTrue(memory.saved!!.pendingReservations.containsKey(ActionRequestId("bubble")))
        assertEquals(3, runtime.state.value.proactiveBudget)
        withTimeout(100) { runtime.stop() }
    }

    @Test fun `parent cancellation inside restored clock cannot publish ready or strand callers`() = runTest {
        val parentJob = SupervisorJob()
        val parent = CoroutineScope(parentJob + StandardTestDispatcher(testScheduler))
        val memory = Memory().apply {
            saved = RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap())
        }
        val runtime = PetRuntime(parent, MonotonicConversationGate(), memory, Effects(), noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                parentJob.cancel()
                now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        val starting = backgroundScope.async { runCatching { runtime.start() } }
        runCurrent()
        assertTrue(starting.isCompleted)
        assertEquals(RuntimeHealth.CLOSED, runtime.health.value)
        val submitted = backgroundScope.async {
            runtime.submit(PetEvent.ModeChanged(EventId("after-parent-stop"), now, PresenceMode.ACTIVE))
        }
        val stopping = backgroundScope.async { runtime.stop() }
        runCurrent()
        assertTrue(submitted.isCompleted)
        assertEquals(SubmitResult.Closed, submitted.await())
        assertTrue(stopping.isCompleted)
    }

    @Test fun `planner local cancellation settles current event and actor continues`() = runTest {
        val planner = PetActionPlanner { event, _, _, _ ->
            if (event is PetEvent.PetTapped) throw CancellationException("local planner timeout")
            emptyList()
        }
        val runtime = PetRuntime(this, MonotonicConversationGate(), Memory(), Effects(), planner,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            PetIdGenerator { "id" }, PetRandom { 0.5f })
        runtime.start()
        val waiting = backgroundScope.async { runtime.submit(PetEvent.PetTapped(EventId("tap"), now)) }
        try {
            runCurrent()
            assertTrue(waiting.isCompleted)
            assertEquals(SubmitResult.DependencyFailed, waiting.await())
            assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.ModeChanged(EventId("after"), now,
                PresenceMode.ACTIVE)))
        } finally {
            waiting.cancel()
            runtime.stop()
        }
    }

    @Test fun `published degraded health already revokes the prior approved dispatch`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("text")), r1)))
        runCurrent()
        val approved = effects.calls.single()
        assertTrue(approved.isStillCurrent())
        var validAtPublication: Boolean? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            runtime.health.collect { current ->
                if (current == RuntimeHealth.STORAGE_DEGRADED)
                    validAtPublication = approved.isStillCurrent()
            }
        }
        memory.fail = true
        runtime.submit(PetEvent.ModeChanged(EventId("fail"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertEquals(false, validAtPublication)
        runtime.stop()
    }

    @Test fun `second receipt clock fault cannot erase a successful displayed bubble`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        var receiptPhase = false
        var reads = 0
        val runtime = PetRuntime(this, gate, memory, effects, noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (receiptPhase && ++reads == 2) throw IllegalStateException("clock fault")
                now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("shown")), r1)))
        runCurrent()
        receiptPhase = true
        effects.hold!!.complete(Unit)
        runCurrent()
        assertTrue(receipts.any { it is ExecutionReceipt.Succeeded &&
            it.actionId == ActionRequestId("bubble") })
        assertEquals(2, runtime.state.value.proactiveBudget)
        assertFalse(memory.saved!!.pendingReservations.containsKey(ActionRequestId("bubble")))
        runtime.stop()
    }

    @Test fun `one receipt crossing midnight cannot debit the new budget day`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val old = Instant.parse("2026-09-24T15:59:59Z")
        val newer = Instant.parse("2026-09-24T16:00:01Z")
        val effects = Effects().apply { hold = CompletableDeferred() }
        var receiptPhase = false
        var receiptReads = 0
        val runtime = runtime(this, gate, Memory(), effects) {
            if (!receiptPhase) old else if (receiptReads++ == 0) old else newer
        }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), old, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("shown")), r1)))
        runCurrent()
        receiptPhase = true
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(LocalDate.of(2026, 9, 25), runtime.state.value.proactiveBudgetDay)
        assertEquals(3, runtime.state.value.proactiveBudget)
        runtime.stop()
    }

    @Test fun `tap prepares both actions from one time sample without partial failure`() = runTest {
        var reads = 0
        val effects = Effects()
        val runtime = PetRuntime(this, MonotonicConversationGate(), Memory(), effects,
            LocalPetActionPlanner(), PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (++reads == 2) throw IllegalStateException("clock fault")
                now
            }, object : PetIdGenerator { var n = 0; override fun next() = "tap-${++n}" },
            PetRandom { 0.5f })
        runtime.start()
        val tap = PetEvent.PetTapped(EventId("tap"), now)
        assertEquals(SubmitResult.Accepted, runtime.submit(tap))
        runCurrent()
        assertEquals(2, effects.calls.size)
        assertEquals(now, runtime.state.value.lastInteractionAt)
        assertEquals(SubmitResult.Duplicate, runtime.submit(tap))
        runtime.stop()
    }

    @Test fun `IO saturation revokes queued and awaiting bubbles but not executing effect`() = runTest {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(base)
        gate.advanceAnalysis(r1)
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("executing"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("queued"),
            PetAction.ShowPetBubble("queued text")), r1)))
        runCurrent()
        assertEquals(listOf(ActionRequestId("executing")), effects.calls.map { it.request.id })
        memory.hold = CompletableDeferred()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("awaiting"),
            PetAction.ShowPetBubble("awaiting text")), r1)))
        runCurrent()
        repeat(65) { index ->
            runtime.submit(PetEvent.ModeChanged(EventId("fill$index"), now, PresenceMode.ACTIVE))
        }
        runCurrent()
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("queued") &&
            it.reason == ReceiptFailureReason.STORAGE_DEGRADED })
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("awaiting") &&
            it.reason == ReceiptFailureReason.STORAGE_DEGRADED })
        assertFalse(receipts.any { it.actionId == ActionRequestId("executing") })
        memory.hold!!.complete(Unit)
        runCurrent()
        assertFalse(memory.saved!!.pendingReservations.containsKey(ActionRequestId("queued")))
        assertFalse(memory.saved!!.pendingReservations.containsKey(ActionRequestId("awaiting")))
        assertTrue(memory.batches.any { batch -> batch.receipts.any {
            it.actionId == ActionRequestId("queued") } })
        effects.hold!!.complete(Unit)
        runCurrent()
        assertTrue(receipts.any { it is ExecutionReceipt.Succeeded &&
            it.actionId == ActionRequestId("executing") })
        runtime.stop()
    }

    @Test fun `cleanup success ack does not retry on repeated clock faults`() = runTest {
        val memory = Memory()
        var failures = 0
        val runtime = PetRuntime(this, MonotonicConversationGate(), memory, Effects(), noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (failures > 0) { failures--; throw IllegalStateException("clock fault") }
                now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        runtime.start()
        runtime.submit(PetEvent.ModeChanged(EventId("mode"), now, PresenceMode.ACTIVE))
        failures = 3
        runCurrent()
        assertTrue(memory.batches.size <= 2)
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        runtime.stop()
    }

    @Test fun `navigation after event validation rejects its old local action before queueing`() = runTest {
        val delegate = MonotonicConversationGate()
        delegate.advanceSnapshot(base)
        delegate.advanceAnalysis(r1)
        var armed = false
        var reads = 0
        val gate = object : ActiveConversationGate by delegate {
            override fun snapshot(): GateSnapshot {
                val current = delegate.snapshot()
                if (armed && ++reads == 3) delegate.advanceAnalysis(r2)
                return current
            }
        }
        val planner = PetActionPlanner { event, _, ids, _ ->
            if (event is PetEvent.AnalysisStarted || event is PetEvent.AnalysisCompleted)
                listOf(ActionRequest(ActionRequestId(ids.next()), PetAction.PlayAnimation(PetAnimation.IDLE)))
            else emptyList()
        }
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = PetRuntime(this, gate, Memory(), effects, planner,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            object : PetIdGenerator { var n = 0; override fun next() = "local-${++n}" },
            PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        assertEquals(1, effects.calls.size)
        armed = true
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.AnalysisCompleted(
            EventId("done"), now, r1, SceneSummary(), emptyList())))
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("local-2") && it.reason == ReceiptFailureReason.STALE_CONTEXT })
        effects.hold!!.complete(Unit)
        runCurrent()
        assertEquals(1, effects.calls.size)
        runtime.stop()
    }

    @Test fun `accepted tap gives both actions failed receipts when IO fills after event commit`() = runTest {
        val memory = Memory().apply { hold = CompletableDeferred() }
        val effects = Effects()
        val local = LocalPetActionPlanner()
        val planner = PetActionPlanner { event, state, ids, random ->
            if (event is PetEvent.PetTapped) local.plan(event, state, ids, random) else emptyList()
        }
        val runtime = PetRuntime(this, MonotonicConversationGate(), memory, effects, planner,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            object : PetIdGenerator { var n = 0; override fun next() = "tap-${++n}" },
            PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.ModeChanged(EventId("fill0"), now, PresenceMode.ACTIVE))
        runCurrent()
        repeat(63) { index ->
            runtime.submit(PetEvent.ModeChanged(EventId("fill${index + 1}"), now, PresenceMode.ACTIVE))
        }
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.PetTapped(EventId("tap"), now)))
        runCurrent()
        assertEquals(now, runtime.state.value.lastInteractionAt)
        assertEquals(setOf(ActionRequestId("tap-1"), ActionRequestId("tap-2")),
            receipts.filterIsInstance<ExecutionReceipt.Failed>().map { it.actionId }.toSet())
        assertTrue(effects.calls.isEmpty())
        memory.hold!!.complete(Unit)
        runCurrent()
        assertEquals(EventId("tap"), memory.saved?.recentEventIds?.last())
        runtime.stop()
    }

    @Test fun `cancelled first stop waiter cannot complete shared shutdown before effect cleanup`() = runTest {
        val gate = MonotonicConversationGate().apply { advanceSnapshot(base); advanceAnalysis(r1) }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dispatcher = PetActionDispatcher { approved ->
            try { CompletableDeferred<Unit>().await() }
            finally { withContext(NonCancellable) { entered.complete(Unit); release.await() } }
            ExecutionReceipt.Succeeded(approved.request.id, approved.request.action.type,
                surface = ReceiptSurface.PET, count = 1)
        }
        val runtime = PetRuntime(this, gate, Memory(), dispatcher, noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock { now },
            PetIdGenerator { "id" }, PetRandom { 0.5f })
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("held"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runCurrent()
        val first = backgroundScope.async { runtime.stop() }
        try {
            runCurrent()
            assertTrue(entered.isCompleted)
            first.cancel()
            runCurrent()
            val second = backgroundScope.async { runtime.stop() }
            runCurrent()
            assertFalse("shutdown still owns an effect cleanup", second.isCompleted)
            release.complete(Unit)
            runCurrent()
            assertTrue(second.isCompleted)
            assertEquals(RuntimeHealth.CLOSED, runtime.health.value)
        } finally { release.complete(Unit) }
    }

    @Test fun `concurrent stops and stop before start share closed completion`() = runTest {
        val unstarted = runtime(this, MonotonicConversationGate(), Memory(), Effects())
        unstarted.stop()
        unstarted.start()
        assertEquals(RuntimeHealth.CLOSED, unstarted.health.value)

        val running = runtime(this, MonotonicConversationGate(), Memory(), Effects())
        running.start()
        val first = backgroundScope.async { running.stop() }
        val second = backgroundScope.async { running.stop() }
        runCurrent()
        assertTrue(first.isCompleted)
        assertTrue(second.isCompleted)
        assertEquals(RuntimeHealth.CLOSED, running.health.value)
    }

    @Test fun `clock failure after newer request still reports stale old dispatch`() = runTest {
        val gate = MonotonicConversationGate().apply { advanceSnapshot(base); advanceAnalysis(r1) }
        val effects = Effects().apply { hold = CompletableDeferred() }
        var fault = false
        val runtime = PetRuntime(this, gate, Memory(), effects, noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (fault) throw IllegalStateException("clock") else now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("old-request"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runCurrent()
        gate.advanceAnalysis(r2)
        fault = true
        effects.hold!!.complete(Unit)
        runCurrent()
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("old-request") && it.reason == ReceiptFailureReason.STALE_CONTEXT })
        assertFalse(receipts.any { it is ExecutionReceipt.Succeeded &&
            it.actionId == ActionRequestId("old-request") })
        runtime.stop()
    }

    @Test fun `clock failure after same key revision advance reports stale dispatch`() = runTest {
        val gate = MonotonicConversationGate().apply { advanceSnapshot(base); advanceAnalysis(r1) }
        val effects = Effects().apply { hold = CompletableDeferred() }
        var fault = false
        val runtime = PetRuntime(this, gate, Memory(), effects, noPlan,
            PetActionPolicy(ZoneId.of("Asia/Shanghai")), PetClock {
                if (fault) throw IllegalStateException("clock") else now
            }, PetIdGenerator { "id" }, PetRandom { 0.5f })
        val receipts = mutableListOf<ExecutionReceipt>()
        backgroundScope.launch { runtime.receipts.collect { receipts += it } }
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("old-revision"),
            PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
        runCurrent()
        gate.advanceAnalysis(r2)
        gate.advanceAnalysis(r1)
        fault = true
        effects.hold!!.complete(Unit)
        runCurrent()
        assertTrue(receipts.any { it is ExecutionReceipt.Failed &&
            it.actionId == ActionRequestId("old-revision") && it.reason == ReceiptFailureReason.STALE_CONTEXT })
        runtime.stop()
    }

    @Test fun `failed success receipt batch is durably retried without redispatch`() = runTest {
        val gate = MonotonicConversationGate().apply { advanceSnapshot(base); advanceAnalysis(r1) }
        val memory = Memory()
        val effects = Effects()
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        memory.scripted.add(PersistResult.COMMITTED)
        memory.scripted.add(PersistResult.FAILED)
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("bubble"),
            PetAction.ShowPetBubble("transient text")), r1)))
        runCurrent()
        assertEquals(1, effects.calls.size)
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        assertTrue(memory.durableReceipts.any { it.actionId == ActionRequestId("bubble") &&
            it.result == SafeReceiptResult.SUCCEEDED })
        assertFalse(memory.saved!!.pendingReservations.containsKey(ActionRequestId("bubble")))
        runtime.stop()
    }

    @Test fun `failed safe event batch is durably retried`() = runTest {
        val memory = Memory()
        val runtime = runtime(this, MonotonicConversationGate(), memory, Effects())
        runtime.start()
        memory.scripted.add(PersistResult.FAILED)
        runtime.submit(PetEvent.ModeChanged(EventId("retry-event"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        assertTrue(memory.durableEvents.any { it.eventId == EventId("retry-event") })
        runtime.stop()
    }

    @Test fun `failed cleanup waits for another writer completion and keeps versions monotonic`() = runTest {
        val memory = Memory().apply {
            scripted.add(PersistResult.FAILED)
            scripted.add(PersistResult.FAILED)
        }
        val runtime = runtime(this, MonotonicConversationGate(), memory, Effects())
        runtime.start()
        runtime.submit(PetEvent.ModeChanged(EventId("retry-later"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertEquals(2, memory.batches.size)
        assertEquals(listOf(1L, 2L), memory.batches.map { it.version })
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        runtime.submit(PetEvent.ModeChanged(EventId("trigger-retry"), now, PresenceMode.ACTIVE))
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L, 4L), memory.batches.map { it.version })
        assertTrue(memory.durableEvents.any { it.eventId == EventId("retry-later") })
        assertEquals(RuntimeHealth.STORAGE_DEGRADED, runtime.health.value)
        runtime.stop()
    }

    @Test fun `full pending set persists backpressure terminal receipt`() = runTest {
        val gate = MonotonicConversationGate().apply { advanceSnapshot(base); advanceAnalysis(r1) }
        val memory = Memory()
        val effects = Effects().apply { hold = CompletableDeferred() }
        val runtime = runtime(this, gate, memory, effects)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("start"), now, r1))
        runCurrent()
        (1..64).forEach { index ->
            runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("held-$index"),
                PetAction.PlayAnimation(PetAnimation.IDLE)), r1)))
            runCurrent()
        }
        assertEquals(SubmitResult.Backpressure, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("overflow"), PetAction.PlayAnimation(PetAnimation.IDLE)), r1))))
        runCurrent()
        assertTrue(memory.durableReceipts.any { it.actionId == ActionRequestId("overflow") &&
            it.failureReason == ReceiptFailureReason.BACKPRESSURE })
        runtime.stop()
    }
}
