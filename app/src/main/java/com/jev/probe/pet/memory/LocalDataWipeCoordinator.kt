package com.jev.probe.pet.memory

import com.jev.probe.capture.CaptureRuntimeFence
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.settings.ModelWipeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The only orchestrator allowed to cross the runtime, Room, and owned-file wipe boundaries. */
internal class LocalDataWipeCoordinator<S : Any> internal constructor(
    private val captureFence: CaptureRuntimeFence<S>,
    private val inspectPhase: suspend () -> String,
    private val withExclusiveWipe: suspend (suspend (KbCounts?) -> Unit) -> Unit,
    private val inspectStoragePhase: suspend () -> String,
    private val previewCounts: suspend (KbCounts?) -> LocalDataCounts,
    private val beginWipe: suspend (WipeIntent, KbCounts?) -> RoomWipeBeginResult,
    private val completeKnowledgeLayer: suspend (WipePhase) -> RoomWipeFinishResult,
    private val deleteLegacy: suspend () -> OwnedDataDeleteResult,
    private val deleteBackup: suspend () -> OwnedDataDeleteResult,
    private val deleteDatabaseValidation: suspend () -> OwnedDataDeleteResult,
    private val keepAliveStop: suspend () -> Unit,
    private val wipeModel: suspend () -> ModelWipeResult,
    private val completeSecretLayer: suspend () -> Boolean
) {
    internal constructor(
        captureFence: CaptureRuntimeFence<S>,
        router: MigratingKnowledgeRepository,
        storage: suspend () -> RoomWipeStorage,
        deleter: OwnedDataTreeDeleter,
        keepAliveStop: suspend () -> Unit,
        wipeModel: suspend () -> ModelWipeResult
    ) : this(
        captureFence = captureFence,
        inspectPhase = router::inspectWipePhase,
        withExclusiveWipe = { block -> router.withExclusiveWipe { counts -> block(counts) } },
        inspectStoragePhase = { storage().inspectPhaseRaw() },
        previewCounts = { counts -> storage().preview(counts) },
        beginWipe = { intent, counts -> storage().begin(intent, counts) },
        completeKnowledgeLayer = { phase -> storage().completeKnowledgeLayer(phase) },
        deleteLegacy = deleter::deleteLegacyRoot,
        deleteBackup = deleter::deleteBackupRoot,
        deleteDatabaseValidation = deleter::deleteDatabaseValidationRoot,
        keepAliveStop = keepAliveStop,
        wipeModel = wipeModel,
        completeSecretLayer = { storage().completeSecretLayer() }
    )

    private val requests = Mutex()

    suspend fun preview(): WipePreview = requests.withLock {
        val phase = try {
            inspectPhase()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (phase != WipePhase.NONE.stored) return@withLock WipePreview.PendingRecovery
        var result = UNKNOWN_COUNTS
        try {
            withExclusiveWipe { routed -> result = previewCounts(routed) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Unit
        }
        WipePreview.Ready(result)
    }

    suspend fun clearKnowledgeAndHistory(): WipeResult = requests.withLock {
        val raw = inspectOrStorageFailure() ?: return@withLock storageFailure(null)
        if (raw != WipePhase.NONE.stored) {
            val recovered = runExisting(raw)
            if (recovered !is WipeResult.Completed) return@withLock recovered
            val after = inspectOrStorageFailure() ?: return@withLock storageFailure(null)
            if (after != WipePhase.NONE.stored) return@withLock storageFailure(recovered.intent)
        }
        runKnown(WipeIntent.KNOWLEDGE_AND_HISTORY, persistent = false)
    }

    /** Runs the durable all-local-data state machine. */
    suspend fun clearAllLocalData(): WipeResult = requests.withLock {
        val raw = inspectOrStorageFailure() ?: return@withLock storageFailure(null)
        if (raw != WipePhase.NONE.stored) {
            val recovered = runExisting(raw)
            if (recovered !is WipeResult.Completed) return@withLock recovered
            val after = inspectOrStorageFailure() ?: return@withLock storageFailure(null)
            if (after != WipePhase.NONE.stored) return@withLock storageFailure(recovered.intent)
        }
        runKnown(WipeIntent.ALL_LOCAL_DATA, persistent = false)
    }

    suspend fun resumePending(): WipeResult = requests.withLock {
        val raw = inspectOrStorageFailure() ?: return@withLock storageFailure(null)
        if (raw == WipePhase.NONE.stored) WipeResult.NoPendingWipe else runExisting(raw)
    }

    private suspend fun runExisting(raw: String): WipeResult = when (WipePhaseCodec.decode(raw)) {
        WipePhase.KNOWLEDGE_PENDING -> runKnown(WipeIntent.KNOWLEDGE_AND_HISTORY, persistent = true)
        WipePhase.ALL_KNOWLEDGE_PENDING,
        WipePhase.SECRET_PENDING -> runKnown(WipeIntent.ALL_LOCAL_DATA, persistent = true)
        WipePhase.NONE -> WipeResult.NoPendingWipe
        null -> stopForUnknownPhase()
    }

    private suspend fun runKnown(intent: WipeIntent, persistent: Boolean): WipeResult {
        var pendingCommitted = persistent
        try {
            captureFence.stopForWipe()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                if (persistent) keepBlockedFor(intent) else captureFence.abortBeforePending()
            }
            throw cancelled
        } catch (_: Exception) {
            captureFence.keepBlocked()
            return WipeResult.Incomplete(intent, WipeFailure.RUNTIME_STOP_FAILED)
        }

        return try {
            val result = executeStorage(intent, persistent) { pendingCommitted = true }
            finishFence(result)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                val durablePending = pendingCommitted ||
                    runCatching { WipePhaseCodec.decode(inspectPhase()) }
                        .getOrNull()?.let { it != WipePhase.NONE } ?: true
                if (durablePending) recoverCommittedIntent(intent)
                else captureFence.abortBeforePending()
            }
            throw cancelled
        } catch (_: Exception) {
            if (pendingCommitted) {
                keepBlockedFor(intent)
            } else {
                withContext(NonCancellable) { captureFence.abortBeforePending() }
            }
            WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
        }
    }

    private suspend fun executeStorage(
        intent: WipeIntent,
        persistent: Boolean,
        onPendingCommitted: () -> Unit
    ): WipeResult {
        var result: WipeResult? = null
        withExclusiveWipe { routedCounts ->
            var phase = WipePhaseCodec.decode(inspectStoragePhase())
            var clearedCounts: LocalDataCounts? = null
            if (!persistent) {
                if (phase != WipePhase.NONE) {
                    result = WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
                    return@withExclusiveWipe
                }
                when (val started = beginWipe(intent, routedCounts)) {
                    is RoomWipeBeginResult.Started -> {
                        onPendingCommitted()
                        phase = intent.pendingPhase
                        clearedCounts = started.counts
                    }
                    is RoomWipeBeginResult.PhaseMismatch -> {
                        result = WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
                        return@withExclusiveWipe
                    }
                }
            } else {
                onPendingCommitted()
            }

            if (phase == WipePhase.ALL_KNOWLEDGE_PENDING || phase == WipePhase.SECRET_PENDING) {
                try {
                    keepAliveStop()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    result = WipeResult.Incomplete(intent, WipeFailure.RUNTIME_STOP_FAILED)
                    return@withExclusiveWipe
                }
            }

            if (phase == WipePhase.KNOWLEDGE_PENDING || phase == WipePhase.ALL_KNOWLEDGE_PENDING) {
                val knowledgePhase = checkNotNull(phase)
                if (deleteLegacy() != OwnedDataDeleteResult.DELETED) {
                    result = WipeResult.Incomplete(intent, WipeFailure.LEGACY_DELETE_FAILED)
                    return@withExclusiveWipe
                }
                if (deleteBackup() != OwnedDataDeleteResult.DELETED) {
                    result = WipeResult.Incomplete(intent, WipeFailure.BACKUP_DELETE_FAILED)
                    return@withExclusiveWipe
                }
                if (deleteDatabaseValidation() != OwnedDataDeleteResult.DELETED) {
                    result = WipeResult.Incomplete(
                        intent,
                        WipeFailure.DATABASE_VALIDATION_DELETE_FAILED
                    )
                    return@withExclusiveWipe
                }
                if (completeKnowledgeLayer(knowledgePhase) != RoomWipeFinishResult.COMPLETED) {
                    result = WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
                    return@withExclusiveWipe
                }
                phase = if (knowledgePhase == WipePhase.KNOWLEDGE_PENDING) {
                    WipePhase.NONE
                } else {
                    WipePhase.SECRET_PENDING
                }
            }

            when (phase) {
                WipePhase.SECRET_PENDING -> {
                    val failure = when (wipeModel()) {
                        ModelWipeResult.CLEARED -> null
                        ModelWipeResult.MODEL_SNAPSHOT_FAILED -> WipeFailure.MODEL_SNAPSHOT_FAILED
                        ModelWipeResult.SETTINGS_FAILED -> WipeFailure.SETTINGS_FAILED
                        ModelWipeResult.KEYSTORE_FAILED -> WipeFailure.KEYSTORE_FAILED
                    }
                    if (failure != null) {
                        result = WipeResult.Incomplete(intent, failure)
                        return@withExclusiveWipe
                    }
                    if (!completeSecretLayer()) {
                        result = WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
                        return@withExclusiveWipe
                    }
                    result = WipeResult.Completed(
                        WipeIntent.ALL_LOCAL_DATA,
                        clearedCounts,
                        CaptureRecovery.LEFT_STOPPED
                    )
                }
                WipePhase.NONE -> {
                    result = if (intent == WipeIntent.KNOWLEDGE_AND_HISTORY) {
                        WipeResult.Completed(intent, clearedCounts, CaptureRecovery.LEFT_STOPPED)
                    } else {
                        WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
                    }
                }
                WipePhase.KNOWLEDGE_PENDING, WipePhase.ALL_KNOWLEDGE_PENDING, null ->
                    result = WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
            }
        }
        return result ?: WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)
    }

    private suspend fun finishFence(result: WipeResult): WipeResult = when (result) {
        is WipeResult.Completed -> {
            if (result.intent == WipeIntent.KNOWLEDGE_AND_HISTORY) {
                result.copy(capture = captureFence.completeKnowledgeWipe())
            } else {
                captureFence.keepBlocked(modelCleared = true)
                result.copy(capture = CaptureRecovery.LEFT_STOPPED)
            }
        }
        is WipeResult.Incomplete -> {
            keepBlockedFor(result.intent)
            result
        }
        WipeResult.NoPendingWipe -> result
    }

    private suspend fun recoverCommittedIntent(fallbackIntent: WipeIntent) {
        val raw = runCatching { inspectPhase() }.getOrNull() ?: run {
            keepBlockedFor(fallbackIntent)
            return
        }
        val decoded = WipePhaseCodec.decode(raw)
        if (decoded == WipePhase.NONE) {
            if (fallbackIntent == WipeIntent.KNOWLEDGE_AND_HISTORY) {
                captureFence.completeKnowledgeWipe()
            } else {
                captureFence.keepBlocked(modelCleared = true)
            }
            return
        }
        if (decoded == null) {
            captureFence.keepBlocked()
            return
        }
        val intent = if (decoded == WipePhase.KNOWLEDGE_PENDING) {
            WipeIntent.KNOWLEDGE_AND_HISTORY
        } else {
            WipeIntent.ALL_LOCAL_DATA
        }
        val recovered = runCatching {
            executeStorage(intent, persistent = true) {}
        }.getOrElse {
            keepBlockedFor(intent)
            return
        }
        finishFence(recovered)
    }

    private suspend fun stopForUnknownPhase(): WipeResult {
        return try {
            captureFence.stopForWipe()
            captureFence.keepBlocked()
            WipeResult.Incomplete(intent = null, reason = WipeFailure.UNKNOWN_PHASE)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { captureFence.keepBlocked() }
            throw cancelled
        } catch (_: Exception) {
            captureFence.keepBlocked()
            WipeResult.Incomplete(intent = null, reason = WipeFailure.RUNTIME_STOP_FAILED)
        }
    }

    private suspend fun inspectOrStorageFailure(): String? = try {
        inspectPhase()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun storageFailure(intent: WipeIntent?) =
        WipeResult.Incomplete(intent, WipeFailure.STORAGE_UNAVAILABLE)

    private fun keepBlockedFor(intent: WipeIntent?) {
        captureFence.keepBlocked(
            preserveKnowledgeRecovery = intent == WipeIntent.KNOWLEDGE_AND_HISTORY
        )
    }

    private companion object {
        val UNKNOWN_COUNTS = LocalDataCounts(null, null, null, null, null, null)
    }
}
