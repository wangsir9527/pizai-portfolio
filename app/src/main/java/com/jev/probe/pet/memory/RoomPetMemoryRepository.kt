package com.jev.probe.pet.memory

import androidx.room.withTransaction
import com.jev.probe.pet.core.RuntimeSnapshot
import com.jev.probe.pet.memory.db.*
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Durable pet runtime memory backed by the process-wide application database. */
class RoomPetMemoryRepository private constructor(
    private val storeProvider: suspend () -> PetMemoryStore,
    private val codec: SafeSnapshotCodec,
    private val ioDispatcher: CoroutineDispatcher
) : PetMemoryRepository {
    private val storeLock = Mutex()
    @Volatile private var resolvedStore: PetMemoryStore? = null

    constructor(database: AppDatabase) : this(
        { RoomPetMemoryStore(database) }, SafeSnapshotCodec(), Dispatchers.IO)

    internal constructor(
        databases: AppDatabaseProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        { RoomPetMemoryStore(databases.get()) }, SafeSnapshotCodec(), ioDispatcher)

    internal constructor(store: PetMemoryStore) : this(
        { store }, SafeSnapshotCodec(), Dispatchers.IO)

    internal constructor(
        storeProvider: suspend () -> PetMemoryStore,
        ioDispatcher: CoroutineDispatcher
    ) : this(storeProvider, SafeSnapshotCodec(), ioDispatcher)

    override suspend fun load() = withContext(ioDispatcher) { loadFrom(store()) }

    private suspend fun loadFrom(store: PetMemoryStore): RuntimeSnapshot? {
        val state = store.readState() ?: return null
        if (state.wipePhase != WipePhase.NONE.stored) throw PetMemoryWipeInProgressException()
        return state.runtimeSnapshot()?.let { encoded ->
            when (val decoded = codec.decode(encoded)) {
                is SnapshotDecodeResult.Success -> decoded.snapshot
                is SnapshotDecodeResult.Failure -> throw PetMemoryCorruptionException(decoded.reason)
            }
        }
    }

    override suspend fun commit(batch: SafeCommitBatch): PersistResult = withContext(ioDispatcher) {
        commitTo(store(), batch)
    }

    private suspend fun commitTo(store: PetMemoryStore, batch: SafeCommitBatch): PersistResult {
        if (!batch.isValid()) return PersistResult.FAILED
        return try {
            val encoded = codec.encode(batch.snapshot)
            val records = batch.events.map(codec::eventEntity) + batch.receipts.map(codec::receiptEntity)
            if (records.map { it.recordKind to it.eventOrActionId }.distinct().size != records.size) {
                return PersistResult.FAILED
            }
            val batchHash = codec.batchHash(encoded, records)
            store.inTransaction {
                val current = store.readState()
                if (current != null && current.wipePhase != WipePhase.NONE.stored) {
                    return@inTransaction PersistResult.FAILED
                }
                val currentEncoded = current?.runtimeSnapshot()
                currentEncoded?.let {
                    val decoded = codec.decode(it)
                    if (decoded is SnapshotDecodeResult.Failure) {
                        throw PetMemoryCorruptionException(decoded.reason)
                    }
                }
                val currentVersion = current?.runtimeVersion
                when {
                    currentVersion != null && currentVersion > batch.version -> PersistResult.FAILED
                    currentVersion == batch.version -> {
                        val sameSnapshot = currentEncoded == encoded
                        val sameRecords = records.all { expected ->
                            store.readRecord(expected.recordKind, expected.eventOrActionId) == expected
                        }
                        if (sameSnapshot && sameRecords && current.runtimeBatchHash == batchHash) {
                            PersistResult.COMMITTED
                        } else PersistResult.FAILED
                    }
                    else -> {
                        store.ensureState()
                        if (!store.updateRuntime(encoded, batchHash)) {
                            return@inTransaction PersistResult.FAILED
                        }
                        records.forEach { expected ->
                            val existing = store.readRecord(expected.recordKind, expected.eventOrActionId)
                            when {
                                existing == null -> store.insertRecord(expected)
                                existing != expected -> error("Conflicting safe record")
                            }
                        }
                        val saved = checkNotNull(store.readState())
                        check(saved.runtimeSnapshot() == encoded && saved.runtimeBatchHash == batchHash)
                        records.forEach { expected ->
                            check(store.readRecord(expected.recordKind, expected.eventOrActionId) == expected)
                        }
                        PersistResult.COMMITTED
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PersistResult.FAILED
        }
    }

    private suspend fun store(): PetMemoryStore = resolvedStore ?: storeLock.withLock {
        resolvedStore ?: storeProvider().also { resolvedStore = it }
    }

    private fun SafeCommitBatch.isValid(): Boolean {
        if (version < 0 || snapshot.version != version) return false
        if (snapshot.recentEventIds.size > 256 || snapshot.recentActionIds.size > 256 ||
            snapshot.pendingReservations.size > 256) return false
        if (snapshot.recentEventIds.distinct().size != snapshot.recentEventIds.size ||
            snapshot.recentActionIds.distinct().size != snapshot.recentActionIds.size) return false
        return true
    }
}

internal interface PetMemoryStore {
    suspend fun <T> inTransaction(block: suspend () -> T): T
    suspend fun readState(): PetStateEntity?
    suspend fun ensureState()
    suspend fun updateRuntime(encoded: EncodedRuntimeSnapshot, batchHash: String): Boolean
    suspend fun readRecord(kind: String, id: String): PetEventEntity?
    suspend fun insertRecord(record: PetEventEntity)
}

private class RoomPetMemoryStore(private val database: AppDatabase) : PetMemoryStore {
    private val dao get() = database.petMemoryDao()

    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        database.withTransaction { block() }

    override suspend fun readState(): PetStateEntity? = dao.readState()

    override suspend fun ensureState() {
        dao.insertSingleton(PetStateEntity())
    }

    override suspend fun updateRuntime(encoded: EncodedRuntimeSnapshot, batchHash: String): Boolean =
        dao.updateRuntime(encoded.version, encoded.stateJson, encoded.recentEventIdsJson,
            encoded.recentActionIdsJson, encoded.pendingReservationsJson, batchHash,
            WipePhase.NONE.stored) == 1

    override suspend fun readRecord(kind: String, id: String): PetEventEntity? = dao.readRecord(kind, id)
    override suspend fun insertRecord(record: PetEventEntity) = dao.insertRecord(record)
}

private fun PetStateEntity.runtimeSnapshot(): EncodedRuntimeSnapshot? {
    val columns = listOf(runtimeVersion, runtimeStateJson, recentEventIdsJson,
        recentActionIdsJson, pendingReservationsJson, runtimeBatchHash)
    if (columns.all { it == null }) return null
    if (columns.any { it == null }) throw PetMemoryCorruptionException(SnapshotDecodeFailure.CORRUPT_JSON)
    if (!runtimeBatchHash!!.matches(Regex("[0-9a-f]{64}"))) {
        throw PetMemoryCorruptionException(SnapshotDecodeFailure.CORRUPT_JSON)
    }
    return EncodedRuntimeSnapshot(
        runtimeVersion!!, runtimeStateJson!!, recentEventIdsJson!!,
        recentActionIdsJson!!, pendingReservationsJson!!
    )
}
