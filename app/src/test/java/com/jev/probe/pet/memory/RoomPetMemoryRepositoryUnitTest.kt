package com.jev.probe.pet.memory

import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.db.*
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import com.jev.probe.pet.runtime.ExecutionReceipt
import com.jev.probe.pet.runtime.ReceiptSurface
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RoomPetMemoryRepositoryUnitTest {
    @Test fun pending_phase_load_fails_closed_instead_of_returning_old_snapshot() = runTest {
        val old = batch(1, "old")
        val store = FakePetMemoryStore()
        assertEquals(PersistResult.COMMITTED, RoomPetMemoryRepository(store).commit(old))
        store.forcePhase(WipePhase.KNOWLEDGE_PENDING)

        val failure = runCatching { RoomPetMemoryRepository(store).load() }.exceptionOrNull()

        assertTrue(failure is PetMemoryWipeInProgressException)
    }

    @Test fun pending_before_commit_changes_neither_runtime_records_nor_import_marker() = runTest {
        val initial = PetStateEntity(
            wipePhase = WipePhase.KNOWLEDGE_PENDING.stored,
            knowledgeImportVersion = 7,
            knowledgeImportHash = "a".repeat(64),
            knowledgeImportSchemaVersion = 1
        )
        val store = FakePetMemoryStore(initialState = initial)
        val before = store.snapshot()

        assertEquals(PersistResult.FAILED,
            RoomPetMemoryRepository(store).commit(batchWithRecords(sizedSnapshot(emptyMap()))))
        assertEquals(before, store.snapshot())
    }

    @Test fun conditional_runtime_update_phase_race_rolls_back_before_event_insert() = runTest {
        val initial = PetStateEntity(
            knowledgeImportVersion = 3,
            knowledgeImportHash = "b".repeat(64),
            knowledgeImportSchemaVersion = 1
        )
        val store = FakePetMemoryStore(initialState = initial, failConditionalUpdate = true)
        val before = store.snapshot()

        assertEquals(PersistResult.FAILED,
            RoomPetMemoryRepository(store).commit(batchWithRecords(sizedSnapshot(emptyMap()))))
        assertEquals(before, store.snapshot())
    }

    @Test fun provider_is_resolved_inside_io_boundary_and_same_store_is_reused() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val store = FakePetMemoryStore()
        var resolutions = 0
        var resolverDispatcher: ContinuationInterceptor? = null
        val repository = RoomPetMemoryRepository(
            storeProvider = {
                resolutions++
                resolverDispatcher = kotlin.coroutines.coroutineContext[ContinuationInterceptor]
                store
            },
            ioDispatcher = io
        )

        assertNull(repository.load())
        assertNull(repository.load())

        assertSame(io, resolverDispatcher)
        assertEquals(1, resolutions)
    }

    @Test fun `第二条回执失败会回滚状态窗口预留事件和第一条回执`() = runTest {
        val store = FakePetMemoryStore(failOnId = "receipt-2")
        val repository = RoomPetMemoryRepository(store)
        val original = batch(1, "old")
        assertEquals(PersistResult.COMMITTED, repository.commit(original))
        val before = store.snapshot()

        val failed = batch(2, "new", receipts = listOf(receipt("receipt-1"), receipt("receipt-2")))

        assertEquals(PersistResult.FAILED, repository.commit(failed))
        assertEquals(before, store.snapshot())
    }

    @Test fun `版本单调且同版本只接受完全相同批次`() = runTest {
        val store = FakePetMemoryStore()
        val repository = RoomPetMemoryRepository(store)
        val v2 = batch(2, "v2", receipts = listOf(receipt("receipt-2")))

        assertEquals(PersistResult.COMMITTED, repository.commit(v2))
        assertEquals(PersistResult.COMMITTED, repository.commit(v2))
        assertEquals(PersistResult.FAILED, repository.commit(batch(1, "v1")))
        assertEquals(PersistResult.FAILED, repository.commit(batch(2, "changed")))
        assertEquals(v2.snapshot, repository.load())
    }

    @Test fun `超过256或重复的去重窗口被拒绝`() = runTest {
        val repository = RoomPetMemoryRepository(FakePetMemoryStore())
        val tooMany = batch(1, "x").let { it.copy(snapshot = it.snapshot.copy(
            recentEventIds = (1..257).map { n -> EventId("event-$n") }
        )) }
        val duplicate = batch(1, "x").let { it.copy(snapshot = it.snapshot.copy(
            recentActionIds = listOf(ActionRequestId("same"), ActionRequestId("same"))
        )) }

        assertEquals(PersistResult.FAILED, repository.commit(tooMany))
        assertEquals(PersistResult.FAILED, repository.commit(duplicate))
    }

    @Test fun `安全mapper与repository不会保存正文候选密钥或错误详情`() = runTest {
        val sentinel = "PRIVATE_CHAT_BEARER_KEY_ERROR_SENTINEL"
        val source = RuntimeContextKey("com.tencent.mm", 1, 1, "opaque-conversation", 1, "opaque-request")
        val unsafeEvent = PetEvent.AnalysisCompleted(EventId("event-safe"), Instant.EPOCH, source,
            SceneSummary(summary = sentinel), listOf(sentinel))
        val unsafeReceipt = ExecutionReceipt.Succeeded(ActionRequestId("action-safe"),
            ActionType.REPLY_PANEL, mapOf("error" to sentinel, "apiKey" to sentinel),
            ReceiptSurface.REPLY_PANEL, 1)
        val snapshot = RuntimeSnapshot(PetState(context = PetContext(source = source)), 1,
            listOf(EventId("event-safe")), listOf(ActionRequestId("action-safe")), emptyMap())
        val store = FakePetMemoryStore()

        assertEquals(PersistResult.COMMITTED, RoomPetMemoryRepository(store).commit(SafeCommitBatch(
            1, snapshot, listOf(SafeEventRecord.from(unsafeEvent)), listOf(SafeReceiptRecord.from(unsafeReceipt)))))

        assertFalse(store.snapshot().toString().contains(sentinel))
    }

    @Test fun `损坏的既有运行时行不会被新批次覆盖`() = runTest {
        val corrupt = PetStateEntity(
            runtimeVersion = 1,
            runtimeStateJson = "{broken-json",
            recentEventIdsJson = "[]",
            recentActionIdsJson = "[]",
            pendingReservationsJson = "{}",
            runtimeBatchHash = "0".repeat(64)
        )
        val store = FakePetMemoryStore(initialState = corrupt)

        assertEquals(PersistResult.FAILED, RoomPetMemoryRepository(store).commit(batch(2, "new")))
        assertEquals(corrupt, store.snapshot().first)
    }

    @Test fun `空库拒绝任一超限JSON列且不写状态事件或回执`() = runTest {
        JsonColumn.entries.forEach { column ->
            val store = FakePetMemoryStore()
            val oversized = sizedSnapshot(mapOf(column to 1_000_001))

            assertEquals(PersistResult.FAILED,
                RoomPetMemoryRepository(store).commit(batchWithRecords(oversized)))
            assertEquals(null to emptyMap<Pair<String, String>, PetEventEntity>(), store.snapshot())
        }
    }

    @Test fun `超限批次不改变已有版本事件或回执`() = runTest {
        val store = FakePetMemoryStore()
        val repository = RoomPetMemoryRepository(store)
        assertEquals(PersistResult.COMMITTED, repository.commit(batch(1, "old",
            receipts = listOf(receipt("old-receipt")))))
        val before = store.snapshot()
        val oversized = sizedSnapshot(mapOf(JsonColumn.STATE to 1_000_001), version = 2)

        assertEquals(PersistResult.FAILED, repository.commit(batchWithRecords(oversized)))
        assertEquals(before, store.snapshot())
    }

    @Test fun `四个JSON列恰好边界的批次可提交并完整回读`() = runTest {
        val snapshot = sizedSnapshot(JsonColumn.entries.associateWith { 1_000_000 })
        val encoded = SafeSnapshotCodec().encode(snapshot)
        val repository = RoomPetMemoryRepository(FakePetMemoryStore())

        assertEquals(1_000_000, encoded.stateJson.length)
        assertEquals(1_000_000, encoded.recentEventIdsJson.length)
        assertEquals(1_000_000, encoded.recentActionIdsJson.length)
        assertEquals(1_000_000, encoded.pendingReservationsJson.length)
        assertEquals(PersistResult.COMMITTED, repository.commit(batchWithRecords(snapshot)))
        assertEquals(snapshot, repository.load())
    }

    private fun batch(version: Long, marker: String,
        receipts: List<SafeReceiptRecord> = emptyList()): SafeCommitBatch {
        val action = ActionRequestId("action-$marker")
        val snapshot = RuntimeSnapshot(
            PetState(mood = PetMood.PROUD, intimacy = version.toInt()), version,
            listOf(EventId("event-$marker")), listOf(action),
            mapOf(action to ProactiveReservation(LocalDate.parse("2026-09-24"), ActionType.PET_BUBBLE, 1))
        )
        val event = SafeEventRecord.from(PetEvent.PetTapped(EventId("event-$marker"),
            Instant.parse("2026-09-24T00:00:00Z")))
        return SafeCommitBatch(version, snapshot, listOf(event), receipts)
    }

    private fun receipt(id: String) = SafeReceiptRecord.from(ExecutionReceipt.Succeeded(
        ActionRequestId(id), ActionType.REPLY_PANEL, emptyMap(), ReceiptSurface.REPLY_PANEL, 1))

    private fun batchWithRecords(snapshot: RuntimeSnapshot): SafeCommitBatch = SafeCommitBatch(
        snapshot.version,
        snapshot,
        listOf(SafeEventRecord.from(PetEvent.PetTapped(
            EventId("new-event-record"), Instant.parse("2026-09-24T00:00:00Z")))),
        listOf(receipt("new-receipt-record"))
    )

    private fun sizedSnapshot(sizes: Map<JsonColumn, Int>, version: Long = 1): RuntimeSnapshot {
        val source = RuntimeContextKey("pkg", null, 0, "c", 0)
        val reservation = ProactiveReservation(LocalDate.parse("2026-09-24"), ActionType.PET_BUBBLE, 1)
        val seed = RuntimeSnapshot(PetState(context = PetContext(source = source)), version,
            listOf(EventId("e")), listOf(ActionRequestId("a")),
            mapOf(ActionRequestId("r") to reservation))
        val encoded = SafeSnapshotCodec().encode(seed)
        fun value(column: JsonColumn, seedLength: Int): String =
            "x".repeat(checkNotNull(sizes[column]) - seedLength + 1)
        return seed.copy(
            state = sizes[JsonColumn.STATE]?.let { seed.state.copy(context = seed.state.context.copy(
                source = source.copy(conversationId = value(JsonColumn.STATE, encoded.stateJson.length)))) }
                ?: seed.state,
            recentEventIds = sizes[JsonColumn.EVENT_IDS]?.let {
                listOf(EventId(value(JsonColumn.EVENT_IDS, encoded.recentEventIdsJson.length)))
            } ?: seed.recentEventIds,
            recentActionIds = sizes[JsonColumn.ACTION_IDS]?.let {
                listOf(ActionRequestId(value(JsonColumn.ACTION_IDS, encoded.recentActionIdsJson.length)))
            } ?: seed.recentActionIds,
            pendingReservations = sizes[JsonColumn.RESERVATIONS]?.let {
                mapOf(ActionRequestId(value(JsonColumn.RESERVATIONS,
                    encoded.pendingReservationsJson.length)) to reservation)
            } ?: seed.pendingReservations
        )
    }

    private enum class JsonColumn { STATE, EVENT_IDS, ACTION_IDS, RESERVATIONS }
}

private class FakePetMemoryStore(private val failOnId: String? = null,
    initialState: PetStateEntity? = null,
    private val failConditionalUpdate: Boolean = false) : PetMemoryStore {
    private var state: PetStateEntity? = initialState
    private val records = linkedMapOf<Pair<String, String>, PetEventEntity>()

    override suspend fun <T> inTransaction(block: suspend () -> T): T {
        val oldState = state
        val oldRecords = LinkedHashMap(records)
        return try { block() } catch (failure: Throwable) {
            state = oldState
            records.clear()
            records.putAll(oldRecords)
            throw failure
        }
    }

    override suspend fun readState(): PetStateEntity? = state
    override suspend fun ensureState() { if (state == null) state = PetStateEntity() }
    override suspend fun updateRuntime(encoded: EncodedRuntimeSnapshot, batchHash: String): Boolean {
        if (failConditionalUpdate || state?.wipePhase != WipePhase.NONE.stored) return false
        val current = checkNotNull(state)
        state = current.copy(
            runtimeVersion = encoded.version,
            runtimeStateJson = encoded.stateJson,
            recentEventIdsJson = encoded.recentEventIdsJson,
            recentActionIdsJson = encoded.recentActionIdsJson,
            pendingReservationsJson = encoded.pendingReservationsJson,
            runtimeBatchHash = batchHash
        )
        return true
    }
    override suspend fun readRecord(kind: String, id: String): PetEventEntity? = records[kind to id]
    override suspend fun insertRecord(record: PetEventEntity) {
        if (record.eventOrActionId == failOnId) error("forced receipt failure")
        check(records.putIfAbsent(record.recordKind to record.eventOrActionId, record) == null)
    }

    fun snapshot() = state to records.toMap()

    fun forcePhase(phase: WipePhase) {
        state = (state ?: PetStateEntity()).copy(wipePhase = phase.stored)
    }
}
