package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.migration.LegacyBackupResult
import com.jev.probe.pet.memory.migration.LegacyMigrationFailure
import com.jev.probe.pet.memory.migration.LegacyMigrationFailureReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns the sole source-switch lock and fixes one backend for each whole call. */
class MigratingKnowledgeRepository(
    private val legacy: KnowledgeRepository,
    private val room: KnowledgeRepository?,
    private val startupProbe: KnowledgeStartupProbe,
    private val migrationComponents: KnowledgeMigrationComponents? = null,
    private val wipePhaseReader: (suspend () -> String)? = null
) : KnowledgeRouter {
    private val operationMutex = Mutex()
    private val gateLock = Any()
    private var activeMigration: CompletableDeferred<MigrationResult>? = null
    private var route = Route.initializing()
    private val mutableAvailability = MutableStateFlow<KnowledgeAvailability>(KnowledgeAvailability.Initializing)
    override val availability: StateFlow<KnowledgeAvailability> = mutableAvailability.asStateFlow()

    override suspend fun notes() = operate(write = false) { it.notes() }
    override suspend fun note(id: String) = operate(write = false) { it.note(id) }
    override suspend fun saveNote(note: Note) = operate(write = true) { it.saveNote(note) }
    override suspend fun deleteNote(id: String) = operate(write = true) { it.deleteNote(id) }
    override suspend fun contacts() = operate(write = false) { it.contacts() }
    override suspend fun contact(id: String) = operate(write = false) { it.contact(id) }
    override suspend fun saveContact(contact: Contact) = operate(write = true) { it.saveContact(contact) }
    override suspend fun deleteContact(id: String) = operate(write = true) { it.deleteContact(id) }
    override suspend fun findContact(title: String, appPackage: String) =
        operate(write = false) { it.findContact(title, appPackage) }
    override suspend fun saveOrMergeContact(title: String, appPackage: String) =
        operate(write = true) { it.saveOrMergeContact(title, appPackage) }
    override suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean) =
        operate(write = true) { it.appendLog(contactId, entries, screenBatch) }
    override suspend fun recentLog(contactId: String, limit: Int) =
        operate(write = false) { it.recentLog(contactId, limit) }
    override suspend fun logSize(contactId: String) = operate(write = false) { it.logSize(contactId) }
    override suspend fun clearLog(contactId: String) = operate(write = true) { it.clearLog(contactId) }
    override suspend fun counts(): KbCounts = operate(write = false) { it.counts() }

    internal suspend fun inspectWipePhase(): String = afterActiveMigration {
        requireNotNull(wipePhaseReader) { "Wipe phase reader is not configured" }.invoke()
    }

    internal suspend fun <T> withExclusiveWipe(block: suspend (KbCounts?) -> T): T =
        afterActiveMigration {
            refreshStartupForWipeLocked()
            val counts = countsForWipeLocked()
            try {
                block(counts)
            } finally {
                recheckStartupAfterWipeLocked()
            }
        }

    override suspend fun migrateIfNeeded(): MigrationResult {
        val (barrier, owner) = synchronized(gateLock) {
            activeMigration?.let { it to false } ?: CompletableDeferred<MigrationResult>().also {
                activeMigration = it
            }.let { it to true }
        }
        if (!owner) return barrier.await()

        var result: MigrationResult = MigrationResult.Failed(KnowledgeFailure.ImportFailed)
        var cancelled: CancellationException? = null
        try {
            try {
                operationMutex.withLock {
                    ensureInitializedLocked()
                    result = migrateLocked()
                }
            } catch (failure: CancellationException) {
                cancelled = failure
                result = withContext(NonCancellable + Dispatchers.IO) {
                    operationMutex.withLock {
                        try {
                            val startup = inspectStartupSafely()
                            applyStartupLocked(startup)
                            resultFromStartup(startup, KnowledgeFailure.ImportFailed)
                        } catch (_: CancellationException) {
                            applyFinalRecheckFailureLocked()
                            MigrationResult.Failed(KnowledgeFailure.RoomOpenFailed)
                        }
                    }
                }
            }
        } finally {
            synchronized(gateLock) {
                if (activeMigration === barrier) activeMigration = null
            }
            barrier.complete(result)
        }
        cancelled?.let { throw it }
        return result
    }

    private suspend fun migrateLocked(): MigrationResult {
        if (route.mode == KnowledgeMode.ROOM) return MigrationResult.AlreadyRoom
        val components = migrationComponents
        val routedToLegacy = route.backend === legacy &&
            (route.mode == KnowledgeMode.LEGACY || route.mode == KnowledgeMode.RECOVERY)
        if (!routedToLegacy || components == null || room == null) {
            return MigrationResult.Failed(KnowledgeFailure.MigrationNotReady)
        }

        route = route.copy(mode = KnowledgeMode.MIGRATING)
        mutableAvailability.value = KnowledgeAvailability.Migrating
        var operationFailure: KnowledgeFailure? = null
        var committedHash: String? = null
        try {
            when (val backup = withContext(Dispatchers.IO) {
                components.backupStore.createOrReuse(components.sourceRoot)
            }) {
                is LegacyBackupResult.Failed -> operationFailure = KnowledgeFailure.Legacy(backup.failure)
                is LegacyBackupResult.Ready -> when (val imported = components.importer.importVerified(backup.backup)) {
                    is LegacyImportResult.Committed -> committedHash = imported.manifestHash
                    is LegacyImportResult.Failed -> operationFailure = imported.reason
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            operationFailure = KnowledgeFailure.ImportFailed
        }

        val startup = withContext(NonCancellable + Dispatchers.IO) { inspectStartupSafely() }
        if (startup is KnowledgeStartup.Room) {
            applyStartupLocked(startup)
            return MigrationResult.Migrated(startup.manifestHash)
        }
        val failure = operationFailure
            ?: (startup as? KnowledgeStartup.Recovery)?.failure
            ?: if (committedHash != null) KnowledgeFailure.RoomMarkerInvalid
            else KnowledgeFailure.ImportFailed
        applyMigrationFailureLocked(startup, failure)
        return MigrationResult.Failed(failure)
    }

    private suspend fun <T> operate(write: Boolean, block: suspend (KnowledgeRepository) -> T): T {
        while (true) {
            currentBarrier()?.await()
            when (val attempt = operationMutex.withLock {
                currentBarrier()?.let { OperationAttempt.Wait(it) } ?: run {
                    ensureInitializedLocked()
                    val backend = route.backend ?: throw KnowledgeAccessException(
                        if (route.failure == KnowledgeFailure.WipePending) KnowledgeAccessFailure.WIPE_PENDING
                        else KnowledgeAccessFailure.RECOVERY_REQUIRED
                    )
                    if (write && !route.writeAllowed) {
                        throw KnowledgeAccessException(KnowledgeAccessFailure.SOURCE_DAMAGED)
                    }
                    val value = try {
                        block(backend)
                    } catch (failure: KnowledgeAccessException) {
                        if (failure.reason == KnowledgeAccessFailure.SOURCE_DAMAGED && backend === legacy) {
                            applyRuntimeLegacyDamageLocked(failure.sourceFailure)
                        } else if (failure.reason == KnowledgeAccessFailure.RECOVERY_REQUIRED &&
                            backend === room) {
                            applyRuntimeRoomDamageLocked()
                        }
                        throw failure
                    }
                    OperationAttempt.Value(value)
                }
            }) {
                is OperationAttempt.Wait -> attempt.barrier.await()
                is OperationAttempt.Value -> return attempt.value
            }
        }
    }

    private suspend fun <T> afterActiveMigration(block: suspend () -> T): T {
        while (true) {
            currentBarrier()?.await()
            when (val attempt = operationMutex.withLock {
                currentBarrier()?.let { ExclusiveAttempt.Wait(it) }
                    ?: ExclusiveAttempt.Value(block())
            }) {
                is ExclusiveAttempt.Wait -> attempt.barrier.await()
                is ExclusiveAttempt.Value -> return attempt.value
            }
        }
    }

    private suspend fun refreshStartupForWipeLocked() {
        applyStartupLocked(inspectStartupSafely())
    }

    private suspend fun countsForWipeLocked(): KbCounts? {
        val backend = route.backend
        if (backend == null) {
            if (route.failure == KnowledgeFailure.WipePending) return null
            throw KnowledgeAccessException(KnowledgeAccessFailure.RECOVERY_REQUIRED)
        }
        return try {
            backend.counts()
        } catch (failure: KnowledgeAccessException) {
            if (backend === legacy) null else throw failure
        }
    }

    private suspend fun recheckStartupAfterWipeLocked() {
        val startup = try {
            withContext(NonCancellable + Dispatchers.IO) { startupProbe.inspect() }
        } catch (_: Exception) {
            null
        }
        if (startup == null) applyFinalRecheckFailureLocked() else applyStartupLocked(startup)
    }

    private suspend fun ensureInitializedLocked() {
        if (route.mode != null) return
        applyStartupLocked(inspectStartupSafely())
    }

    private suspend fun inspectStartupSafely(): KnowledgeStartup = try {
        startupProbe.inspect()
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        KnowledgeStartup.Recovery(
            failure = KnowledgeFailure.RoomOpenFailed,
            legacyReadable = false,
            legacyWriteAllowed = false
        )
    }

    private fun applyStartupLocked(startup: KnowledgeStartup) {
        when (startup) {
            KnowledgeStartup.Legacy -> {
                route = Route(KnowledgeMode.LEGACY, legacy, writeAllowed = true)
                mutableAvailability.value = KnowledgeAvailability.ReadyLegacy
            }
            is KnowledgeStartup.Room -> {
                if (startup.schemaVersion == 1 && startup.manifestHash.isNotBlank() && room != null) {
                    route = Route(KnowledgeMode.ROOM, room, writeAllowed = true)
                    mutableAvailability.value = KnowledgeAvailability.ReadyRoom
                } else {
                    val failure = KnowledgeFailure.RoomMarkerInvalid
                    route = Route(KnowledgeMode.RECOVERY, null, writeAllowed = false, failure = failure)
                    mutableAvailability.value = KnowledgeAvailability.RecoverableFailure(failure, legacyReadOnly = true)
                }
            }
            is KnowledgeStartup.Recovery -> {
                route = Route(
                    KnowledgeMode.RECOVERY,
                    legacy.takeIf { startup.legacyReadable },
                    startup.legacyWriteAllowed,
                    startup.failure
                )
                mutableAvailability.value = KnowledgeAvailability.RecoverableFailure(
                    startup.failure,
                    legacyReadOnly = startup.legacyReadable && !startup.legacyWriteAllowed
                )
            }
        }
    }

    private fun applyMigrationFailureLocked(startup: KnowledgeStartup, failure: KnowledgeFailure) {
        when (startup) {
            is KnowledgeStartup.Room -> applyStartupLocked(startup)
            is KnowledgeStartup.Recovery -> applyStartupLocked(startup)
            KnowledgeStartup.Legacy -> {
                val readOnly = failure.requiresReadOnlyLegacy()
                route = Route(KnowledgeMode.RECOVERY, legacy, writeAllowed = !readOnly, failure = failure)
                mutableAvailability.value = KnowledgeAvailability.RecoverableFailure(failure, readOnly)
            }
        }
    }

    private fun applyRuntimeLegacyDamageLocked(sourceFailure: LegacyMigrationFailure?) {
        val failure = sourceFailure?.let(KnowledgeFailure::Legacy)
            ?: route.failure
            ?: KnowledgeFailure.Legacy(
                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_IO)
            )
        route = Route(KnowledgeMode.RECOVERY, legacy, writeAllowed = false, failure = failure)
        mutableAvailability.value = KnowledgeAvailability.RecoverableFailure(
            reason = failure,
            legacyReadOnly = true
        )
    }

    private fun applyRuntimeRoomDamageLocked() {
        val failure = KnowledgeFailure.RoomIntegrityFailed
        route = Route(KnowledgeMode.RECOVERY, backend = null, writeAllowed = false, failure = failure)
        mutableAvailability.value = KnowledgeAvailability.RecoverableFailure(
            reason = failure,
            legacyReadOnly = false
        )
    }

    private fun applyFinalRecheckFailureLocked() {
        val failure = KnowledgeFailure.RoomOpenFailed
        route = Route(KnowledgeMode.RECOVERY, backend = null, writeAllowed = false, failure = failure)
        mutableAvailability.value = KnowledgeAvailability.RecoverableFailure(
            reason = failure,
            legacyReadOnly = false
        )
    }

    private fun resultFromStartup(startup: KnowledgeStartup, fallback: KnowledgeFailure): MigrationResult =
        when (startup) {
            is KnowledgeStartup.Room -> MigrationResult.Migrated(startup.manifestHash)
            is KnowledgeStartup.Recovery -> MigrationResult.Failed(startup.failure)
            KnowledgeStartup.Legacy -> MigrationResult.Failed(fallback)
        }

    private fun currentBarrier(): CompletableDeferred<MigrationResult>? = synchronized(gateLock) {
        activeMigration
    }

    private fun KnowledgeFailure.requiresReadOnlyLegacy(): Boolean =
        this is KnowledgeFailure.Legacy && failure.reason !in setOf(
            LegacyMigrationFailureReason.BACKUP_IO,
            LegacyMigrationFailureReason.SOURCE_CHANGED
        )

    private data class Route(
        val mode: KnowledgeMode?,
        val backend: KnowledgeRepository?,
        val writeAllowed: Boolean,
        val failure: KnowledgeFailure? = null
    ) {
        companion object { fun initializing() = Route(null, null, writeAllowed = false) }
    }

    private sealed interface OperationAttempt<out T> {
        data class Wait(val barrier: CompletableDeferred<MigrationResult>) : OperationAttempt<Nothing>
        data class Value<T>(val value: T) : OperationAttempt<T>
    }

    private sealed interface ExclusiveAttempt<out T> {
        data class Wait(val barrier: CompletableDeferred<MigrationResult>) : ExclusiveAttempt<Nothing>
        data class Value<T>(val value: T) : ExclusiveAttempt<T>
    }
}
