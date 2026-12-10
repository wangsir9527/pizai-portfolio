package com.jev.probe.pet.memory

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.db.entity.MemoryFactEntity
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomWipeStorageTest {
    private lateinit var database: AppDatabase
    private lateinit var storage: RoomWipeStorage

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        storage = RoomWipeStorage(database, Dispatchers.Unconfined)
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun begin_all_atomically_counts_and_clears_five_tables_and_runtime_but_preserves_marker() =
        runBlocking {
            seedAll("old-hash")

            val result = storage.begin(WipeIntent.ALL_LOCAL_DATA, KbCounts(1, 1, 1))

            assertEquals(
                RoomWipeBeginResult.Started(
                    LocalDataCounts(1, 1, 1, 1, 1, hadRuntimeSnapshot = true)
                ),
                result
            )
            assertEmptyUserTables()
            val state = checkNotNull(database.petMemoryDao().readState())
            assertRuntimeCleared(state)
            assertEquals(1, state.knowledgeImportVersion)
            assertEquals("old-hash", state.knowledgeImportHash)
            assertEquals(1, state.knowledgeImportSchemaVersion)
            assertEquals(WipePhase.ALL_KNOWLEDGE_PENDING.stored, state.wipePhase)
        }

    @Test
    fun unavailable_routed_counts_stay_unknown_instead_of_becoming_room_zeroes() = runBlocking {
        seedAll("old")

        val result = storage.begin(WipeIntent.KNOWLEDGE_AND_HISTORY, null)

        assertEquals(
            RoomWipeBeginResult.Started(
                LocalDataCounts(null, null, null, 1, 1, hadRuntimeSnapshot = true)
            ),
            result
        )
    }

    @Test
    fun unknown_phase_deletes_nothing_and_is_returned_verbatim() = runBlocking {
        seedAll("before")
        database.openHelper.writableDatabase.execSQL(
            "UPDATE pet_state SET wipePhase='FUTURE_PHASE' WHERE id=1"
        )
        val before = snapshot()

        val result = storage.begin(WipeIntent.KNOWLEDGE_AND_HISTORY, KbCounts(1, 1, 1))

        assertEquals(RoomWipeBeginResult.PhaseMismatch("FUTURE_PHASE"), result)
        assertEquals(before, snapshot())
    }

    @Test
    fun invalid_extra_pet_state_row_fails_before_any_user_row_is_deleted() = runBlocking {
        seedAll("before")
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO pet_state (id,wipePhase) VALUES (2,'NONE')"
        )
        val before = snapshot()

        val failure = runCatching {
            storage.begin(WipeIntent.KNOWLEDGE_AND_HISTORY, KbCounts(1, 1, 1))
        }.exceptionOrNull()

        assertTrue(failure is Exception)
        assertEquals(before, snapshot())
    }

    @Test
    fun failure_after_earlier_deletes_rolls_back_all_five_tables_runtime_and_phase() = runBlocking {
        seedAll("before")
        val before = snapshot()
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_memory_delete BEFORE DELETE ON memory_fact " +
                "BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )

        val failure = runCatching {
            storage.begin(WipeIntent.KNOWLEDGE_AND_HISTORY, KbCounts(1, 1, 1))
        }.exceptionOrNull()

        assertTrue(failure is Exception)
        assertEquals(before, snapshot())
    }

    @Test
    fun knowledge_finalize_writes_canonical_empty_marker_and_none_only_from_expected_phase() =
        runBlocking {
            seedAll("old")
            assertTrue(storage.begin(
                WipeIntent.KNOWLEDGE_AND_HISTORY,
                KbCounts(1, 1, 1)
            ) is RoomWipeBeginResult.Started)

            assertEquals(
                RoomWipeFinishResult.COMPLETED,
                storage.completeKnowledgeLayer(WipePhase.KNOWLEDGE_PENDING)
            )
            val state = checkNotNull(database.petMemoryDao().readState())
            assertEquals(WipePhase.NONE.stored, state.wipePhase)
            assertEquals(1, state.knowledgeImportVersion)
            assertEquals(EMPTY_MANIFEST_HASH, state.knowledgeImportHash)
            assertEquals(1, state.knowledgeImportSchemaVersion)
            assertEquals(
                KnowledgeMarkerClassification.Completed(EMPTY_MANIFEST_HASH, 1),
                KnowledgeStartupClassifier.classify(state, 1)
            )
            assertEquals(
                RoomWipeFinishResult.PHASE_MISMATCH,
                storage.completeKnowledgeLayer(WipePhase.KNOWLEDGE_PENDING)
            )
            assertEquals(state, database.petMemoryDao().readState())
        }

    @Test
    fun all_local_finalize_advances_to_secret_pending_without_repopulating_any_row() = runBlocking {
        seedAll("old")
        assertTrue(storage.begin(
            WipeIntent.ALL_LOCAL_DATA,
            KbCounts(1, 1, 1)
        ) is RoomWipeBeginResult.Started)

        assertEquals(
            RoomWipeFinishResult.COMPLETED,
            storage.completeKnowledgeLayer(WipePhase.ALL_KNOWLEDGE_PENDING)
        )

        assertEmptyUserTables()
        val state = checkNotNull(database.petMemoryDao().readState())
        assertRuntimeCleared(state)
        assertEquals(WipePhase.SECRET_PENDING.stored, state.wipePhase)
        assertEquals(EMPTY_MANIFEST_HASH, state.knowledgeImportHash)
        assertEquals(WipePhase.SECRET_PENDING.stored, storage.inspectPhaseRaw())
        assertTrue(storage.completeSecretLayer())
        assertEquals(WipePhase.NONE.stored, storage.inspectPhaseRaw())
        assertTrue(!storage.completeSecretLayer())
    }

    private suspend fun seedAll(hash: String) {
        val knowledge = database.knowledgeDao()
        knowledge.insertNotes(listOf(KnowledgeNoteEntity("n", "t", "c", "[]", false, true, 1, 0)))
        knowledge.insertContacts(listOf(ContactEntity("c", "name", "[]", "[]", "", "", "", "[]", 1, 0)))
        knowledge.insertChatLogs(listOf(ChatLogEntity("l", "c", 0, "other", "text", 1, "pkg")))
        knowledge.insertMemoryFacts(listOf(MemoryFactEntity("m", "profile", "summary", 1, 2)))
        val pet = database.petMemoryDao()
        pet.insertSingleton(PetStateEntity(
            runtimeVersion = 7,
            runtimeStateJson = "state",
            recentEventIdsJson = "[\"e\"]",
            recentActionIdsJson = "[\"a\"]",
            pendingReservationsJson = "{}",
            runtimeBatchHash = "batch",
            knowledgeImportVersion = 1,
            knowledgeImportHash = hash,
            knowledgeImportSchemaVersion = 1
        ))
        pet.insertRecord(PetEventEntity(
            "EVENT", "e", "CHAT_OBSERVED", null, null, null,
            "2026-09-25T00:00:00Z", "opaque", "{}"
        ))
    }

    private suspend fun assertEmptyUserTables() {
        val knowledge = database.knowledgeDao()
        val pet = database.petMemoryDao()
        assertEquals(0, knowledge.noteCount())
        assertEquals(0, knowledge.contactCount())
        assertEquals(0, knowledge.chatLogCount())
        assertEquals(0, knowledge.memoryFactCount())
        assertEquals(0, pet.recordCount())
    }

    private fun assertRuntimeCleared(state: PetStateEntity) {
        assertNull(state.runtimeVersion)
        assertNull(state.runtimeStateJson)
        assertNull(state.recentEventIdsJson)
        assertNull(state.recentActionIdsJson)
        assertNull(state.pendingReservationsJson)
        assertNull(state.runtimeBatchHash)
    }

    private fun snapshot(): Map<String, List<List<String?>>> = linkedMapOf(
        "knowledge_note" to rows("SELECT * FROM knowledge_note ORDER BY id"),
        "contact" to rows("SELECT * FROM contact ORDER BY id"),
        "chat_log" to rows("SELECT * FROM chat_log ORDER BY id"),
        "memory_fact" to rows("SELECT * FROM memory_fact ORDER BY id"),
        "pet_event" to rows("SELECT * FROM pet_event ORDER BY recordKind,eventOrActionId"),
        "pet_state" to rows("SELECT * FROM pet_state ORDER BY id")
    )

    private fun rows(query: String): List<List<String?>> = buildList {
        database.openHelper.writableDatabase.query(query).use { cursor ->
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).map { column ->
                    if (cursor.isNull(column)) null else cursor.getString(column)
                })
            }
        }
    }

    private companion object {
        const val EMPTY_MANIFEST_HASH =
            "666922a40449d73fa23f20e4d530f7b2c2c19fc65b19c914470bab466d1b4c54"
    }
}
