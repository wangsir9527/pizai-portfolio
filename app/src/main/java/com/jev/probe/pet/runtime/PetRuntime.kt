package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RuntimeHealth { STARTING, READY, STORAGE_DEGRADED, CLOSED }
enum class SubmitResult { Accepted, Duplicate, StaleContext, StorageDegraded, Closed, Backpressure,
    DependencyFailed }

/**
 * The actor performs only synchronous decisions. A single effect worker and a single IO writer
 * run independently and report completions back as commands, so slow I/O cannot freeze state.
 */
class PetRuntime(
    parentScope: CoroutineScope,
    private val gate: ActiveConversationGate,
    private val repository: PetMemoryRepository,
    private val dispatcher: PetActionDispatcher,
    private val planner: PetActionPlanner,
    private val policy: PetActionPolicy,
    private val clock: PetClock,
    private val ids: PetIdGenerator,
    private val random: PetRandom,
    private val granted: Set<PetPermission> = emptySet(),
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
) {
    private val lifecycle = Mutex()
    private val rootJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + rootJob)
    private val commands = Channel<Command>(64)
    private val effectQueue = Channel<PendingAction>(64)
    private val ioQueue = Channel<SafeCommitBatch>(64)
    private var initialization: Deferred<Unit>? = null
    private var actorJob: Job? = null
    private var effectJob: Job? = null
    private var ioJob: Job? = null
    private var shutdown: CompletableDeferred<Unit>? = null
    @Volatile private var accepting = false
    @Volatile private var closed = false
    @Volatile private var policyRevision = 0L
    private val mutableState = MutableStateFlow(PetState())
    val state: StateFlow<PetState> = mutableState
    private val mutableHealth = MutableStateFlow(RuntimeHealth.STARTING)
    val health: StateFlow<RuntimeHealth> = mutableHealth
    private val mutableReceipts = MutableSharedFlow<ExecutionReceipt>(extraBufferCapacity = 64)
    val receipts: SharedFlow<ExecutionReceipt> = mutableReceipts

    private var version = 0L
    private val recentEvents = LinkedHashSet<EventId>()
    private val recentActions = LinkedHashSet<ActionRequestId>()
    private val reservations = LinkedHashMap<ActionRequestId, ProactiveReservation>()
    private val pending = LinkedHashMap<ActionRequestId, PendingAction>()
    private val cleanupEvents = LinkedHashMap<EventId, SafeEventRecord>()
    private val cleanupReceipts = LinkedHashMap<ActionRequestId, SafeReceiptRecord>()
    private var cleanupRequired = false
    private var cleanupVersion: Long? = null
    private var cleanupSentEventIds: Set<EventId> = emptySet()
    private var cleanupSentIds: Set<ActionRequestId> = emptySet()

    suspend fun start() {
        val shared = lifecycle.withLock {
            if (closed || !scope.isActive) {
                closed = true
                setHealth(RuntimeHealth.CLOSED)
                null
            } else initialization ?: scope.async { initialize() }.also { initialization = it }
        }
        shared?.await()
    }

    private suspend fun initialize() {
        try {
            val (restored, loadFailed) = try { repository.load()?.normalized() to false }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null to true }
            lifecycle.withLock {
                if (closed) return@withLock
                if (loadFailed) setHealth(RuntimeHealth.STORAGE_DEGRADED)
                restored?.let { snapshot ->
                    val at = clock.now()
                    mutableState.value = policy.refreshDailyBudget(snapshot.state, at)
                    version = snapshot.version
                    recentEvents.addAll(snapshot.recentEventIds)
                    recentActions.addAll(snapshot.recentActionIds)
                    reservations.putAll(snapshot.pendingReservations.filterValues {
                        !it.day.isBefore(at.atZone(zone).toLocalDate())
                    })
                }
                scope.coroutineContext.ensureActive()
                // Enter actorLoop before any READY publication; a cancelled job that never ran
                // cannot be mistaken for a live command consumer.
                actorJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { actorLoop() }
                effectJob = scope.launch { effectLoop() }
                ioJob = scope.launch { ioLoop() }
                scope.coroutineContext.ensureActive()
                if (mutableHealth.value == RuntimeHealth.STARTING) setHealth(RuntimeHealth.READY)
                accepting = true
            }
        } finally {
            if (actorJob == null) {
                accepting = false
                closed = true
                setHealth(RuntimeHealth.CLOSED)
            }
        }
    }

    suspend fun submit(event: PetEvent): SubmitResult = enqueue { done ->
        Command.Event(event, gate.snapshot(), done)
    }

    suspend fun submit(proposals: List<ActionProposal>): SubmitResult = enqueue { done ->
        Command.Proposals(proposals, gate.snapshot(), done)
    }

    private suspend fun enqueue(build: (CompletableDeferred<SubmitResult>) -> Command): SubmitResult {
        if (!accepting || closed) return SubmitResult.Closed
        val done = CompletableDeferred<SubmitResult>()
        val command = build(done)
        currentCoroutineContext().ensureActive() // Cancellation before admission must not enqueue work.
        try {
            commands.send(command)
            return done.await()
        } catch (_: kotlinx.coroutines.channels.ClosedSendChannelException) {
            return SubmitResult.Closed
        }
    }

    suspend fun stop() {
        val done = lifecycle.withLock {
            shutdown?.let { return@withLock it }
            val completion = CompletableDeferred<Unit>()
            shutdown = completion
            // The root job, not any stop caller, owns shutdown completion. Its completion
            // includes initialization, actor, effect and IO children (including cleanup).
            rootJob.invokeOnCompletion { completion.complete(Unit) }
            closed = true
            accepting = false
            commands.close()
            effectQueue.close()
            ioQueue.close()
            scope.cancel()
            if (actorJob == null) closeActor()
            completion
        }
        done.await()
    }

    private sealed interface Command {
        data class Event(val event: PetEvent, val admitted: GateSnapshot,
            val done: CompletableDeferred<SubmitResult>) : Command
        data class Proposals(val proposals: List<ActionProposal>, val admitted: GateSnapshot,
            val done: CompletableDeferred<SubmitResult>) : Command
        data class EffectReady(val id: ActionRequestId,
            val done: CompletableDeferred<ApprovedDispatch?>) : Command
        data class DispatchFinished(val id: ActionRequestId, val receipt: ExecutionReceipt,
            val done: CompletableDeferred<Unit>) : Command
        data class PersistFinished(val batch: SafeCommitBatch, val result: PersistResult) : Command
        data class Close(val done: CompletableDeferred<Unit>) : Command
    }

    private enum class ActionStage { AWAITING_PERSIST, QUEUED, EXECUTING }

    private data class PendingAction(
        val request: ActionRequest,
        val expected: RuntimeContextKey?,
        val admitted: GateSnapshot,
        val origin: TrustedOrigin,
        val allowed: PolicyDecision.Allowed,
        val reservationVersion: Long? = null,
        val stage: ActionStage = ActionStage.AWAITING_PERSIST
    )

    private sealed interface PersistEnqueue {
        data class Queued(val version: Long) : PersistEnqueue
        data object Rejected : PersistEnqueue
    }

    private inner class RuntimeApprovedDispatch(private val item: PendingAction,
        private val authorizedRevision: Long) : ApprovedDispatch {
        override val request = item.request
        override val expected = item.expected
        override val gateRevision = item.admitted.revision
        override fun isStillCurrent(): Boolean = !closed && policyRevision == authorizedRevision &&
            (item.origin == TrustedOrigin.USER_INITIATED || mutableHealth.value == RuntimeHealth.READY) &&
            isCurrent(item)
    }

    private suspend fun actorLoop() {
        try {
            for (command in commands) {
                try {
                    when (command) {
                        is Command.Event -> command.done.complete(processEvent(command.event, command.admitted))
                        is Command.Proposals -> command.done.complete(processProposals(command.proposals, command.admitted))
                        is Command.EffectReady -> processEffectReady(command)
                        is Command.DispatchFinished -> {
                            processDispatchFinished(command)
                            command.done.complete(Unit) // Next effect waits for this state/cooldown commit.
                        }
                        is Command.PersistFinished -> processPersistFinished(command)
                        is Command.Close -> {
                            command.done.complete(Unit)
                            return
                        }
                    }
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive || closed) throw cancelled
                    failCommand(command)
                } catch (_: Exception) {
                    failCommand(command)
                } finally {
                    // A command already taken from the channel is not covered by closeActor's drain.
                    settleCommand(command)
                }
            }
        } finally {
            closeActor()
            effectJob?.cancel()
            ioJob?.cancel()
        }
    }

    private fun failCommand(command: Command) {
        when (command) {
            is Command.Event -> command.done.complete(SubmitResult.DependencyFailed)
            is Command.Proposals -> command.done.complete(SubmitResult.DependencyFailed)
            is Command.EffectReady -> {
                pending[command.id]?.let { finishDenied(it, ReceiptFailureReason.DISPATCH_ERROR) }
                command.done.complete(null)
            }
            is Command.DispatchFinished -> {
                finishDispatchFault(command)
                command.done.complete(Unit)
            }
            is Command.PersistFinished -> enterStorageDegraded()
            is Command.Close -> command.done.complete(Unit)
        }
    }

    private fun settleCommand(command: Command) {
        when (command) {
            is Command.Event -> command.done.complete(SubmitResult.Closed)
            is Command.Proposals -> command.done.complete(SubmitResult.Closed)
            is Command.EffectReady -> command.done.complete(null)
            is Command.DispatchFinished -> command.done.complete(Unit)
            is Command.Close -> command.done.complete(Unit)
            is Command.PersistFinished -> Unit
        }
    }

    private fun closeActor() {
        accepting = false
        closed = true
        commands.close()
        // All admitted command waiters terminate, even after an unexpected actor exit.
        while (true) {
            when (val leftover = commands.tryReceive().getOrNull() ?: break) {
                is Command.Event -> leftover.done.complete(SubmitResult.Closed)
                is Command.Proposals -> leftover.done.complete(SubmitResult.Closed)
                is Command.EffectReady -> leftover.done.complete(null)
                is Command.DispatchFinished -> leftover.done.complete(Unit)
                is Command.Close -> leftover.done.complete(Unit)
                is Command.PersistFinished -> Unit
            }
        }
        pending.values.forEach {
            publish(ExecutionReceipt.Failed(it.request.id, it.request.action.type, ReceiptFailureReason.CANCELLED))
        }
        pending.clear()
        setHealth(RuntimeHealth.CLOSED)
    }

    private fun processEvent(event: PetEvent, admitted: GateSnapshot): SubmitResult {
        if (event.eventId in recentEvents) return SubmitResult.Duplicate
        if (!currentEvent(event, admitted)) return SubmitResult.StaleContext
        val at = clock.now()
        // All fallible reducer/planner/policy work precedes the event ID and state mutation.
        val nextState = policy.refreshDailyBudget(PetReducer.reduce(mutableState.value, event), at)
        val planned = planner.plan(event, nextState, ids, random)
        val plannedIds = planned.map { it.id }
        if (plannedIds.size != plannedIds.distinct().size || plannedIds.any {
                it in recentActions || it in pending || it in reservations
            }) return SubmitResult.DependencyFailed
        val origin = if (event is PetEvent.PetTapped) TrustedOrigin.USER_INITIATED else TrustedOrigin.LOCAL_PROACTIVE
        val previewReservations = reservations.toMutableMap()
        val prepared = planned.map { request ->
            val decision = policy.evaluate(request.action, origin, nextState, at, granted, previewReservations)
            if (decision is PolicyDecision.Allowed && decision.budgetCost > 0) {
                val day = nextState.proactiveBudgetDay ?: at.atZone(zone).toLocalDate()
                previewReservations[request.id] = ProactiveReservation(day, request.action.type,
                    decision.budgetCost)
            }
            request to decision
        }
        val safeEvent = SafeEventRecord.from(event)
        if (event.source != null && gate.snapshot() != admitted ||
            event.source == null && !sameLocalScene(admitted, gate.snapshot())) return SubmitResult.StaleContext
        remember(recentEvents, event.eventId)
        setState(nextState)
        persist(listOf(safeEvent))
        prepared.forEach { (request, decision) ->
            // Fresh local controls need no chat snapshot, but old scene actions must expire.
            val result = try { offerAction(request, event.source, admitted, origin, at, decision) }
                catch (cancelled: CancellationException) {
                    if (!scope.isActive || closed) throw cancelled
                    failLocalAction(request, ReceiptFailureReason.DISPATCH_ERROR)
                    SubmitResult.DependencyFailed
                }
                catch (_: Exception) {
                    failLocalAction(request, ReceiptFailureReason.DISPATCH_ERROR)
                    SubmitResult.DependencyFailed
                }
            if ((result == SubmitResult.StaleContext || result == SubmitResult.StorageDegraded) &&
                request.id !in recentActions)
                failLocalAction(request, if (result == SubmitResult.StaleContext)
                    ReceiptFailureReason.STALE_CONTEXT else ReceiptFailureReason.STORAGE_DEGRADED)
        }
        return SubmitResult.Accepted
    }

    private fun failLocalAction(request: ActionRequest, reason: ReceiptFailureReason) {
        pending.remove(request.id)
        reservations.remove(request.id)
        remember(recentActions, request.id)
        val receipt = ExecutionReceipt.Failed(request.id, request.action.type, reason)
        publish(receipt)
        persist(receipts = listOf(SafeReceiptRecord.from(receipt)))
    }

    private fun currentEvent(event: PetEvent, admitted: GateSnapshot): Boolean {
        val source = event.source ?: return sameLocalScene(admitted, gate.snapshot())
        if (gate.snapshot() != admitted) return false
        val active = admitted.current ?: return false
        if (event is PetEvent.ChatObserved) {
            return active.copy(requestId = null) == source
        }
        if (active != source) return false
        if (event is PetEvent.AnalysisCompleted || event is PetEvent.AnalysisFailed)
            return mutableState.value.context.source == source
        return true
    }

    private fun processProposals(proposals: List<ActionProposal>, admitted: GateSnapshot): SubmitResult {
        if (proposals.isEmpty()) return SubmitResult.Accepted
        val at = clock.now()
        var result = SubmitResult.Duplicate
        for (proposal in proposals) {
            val next = when {
                proposal.request.id in recentActions || proposal.request.id in pending ||
                    proposal.request.id in reservations -> SubmitResult.Duplicate
                proposal.request.action is PetAction.ShowReplyCandidates &&
                    proposal.request.action.source != proposal.expected -> SubmitResult.StaleContext
                gate.snapshot() != admitted || admitted.current != proposal.expected ||
                    mutableState.value.context.source != proposal.expected -> SubmitResult.StaleContext
                mutableHealth.value == RuntimeHealth.STORAGE_DEGRADED -> SubmitResult.StorageDegraded
                else -> offerAction(proposal.request, proposal.expected, admitted,
                    TrustedOrigin.MODEL_PROACTIVE, at)
            }
            if (next != SubmitResult.Duplicate) result = next
        }
        return result
    }

    private fun offerAction(request: ActionRequest, expected: RuntimeContextKey?, admitted: GateSnapshot,
        origin: TrustedOrigin, at: Instant, precomputed: PolicyDecision? = null): SubmitResult {
        if (request.id in recentActions || request.id in pending || request.id in reservations)
            return SubmitResult.Duplicate
        if (request.action is PetAction.ShowReplyCandidates && request.action.source != expected)
            return SubmitResult.StaleContext
        if (expected != null && (admitted.current != expected || gate.snapshot() != admitted))
            return SubmitResult.StaleContext
        if (expected == null && !sameLocalScene(admitted, gate.snapshot())) return SubmitResult.StaleContext
        if (mutableHealth.value == RuntimeHealth.STORAGE_DEGRADED && origin != TrustedOrigin.USER_INITIATED)
            return SubmitResult.StorageDegraded
        setState(policy.refreshDailyBudget(mutableState.value, at))
        val decision = precomputed ?: policy.evaluate(request.action, origin, mutableState.value,
            at, granted, reservations)
        remember(recentActions, request.id)
        if (decision is PolicyDecision.Denied) {
            publish(ExecutionReceipt.Failed(request.id, request.action.type, decision.reason))
            persist(receipts = listOf(SafeReceiptRecord.from(
                ExecutionReceipt.Failed(request.id, request.action.type, decision.reason))))
            return SubmitResult.Accepted
        }
        decision as PolicyDecision.Allowed
        if (pending.size >= 64) {
            val receipt = ExecutionReceipt.Failed(request.id, request.action.type,
                ReceiptFailureReason.BACKPRESSURE)
            publish(receipt)
            persist(receipts = listOf(SafeReceiptRecord.from(receipt)))
            return SubmitResult.Backpressure
        }
        var item = PendingAction(request, expected, admitted, origin, decision)
        if (decision.budgetCost > 0) {
            val budgetDay = mutableState.value.proactiveBudgetDay ?: at.atZone(zone).toLocalDate()
            reservations[request.id] = ProactiveReservation(budgetDay,
                request.action.type, decision.budgetCost)
            when (val saved = persist()) {
                is PersistEnqueue.Queued -> item = item.copy(reservationVersion = saved.version)
                PersistEnqueue.Rejected -> {
                    reservations.remove(request.id)
                    return failRejectedPersist(request)
                }
            }
        } else {
            if (persist() == PersistEnqueue.Rejected) return failRejectedPersist(request)
        }
        pending[request.id] = item
        if (item.reservationVersion == null) queueEffect(item)
        return SubmitResult.Accepted
    }

    private fun failRejectedPersist(request: ActionRequest): SubmitResult {
        val receipt = ExecutionReceipt.Failed(request.id, request.action.type,
            ReceiptFailureReason.STORAGE_DEGRADED)
        publish(receipt)
        rememberCleanup(SafeReceiptRecord.from(receipt))
        return SubmitResult.StorageDegraded
    }

    private fun processPersistFinished(command: Command.PersistFinished) {
        val cleanupAck = command.batch.version == cleanupVersion
        if (cleanupAck) {
            cleanupVersion = null
            if (command.result == PersistResult.COMMITTED) {
                cleanupSentEventIds.forEach(cleanupEvents::remove)
                cleanupSentIds.forEach(cleanupReceipts::remove)
            } else cleanupRequired = true
            cleanupSentEventIds = emptySet()
            cleanupSentIds = emptySet()
            if (command.result == PersistResult.COMMITTED) {
                flushCleanup()
                return
            }
        }
        if (command.result != PersistResult.COMMITTED) {
            command.batch.events.forEach(::rememberCleanup)
            command.batch.receipts.forEach(::rememberCleanup)
            enterStorageDegraded(flush = false)
            // A failed cleanup batch must not retry itself forever. A later distinct writer
            // completion can provide the next bounded retry opportunity.
            if (!cleanupAck) flushCleanup()
            return
        }
        val at = clock.now()
        setState(policy.refreshDailyBudget(mutableState.value, at))
        pending.values.filter { it.reservationVersion == command.batch.version }.forEach { item ->
            if (mutableHealth.value != RuntimeHealth.READY) {
                finishDenied(item, ReceiptFailureReason.STORAGE_DEGRADED)
            } else if (expiredReservation(item)) {
                finishDenied(item, ReceiptFailureReason.STALE_CONTEXT)
            } else if (isCurrent(item)) {
                val refreshed = policy.evaluate(item.request.action, item.origin, mutableState.value,
                    at, granted, reservations - item.request.id)
                if (refreshed is PolicyDecision.Allowed) queueEffect(item)
                else finishDenied(item, (refreshed as PolicyDecision.Denied).reason)
            } else finishDenied(item, ReceiptFailureReason.STALE_CONTEXT)
        }
        flushCleanup()
    }

    private fun queueEffect(item: PendingAction) {
        if (mutableHealth.value != RuntimeHealth.READY && item.origin != TrustedOrigin.USER_INITIATED) {
            finishDenied(item, ReceiptFailureReason.STORAGE_DEGRADED)
            return
        }
        val queued = item.copy(stage = ActionStage.QUEUED)
        pending[item.request.id] = queued
        if (!effectQueue.trySend(queued).isSuccess)
            finishDenied(item, ReceiptFailureReason.BACKPRESSURE)
    }

    private fun processEffectReady(command: Command.EffectReady) {
        val item = pending[command.id]
        if (item == null || item.stage != ActionStage.QUEUED) {
            command.done.complete(null)
            return
        }
        if (mutableHealth.value != RuntimeHealth.READY && item.origin != TrustedOrigin.USER_INITIATED) {
            finishDenied(item, ReceiptFailureReason.STORAGE_DEGRADED)
            command.done.complete(null)
            return
        }
        val at = clock.now()
        setState(policy.refreshDailyBudget(mutableState.value, at))
        if (expiredReservation(item)) {
            finishDenied(item, ReceiptFailureReason.STALE_CONTEXT)
            command.done.complete(null)
            return
        }
        if (!isCurrent(item)) {
            finishDenied(item, ReceiptFailureReason.STALE_CONTEXT)
            command.done.complete(null)
            return
        }
        val decision = policy.evaluate(item.request.action, item.origin, mutableState.value,
            at, granted, reservations - item.request.id)
        if (decision !is PolicyDecision.Allowed) {
            finishDenied(item, (decision as PolicyDecision.Denied).reason)
            command.done.complete(null)
            return
        }
        val active = item.copy(allowed = decision, stage = ActionStage.EXECUTING)
        pending[item.request.id] = active
        command.done.complete(RuntimeApprovedDispatch(active, policyRevision))
    }

    private fun enterStorageDegraded(flush: Boolean = true) {
        setHealth(RuntimeHealth.STORAGE_DEGRADED)
        cleanupRequired = true
        // An ack queued before the failure cannot confer authority after storage became unsafe.
        pending.values.filter { it.origin != TrustedOrigin.USER_INITIATED &&
            it.stage != ActionStage.EXECUTING }.toList().forEach { item ->
            finishDenied(item, ReceiptFailureReason.STORAGE_DEGRADED, persistNow = false)
        }
        if (flush) flushCleanup()
    }

    private fun processDispatchFinished(command: Command.DispatchFinished) {
        val item = pending[command.id] ?: return
        val outcome = validatedOutcome(item, command.receipt)
        val (nextState, safeReceipt) = try {
            val at = clock.now()
            val refreshed = policy.refreshDailyBudget(mutableState.value, at)
            val reservation = reservations[item.request.id]
            val next = if (outcome is ExecutionReceipt.Succeeded &&
                item.request.action !is PetAction.RequestConfirmation)
                policy.commitSucceeded(refreshed,
                    if (reservation != null && reservation.day != refreshed.proactiveBudgetDay)
                        item.allowed.copy(budgetCost = 0) else item.allowed, at)
                else refreshed
            next to SafeReceiptRecord.from(outcome)
        } catch (cancelled: CancellationException) {
            if (!scope.isActive || closed) throw cancelled
            finishDispatchFault(item, outcome)
            return
        } catch (_: Exception) {
            finishDispatchFault(item, outcome)
            return
        }
        pending.remove(command.id)
        reservations.remove(item.request.id)
        setState(nextState)
        publish(outcome)
        persist(receipts = listOf(safeReceipt))
    }

    private fun validatedOutcome(item: PendingAction, receipt: ExecutionReceipt): ExecutionReceipt = when {
            !isCurrent(item) -> ExecutionReceipt.Failed(item.request.id, item.request.action.type,
                ReceiptFailureReason.STALE_CONTEXT)
            receipt.actionId != item.request.id || receipt.actionType != item.request.action.type ->
                ExecutionReceipt.Failed(item.request.id, item.request.action.type, ReceiptFailureReason.INVALID_EVIDENCE)
            receipt is ExecutionReceipt.Succeeded &&
                (receipt.evidence.isNotEmpty() || receipt.surface != expectedSurface(item.request.action) ||
                    receipt.count < 1) ->
                ExecutionReceipt.Failed(item.request.id, item.request.action.type, ReceiptFailureReason.INVALID_EVIDENCE)
            else -> receipt
        }

    private fun finishDispatchFault(command: Command.DispatchFinished) {
        val item = pending[command.id] ?: return
        val outcome = try { validatedOutcome(item, command.receipt) }
            catch (_: Exception) { ExecutionReceipt.Failed(item.request.id, item.request.action.type,
                ReceiptFailureReason.DISPATCH_ERROR) }
        finishDispatchFault(item, outcome)
    }

    private fun finishDispatchFault(item: PendingAction, outcome: ExecutionReceipt) {
        val safeReceipt = SafeReceiptRecord.from(outcome)
        pending.remove(item.request.id)
        // A valid success has already changed the UI. Keep its reservation when accounting fails.
        if (outcome !is ExecutionReceipt.Succeeded) reservations.remove(item.request.id)
        publish(outcome)
        persist(receipts = listOf(safeReceipt))
    }

    private fun finishDenied(item: PendingAction, reason: ReceiptFailureReason,
        persistNow: Boolean = true) {
        pending.remove(item.request.id)
        reservations.remove(item.request.id)
        val receipt = ExecutionReceipt.Failed(item.request.id, item.request.action.type, reason)
        publish(receipt)
        val safe = SafeReceiptRecord.from(receipt)
        if (persistNow) persist(receipts = listOf(safe)) else rememberCleanup(safe)
    }

    private fun expectedSurface(action: PetAction): ReceiptSurface = when (action) {
        is PetAction.PlayAnimation -> ReceiptSurface.PET
        is PetAction.ShowPetBubble, PetAction.HidePetBubble -> ReceiptSurface.BUBBLE
        is PetAction.SetOverlayPresence -> ReceiptSurface.OVERLAY
        is PetAction.OpenReplyPanel, is PetAction.ShowReplyCandidates -> ReceiptSurface.REPLY_PANEL
        is PetAction.RequestConfirmation -> ReceiptSurface.CONFIRMATION
    }

    private fun isCurrent(item: PendingAction): Boolean = if (item.expected == null)
        sameLocalScene(item.admitted, gate.snapshot())
        else gate.snapshot() == GateSnapshot(item.admitted.revision, item.expected)

    /** Local interaction tolerates new messages/analysis, not navigation into a different scene. */
    private fun sameLocalScene(admitted: GateSnapshot, latest: GateSnapshot): Boolean {
        val before = admitted.current ?: return latest == admitted
        val current = latest.current ?: return false
        return before.windowPackage == current.windowPackage && before.windowId == current.windowId &&
            before.windowEpoch == current.windowEpoch
    }

    private fun expiredReservation(item: PendingAction): Boolean =
        reservations[item.request.id]?.day?.isBefore(mutableState.value.proactiveBudgetDay) == true

    private fun persist(events: List<SafeEventRecord> = emptyList(),
        receipts: List<SafeReceiptRecord> = emptyList()): PersistEnqueue {
        val nextVersion = version + 1
        val batch = safeBatch(nextVersion, events, receipts)
        if (!ioQueue.trySend(batch).isSuccess) {
            events.forEach(::rememberCleanup)
            receipts.forEach(::rememberCleanup)
            enterStorageDegraded()
            return PersistEnqueue.Rejected
        }
        version = nextVersion
        return PersistEnqueue.Queued(nextVersion)
    }

    private fun safeBatch(nextVersion: Long, events: List<SafeEventRecord>,
        receipts: List<SafeReceiptRecord>) = SafeCommitBatch(nextVersion,
        RuntimeSnapshot(mutableState.value, nextVersion, recentEvents.toList(),
            recentActions.toList(), reservations.toMap()), events, receipts)

    private fun rememberCleanup(receipt: SafeReceiptRecord) {
        cleanupReceipts[receipt.actionId] = receipt
        if (cleanupReceipts.size > 256) cleanupReceipts.remove(cleanupReceipts.keys.first())
        cleanupRequired = true
    }

    private fun rememberCleanup(event: SafeEventRecord) {
        cleanupEvents[event.eventId] = event
        if (cleanupEvents.size > 256) cleanupEvents.remove(cleanupEvents.keys.first())
        cleanupRequired = true
    }

    private fun flushCleanup() {
        if (!cleanupRequired || cleanupVersion != null) return
        val nextVersion = version + 1
        val sentEventIds = cleanupEvents.keys.toSet()
        val sentIds = cleanupReceipts.keys.toSet()
        if (ioQueue.trySend(safeBatch(nextVersion, cleanupEvents.values.toList(),
                cleanupReceipts.values.toList())).isSuccess) {
            version = nextVersion
            cleanupVersion = nextVersion
            cleanupSentEventIds = sentEventIds
            cleanupSentIds = sentIds
            cleanupRequired = false
        }
    }

    private fun publish(receipt: ExecutionReceipt) { mutableReceipts.tryEmit(receipt) }

    private fun setState(next: PetState) {
        if (mutableState.value != next) {
            policyRevision++
            mutableState.value = next
        }
    }

    private fun setHealth(next: RuntimeHealth) {
        if (mutableHealth.value != next) {
            policyRevision++
            mutableHealth.value = next
        }
    }

    private fun <T> remember(set: LinkedHashSet<T>, item: T) {
        set.add(item)
        if (set.size > 256) set.remove(set.first())
    }

    private suspend fun effectLoop() {
        for (item in effectQueue) {
            val permission = CompletableDeferred<ApprovedDispatch?>()
            try { commands.send(Command.EffectReady(item.request.id, permission)) }
            catch (_: ClosedSendChannelException) { return }
            val approved = permission.await() ?: continue
            val receipt = try {
                if (!approved.isStillCurrent()) ExecutionReceipt.Failed(approved.request.id,
                    approved.request.action.type, ReceiptFailureReason.STALE_CONTEXT)
                else dispatcher.dispatch(approved)
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive || closed) throw cancelled
                ExecutionReceipt.Failed(approved.request.id, approved.request.action.type,
                    ReceiptFailureReason.CANCELLED)
            } catch (_: Exception) {
                ExecutionReceipt.Failed(approved.request.id, approved.request.action.type,
                    ReceiptFailureReason.DISPATCH_ERROR)
            }
            val processed = CompletableDeferred<Unit>()
            try { commands.send(Command.DispatchFinished(approved.request.id, receipt, processed)) }
            catch (_: ClosedSendChannelException) { return }
            processed.await()
        }
    }

    private suspend fun ioLoop() {
        for (batch in ioQueue) {
            val result = try { repository.commit(batch) }
                catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive || closed) throw cancelled
                    PersistResult.FAILED
                }
                catch (_: Exception) { PersistResult.FAILED }
            try { commands.send(Command.PersistFinished(batch, result)) }
            catch (_: ClosedSendChannelException) { return }
        }
    }
}
