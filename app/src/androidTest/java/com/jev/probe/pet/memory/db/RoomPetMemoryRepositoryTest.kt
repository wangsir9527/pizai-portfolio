package com.jev.probe.pet.memory.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.*
import com.jev.probe.pet.memory.db.entity.MemoryFactEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import com.jev.probe.pet.runtime.ExecutionReceipt
import com.jev.probe.pet.runtime.ReceiptSurface
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomPetMemoryRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var database: AppDatabase? = null
    private var databaseFile: File? = null

    @After fun tearDown() {
        database?.close()
        databaseFile?.let { context.deleteDatabase(it.name) }
    }

    @Test fun `真实Room事务在第二条回执异常时整体回滚`() = runBlocking {
        val db = memoryDatabase()
        val repository = RoomPetMemoryRepository(db)
        assertEquals(PersistResult.COMMITTED, repository.commit(batch(1, "old")))
        val beforeState = db.petMemoryDao().readState()
        val beforeRecords = db.petMemoryDao().records()
        db.openHelper.writableDatabase.execSQL("""
            CREATE TEMP TRIGGER fail_second_receipt BEFORE INSERT ON pet_event
            WHEN NEW.eventOrActionId = 'receipt-2'
            BEGIN SELECT RAISE(ABORT, 'forced'); END
        """.trimIndent())

        val result = repository.commit(batch(2, "new",
            listOf(receipt("receipt-1"), receipt("receipt-2"))))

        assertEquals(PersistResult.FAILED, result)
        assertEquals(beforeState, db.petMemoryDao().readState())
        assertEquals(beforeRecords, db.petMemoryDao().records())
    }

    @Test fun room_pet_memory_survives_repository_restart_and_preserves_import_marker() = runBlocking {
        val file = context.getDatabasePath("pet-memory-restart-${System.nanoTime()}.db")
        databaseFile = file
        val firstDatabase = Room.databaseBuilder(context, AppDatabase::class.java, file.absolutePath).build()
        database = firstDatabase
        val marker = PetStateEntity(
            knowledgeImportVersion = 1,
            knowledgeImportHash = "a".repeat(64),
            knowledgeImportSchemaVersion = 1,
            wipePhase = "FUTURE_PENDING"
        )
        firstDatabase.petMemoryDao().insertSingleton(marker)
        val provider = AppDatabaseProvider { firstDatabase }
        val eventIds = (1..256).map { EventId("event-$it") }
        val actionIds = (1..256).map { ActionRequestId("action-$it") }
        val snapshot = RuntimeSnapshot(
            state = PetState(
                mood = PetMood.MISCHIEVOUS,
                energy = 0.4f,
                intimacy = 73,
                proactiveBudget = 2,
                proactiveBudgetDay = LocalDate.parse("2026-09-25")
            ),
            version = 9,
            recentEventIds = eventIds,
            recentActionIds = actionIds,
            pendingReservations = actionIds.associateWith {
                ProactiveReservation(LocalDate.parse("2026-09-25"), ActionType.PET_BUBBLE, 1)
            }
        )

        assertEquals(PersistResult.COMMITTED, RoomPetMemoryRepository(provider).commit(
            SafeCommitBatch(9, snapshot, emptyList(), emptyList())))
        firstDatabase.close()
        database = null

        val restartedDatabase = Room.databaseBuilder(context, AppDatabase::class.java, file.absolutePath).build()
        database = restartedDatabase
        val restarted = RoomPetMemoryRepository(AppDatabaseProvider { restartedDatabase })
        assertEquals(snapshot, restarted.load())

        val saved = checkNotNull(restartedDatabase.petMemoryDao().readState())
        assertEquals(marker.knowledgeImportVersion, saved.knowledgeImportVersion)
        assertEquals(marker.knowledgeImportHash, saved.knowledgeImportHash)
        assertEquals(marker.knowledgeImportSchemaVersion, saved.knowledgeImportSchemaVersion)
        assertEquals(marker.wipePhase, saved.wipePhase)
        assertEquals(9, saved.runtimeVersion)
    }

    @Test fun memory_summary_loader_reads_only_latest_five_summaries_in_stable_order() = runBlocking {
        val db = memoryDatabase()
        db.knowledgeDao().insertMemoryFacts((1..7).map { index ->
            MemoryFactEntity("id-$index", "kind-$index", "summary-$index", index.toLong(),
                if (index == 6) 7 else index.toLong())
        })
        val loader = RoomMemoryContextProvider(AppDatabaseProvider { db })

        assertEquals(listOf("summary-6", "summary-7", "summary-5", "summary-4", "summary-3"),
            loader.load(SceneSummary(summary = "ignored by schema v1"), 99))
        assertTrue(loader.load(SceneSummary(), 0).isEmpty())
    }

    @Test fun `正文候选密钥和错误哨兵不会进入六表或数据库文件`() = runBlocking {
        val sentinel = "PRIVATE_CHAT_BEARER_KEY_ERROR_SENTINEL"
        val file = context.getDatabasePath("privacy-${System.nanoTime()}.db")
        databaseFile = file
        val db = Room.databaseBuilder(context, AppDatabase::class.java, file.absolutePath).build()
        database = db
        val source = RuntimeContextKey("com.tencent.mm", 1, 1, "opaque-conversation", 1, "opaque-request")
        val unsafeEvent = PetEvent.AnalysisCompleted(EventId("safe-event"), Instant.EPOCH, source,
            SceneSummary(summary = sentinel), listOf(sentinel))
        val unsafeReceipt = ExecutionReceipt.Succeeded(ActionRequestId("safe-action"),
            ActionType.REPLY_PANEL, mapOf("error" to sentinel, "apiKey" to sentinel),
            ReceiptSurface.REPLY_PANEL, 1)
        val snapshot = RuntimeSnapshot(PetState(context = PetContext(source = source)), 1,
            listOf(EventId("safe-event")), listOf(ActionRequestId("safe-action")), emptyMap())

        assertEquals(PersistResult.COMMITTED, RoomPetMemoryRepository(db).commit(SafeCommitBatch(
            1, snapshot, listOf(SafeEventRecord.from(unsafeEvent)), listOf(SafeReceiptRecord.from(unsafeReceipt)))))
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").close()
        db.close()
        database = null

        val files = listOf(file, File(file.path + "-wal"), File(file.path + "-shm")).filter { it.exists() }
        assertTrue(files.isNotEmpty())
        assertTrue(files.none { String(it.readBytes(), Charsets.ISO_8859_1).contains(sentinel) })
    }

    @Test fun `Android生产解析器拒绝重复预留和cooldown键`() {
        val codec = SafeSnapshotCodec()
        val encoded = codec.encode(RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap()))
        val reservation = "{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":1}"
        val duplicateReservation = encoded.copy(
            pendingReservationsJson = "{\"a\":$reservation,\"a\":$reservation}")
        val duplicateCooldown = encoded.copy(stateJson = encoded.stateJson.replace(
            "\"cooldowns\":{}",
            "\"cooldowns\":{\"PET_BUBBLE\":\"2026-09-24T00:00:00Z\",\"PET_BUBBLE\":\"2026-09-25T00:00:00Z\"}"
        ))

        listOf(duplicateReservation, duplicateCooldown).forEach {
            assertEquals(SnapshotDecodeFailure.CORRUPT_JSON,
                (codec.decode(it) as SnapshotDecodeResult.Failure).reason)
        }
    }

    private fun memoryDatabase(): AppDatabase {
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also { database = it }
    }

    private fun batch(version: Long, marker: String,
        receipts: List<SafeReceiptRecord> = emptyList()): SafeCommitBatch {
        val action = ActionRequestId("action-$marker")
        val snapshot = RuntimeSnapshot(PetState(intimacy = version.toInt()), version,
            listOf(EventId("event-$marker")), listOf(action),
            mapOf(action to ProactiveReservation(LocalDate.parse("2026-09-24"), ActionType.PET_BUBBLE, 1)))
        return SafeCommitBatch(version, snapshot, listOf(SafeEventRecord.from(
            PetEvent.PetTapped(EventId("event-$marker"), Instant.EPOCH))), receipts)
    }

    private fun receipt(id: String) = SafeReceiptRecord.from(ExecutionReceipt.Succeeded(
        ActionRequestId(id), ActionType.REPLY_PANEL, emptyMap(), ReceiptSurface.REPLY_PANEL, 1))
}
