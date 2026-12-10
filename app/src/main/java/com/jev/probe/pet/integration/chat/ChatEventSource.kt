package com.jev.probe.pet.integration.chat

import com.jev.probe.capture.pipeline.*
import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.*
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

fun interface PetEventSink {
    suspend fun emit(event: PetEvent): SubmitResult
}

fun interface AnalysisCompletionSink {
    fun onAccepted(event: PetEvent.AnalysisCompleted, gate: GateSnapshot)
}

/** Synchronously advances identity, then serializes observer updates through one bounded consumer. */
class ChatEventSource(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    private val gate: ActiveConversationGate,
    private val sink: PetEventSink,
    private val completion: AnalysisCompletionSink,
    private val privacy: BehaviorPrivacyAuthorization,
    private val mapper: ChatAnalysisPetMapper,
    private val now: () -> Instant,
    private val ids: PetIdGenerator,
    capacity: Int = 32,
    private val onOverflow: (GateSnapshot) -> Unit = {},
    private val onContextChanged: (GateSnapshot) -> Unit = {}
) : ChatPipelineObserver, AutoCloseable {
    private sealed interface Queued {
        val key: RuntimeContextKey
        val revision: Long

        data class Snapshot(
            val envelope: ChatSnapshotEnvelope,
            override val key: RuntimeContextKey,
            override val revision: Long
        ) : Queued

        data class Update(
            val update: AnalysisUpdate,
            override val key: RuntimeContextKey,
            override val revision: Long
        ) : Queued
    }

    private data class Accumulator(
        val key: RuntimeContextKey,
        val revision: Long,
        val analysis: com.jev.probe.core.Analysis? = null,
        val replies: List<com.jev.probe.core.RankedReply>? = null
    )

    private val queue = Channel<Queued>(capacity.coerceAtLeast(1))
    private val worker: Job = scope.launch(dispatcher) { consume() }
    @Volatile private var closed = false
    @Volatile private var overflowedRevision: Long? = null
    private var accumulator: Accumulator? = null

    override fun onSnapshot(envelope: ChatSnapshotEnvelope) {
        if (closed) return
        val key = snapshotKey(envelope)
        val advanced = gate.advanceSnapshot(key)
        onContextChanged(advanced)
        val active = advanced.current ?: return
        if (active.copy(requestId = null) != key) return
        offer(Queued.Snapshot(envelope, key, advanced.revision))
    }

    override fun onAnalysis(update: AnalysisUpdate) {
        if (closed) return
        val key = try { analysisKey(update.request) } catch (_: IllegalArgumentException) { return }
        val snapshot = if (update is AnalysisUpdate.Started) gate.advanceAnalysis(key) else gate.snapshot()
        if (update is AnalysisUpdate.Started) onContextChanged(snapshot)
        if (snapshot.current != key) return
        offer(Queued.Update(update, key, snapshot.revision))
    }

    override fun onNavigationInvalidated(windowEpoch: Long) {
        if (closed) return
        // Flow reports the boundary after epoch++; only epochs before it are stale.
        val previousEpoch = if (windowEpoch == Long.MIN_VALUE) Long.MIN_VALUE else windowEpoch - 1
        onContextChanged(gate.invalidate(previousEpoch))
        overflowedRevision = null
    }

    fun close(windowEpoch: Long) {
        if (closed) return
        closed = true
        onContextChanged(gate.invalidate(windowEpoch))
        queue.close()
        worker.cancel()
    }

    override fun close() = close(gate.snapshot().current?.windowEpoch ?: 0L)

    private fun offer(item: Queued) {
        if (closed || overflowedRevision == item.revision) return
        if (!queue.trySend(item).isSuccess) {
            overflowedRevision = item.revision
            onOverflow(GateSnapshot(item.revision, item.key))
        }
    }

    private suspend fun consume() {
        for (item in queue) {
            if (!isCurrent(item) || overflowedRevision == item.revision) {
                if (accumulator?.revision == item.revision) accumulator = null
                continue
            }
            if (!isAuthorized(item)) continue
            when (item) {
                is Queued.Snapshot -> emitSnapshot(item)
                is Queued.Update -> consumeUpdate(item)
            }
        }
    }

    private fun isCurrent(item: Queued): Boolean = if (item.key.requestId == null) {
        !closed && gate.snapshot().current?.copy(requestId = null) == item.key
    } else {
        isCurrent(item.key, item.revision)
    }

    private suspend fun emitSnapshot(item: Queued.Snapshot) {
        val event = PetEvent.ChatObserved(
            EventId(ids.next()),
            now(),
            item.key,
            item.envelope.snapshot.latestFrom == "me"
        )
        sink.emit(event)
    }

    private suspend fun consumeUpdate(item: Queued.Update) {
        when (val update = item.update) {
            is AnalysisUpdate.Started -> {
                val result = sink.emit(PetEvent.AnalysisStarted(EventId(ids.next()), now(), item.key))
                if (result == SubmitResult.Accepted && isCurrent(item.key, item.revision))
                    accumulator = Accumulator(item.key, item.revision)
            }
            is AnalysisUpdate.ContextReady -> Unit
            is AnalysisUpdate.JudgmentReady -> updateAccumulator(item) { copy(analysis = update.analysis) }
            is AnalysisUpdate.RepliesReady -> updateAccumulator(item) { copy(replies = update.replies) }
            is AnalysisUpdate.Failed -> finishFailed(item, failureReason(update.failure), update.failure.retryable)
            is AnalysisUpdate.Finished -> finish(item)
        }
    }

    private inline fun updateAccumulator(item: Queued.Update, transform: Accumulator.() -> Accumulator) {
        val current = accumulator ?: return
        if (current.key == item.key && current.revision == item.revision) accumulator = current.transform()
    }

    private suspend fun finish(item: Queued.Update) {
        val current = matching(item) ?: return
        val analysis = current.analysis
        val replies = current.replies
        if (analysis == null || replies == null) {
            finishFailed(item, AnalysisFailureReason.MODEL, retryable = true)
            return
        }
        accumulator = null
        val mapped = mapper.map(analysis, replies)
        val event = PetEvent.AnalysisCompleted(
            EventId(ids.next()), now(), item.key, mapped.scene, mapped.candidates
        )
        val admitted = GateSnapshot(item.revision, item.key)
        val result = sink.emit(event)
        if (result == SubmitResult.Accepted && gate.snapshot() == admitted && isAuthorized(item))
            completion.onAccepted(event, admitted)
    }

    private suspend fun finishFailed(item: Queued.Update, reason: AnalysisFailureReason, retryable: Boolean) {
        if (matching(item) == null) return
        accumulator = null
        sink.emit(PetEvent.AnalysisFailed(EventId(ids.next()), now(), item.key, reason, retryable))
    }

    private fun matching(item: Queued.Update): Accumulator? = accumulator?.takeIf {
        it.key == item.key && it.revision == item.revision && isCurrent(item.key, item.revision)
    }

    private fun isCurrent(key: RuntimeContextKey, revision: Long): Boolean =
        !closed && gate.snapshot() == GateSnapshot(revision, key)

    private fun isAuthorized(item: Queued): Boolean {
        if (privacy.mayUseCurrentScene()) return true
        accumulator = null
        if (item.key.requestId == null) return false
        val before = gate.snapshot()
        val revoked = gate.revokeAnalysis(item.key)
        if (revoked != before) {
            overflowedRevision = null
            onContextChanged(revoked)
        }
        return false
    }

    private fun failureReason(failure: AnalysisFailure): AnalysisFailureReason {
        val type = failure.failureReason.uppercase()
        return when {
            "TIMEOUT" in type -> AnalysisFailureReason.TIMEOUT
            "CANCEL" in type -> AnalysisFailureReason.CANCELLED
            "MODEL" in type || "JSON" in type || "PARSE" in type -> AnalysisFailureReason.MODEL
            "SOCKET" in type || "NETWORK" in type || "HTTP" in type || "IOEXCEPTION" in type ->
                AnalysisFailureReason.NETWORK
            else -> AnalysisFailureReason.UNKNOWN
        }
    }
}
