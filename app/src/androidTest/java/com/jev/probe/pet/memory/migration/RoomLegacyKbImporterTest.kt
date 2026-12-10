package com.jev.probe.pet.memory.migration

import android.content.Context
import android.database.Cursor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.pet.memory.KnowledgeFailure
import com.jev.probe.pet.memory.LegacyImportResult
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.db.entity.MemoryFactEntity
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomLegacyKbImporterTest {
    private lateinit var database: AppDatabase
    private lateinit var sql: SupportSQLiteDatabase
    private lateinit var root: Path

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        sql = database.openHelper.writableDatabase
        root = context.cacheDir.toPath().resolve("room-import-${UUID.randomUUID()}")
        Files.createDirectories(root)
    }

    @After
    fun tearDown() {
        database.close()
        root.toFile().deleteRecursively()
    }

    @Test
    fun verified_backup_imports_all_fields_and_writes_marker_in_one_transaction() = runBlocking {
        val fixture = fullBackup()

        val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)

        assertEquals(LegacyImportResult.Committed(fixture.backup.manifest.manifestHash), result)
        val read = fixture.store.readVerified(fixture.backup) as LegacyKbReadResult.Success
        LegacyImportMapping.verifyReadback(
            read.snapshot,
            database.knowledgeDao().notesInLegacyOrder(),
            database.knowledgeDao().contactsInLegacyOrder(),
            database.knowledgeDao().allChatLogsInImportOrder()
        )
        val marker = checkNotNull(database.petMemoryDao().readState())
        assertEquals(1, marker.knowledgeImportVersion)
        assertEquals(fixture.backup.manifest.manifestHash, marker.knowledgeImportHash)
        assertEquals(1, marker.knowledgeImportSchemaVersion)
        assertTrue(queryRows("PRAGMA foreign_key_check").isEmpty())
    }

    @Test
    fun import_preserves_runtime_wipe_pet_events_and_memory_facts() = runBlocking {
        val fixture = fullBackup()
        seedProtectedRows()
        val beforeState = checkNotNull(database.petMemoryDao().readState())
        val beforeEvent = database.petMemoryDao().records()
        val beforeFacts = queryRows("SELECT * FROM memory_fact ORDER BY id")

        val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)

        assertTrue(result is LegacyImportResult.Committed)
        val afterState = checkNotNull(database.petMemoryDao().readState())
        assertEquals(beforeState.runtimeVersion, afterState.runtimeVersion)
        assertEquals(beforeState.runtimeStateJson, afterState.runtimeStateJson)
        assertEquals(beforeState.recentEventIdsJson, afterState.recentEventIdsJson)
        assertEquals(beforeState.recentActionIdsJson, afterState.recentActionIdsJson)
        assertEquals(beforeState.pendingReservationsJson, afterState.pendingReservationsJson)
        assertEquals(beforeState.runtimeBatchHash, afterState.runtimeBatchHash)
        assertEquals(beforeState.wipePhase, afterState.wipePhase)
        assertEquals(beforeEvent, database.petMemoryDao().records())
        assertEquals(beforeFacts, queryRows("SELECT * FROM memory_fact ORDER BY id"))
    }

    @Test
    fun empty_backup_clears_unfinished_namespace_and_commits_empty_hash() = runBlocking {
        seedAllSixTables()
        val fixture = backup(emptyMap(), createSource = false)

        val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)

        assertEquals(LegacyImportResult.Committed(fixture.backup.manifest.manifestHash), result)
        assertEquals(0, database.knowledgeDao().noteCount())
        assertEquals(0, database.knowledgeDao().contactCount())
        assertEquals(0, database.knowledgeDao().chatLogCount())
        assertEquals(1, database.knowledgeDao().memoryFactCount())
        assertEquals(1, database.petMemoryDao().records().size)
        assertEquals(fixture.backup.manifest.manifestHash, database.petMemoryDao().readState()?.knowledgeImportHash)
    }

    @Test
    fun exact_marker_and_matching_rows_is_idempotent_without_delete_or_insert() = runBlocking {
        val fixture = fullBackup()
        val importer = RoomLegacyKbImporter(database, fixture.store)
        assertTrue(importer.importVerified(fixture.backup) is LegacyImportResult.Committed)
        val before = sixTableSnapshot()
        sql.execSQL("CREATE TRIGGER fail_exact_note_insert BEFORE INSERT ON knowledge_note BEGIN SELECT RAISE(ABORT, 'note-insert'); END")
        sql.execSQL("CREATE TRIGGER fail_exact_note_delete BEFORE DELETE ON knowledge_note BEGIN SELECT RAISE(ABORT, 'note-delete'); END")
        sql.execSQL("CREATE TRIGGER fail_exact_contact_insert BEFORE INSERT ON contact BEGIN SELECT RAISE(ABORT, 'contact-insert'); END")
        sql.execSQL("CREATE TRIGGER fail_exact_contact_delete BEFORE DELETE ON contact BEGIN SELECT RAISE(ABORT, 'contact-delete'); END")
        sql.execSQL("CREATE TRIGGER fail_exact_log_insert BEFORE INSERT ON chat_log BEGIN SELECT RAISE(ABORT, 'log-insert'); END")
        sql.execSQL("CREATE TRIGGER fail_exact_log_delete BEFORE DELETE ON chat_log BEGIN SELECT RAISE(ABORT, 'log-delete'); END")
        sql.execSQL(
            "CREATE TRIGGER fail_exact_marker_update " +
                "BEFORE UPDATE OF knowledgeImportVersion, knowledgeImportHash, knowledgeImportSchemaVersion ON pet_state " +
                "BEGIN SELECT RAISE(ABORT, 'marker-update'); END"
        )

        val second = importer.importVerified(fixture.backup)

        assertEquals(LegacyImportResult.Committed(fixture.backup.manifest.manifestHash), second)
        assertEquals(before, sixTableSnapshot())
    }

    @Test
    fun partial_or_conflicting_marker_fails_without_any_table_change() = runBlocking {
        val fixture = fullBackup()
        database.petMemoryDao().insertSingleton(PetStateEntity(runtimeVersion = 8, runtimeStateJson = "runtime"))
        val states = listOf(
            Triple<Int?, String?, Int?>(1, null, null),
            Triple(2, fixture.backup.manifest.manifestHash, 1),
            Triple(1, "other-hash", 1),
            Triple(1, fixture.backup.manifest.manifestHash, 2)
        )

        states.forEach { (version, hash, schema) ->
            setMarker(version, hash, schema)
            val before = sixTableSnapshot()

            val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)

            assertEquals(LegacyImportResult.Failed(KnowledgeFailure.RoomMarkerInvalid), result)
            assertEquals(before, sixTableSnapshot())
        }
    }

    @Test
    fun exact_marker_with_mismatched_room_rows_fails_closed_without_repair() = runBlocking {
        val fixture = fullBackup()
        database.petMemoryDao().insertSingleton(PetStateEntity(
            knowledgeImportVersion = 1,
            knowledgeImportHash = fixture.backup.manifest.manifestHash,
            knowledgeImportSchemaVersion = 1
        ))
        database.knowledgeDao().insertNotes(listOf(
            KnowledgeNoteEntity("wrong", "wrong", "wrong", "[]", false, true, 0, 0)
        ))
        val before = sixTableSnapshot()

        val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)

        assertEquals(LegacyImportResult.Failed(KnowledgeFailure.ImportFailed), result)
        assertEquals(before, sixTableSnapshot())
    }

    @Test
    fun nth_note_contact_and_log_insert_failure_rolls_back_all_six_tables_and_marker() = runBlocking {
        val fixture = fullBackup()
        val snapshot = (fixture.store.readVerified(fixture.backup) as LegacyKbReadResult.Success).snapshot
        val mapped = LegacyImportMapping.map(snapshot)
        assertEquals("n2", mapped.notes.getOrNull(1)?.id)
        assertEquals("c2", mapped.contacts.getOrNull(1)?.id)
        assertEquals(1, mapped.logs.getOrNull(1)?.sequence)
        seedAllSixTables()
        val before = sixTableSnapshot()
        val cases = listOf(
            "CREATE TRIGGER fail_target BEFORE INSERT ON knowledge_note WHEN NEW.id='n2' BEGIN SELECT RAISE(ABORT, 'note'); END",
            "CREATE TRIGGER fail_target BEFORE INSERT ON contact WHEN NEW.id='c2' BEGIN SELECT RAISE(ABORT, 'contact'); END",
            "CREATE TRIGGER fail_target BEFORE INSERT ON chat_log WHEN NEW.sequence=1 BEGIN SELECT RAISE(ABORT, 'log'); END"
        )

        cases.forEach { trigger ->
            sql.execSQL(trigger)
            val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)
            assertEquals(LegacyImportResult.Failed(KnowledgeFailure.ImportFailed), result)
            assertEquals(before, sixTableSnapshot())
            sql.execSQL("DROP TRIGGER fail_target")
        }
    }

    @Test
    fun failure_after_each_transaction_checkpoint_rolls_back_all_six_tables_and_marker() = runBlocking {
        val fixture = fullBackup()
        seedAllSixTables()
        val before = sixTableSnapshot()
        val transactional = LegacyImportCheckpoint.values().filterNot { it == LegacyImportCheckpoint.AFTER_TRANSACTION_COMMIT }

        transactional.forEach { target ->
            val importer = RoomLegacyKbImporter(
                database = database,
                backupStore = fixture.store,
                ioDispatcher = Dispatchers.Unconfined,
                faultInjector = LegacyImportFaultInjector { checkpoint ->
                    if (checkpoint == target) throw InjectedFailure()
                },
                foreignKeyChecker = SqliteForeignKeyChecker
            )

            assertEquals(LegacyImportResult.Failed(KnowledgeFailure.ImportFailed), importer.importVerified(fixture.backup))
            assertEquals(target.name, before, sixTableSnapshot())
        }
    }

    @Test
    fun foreign_key_checker_failure_rolls_back_and_leaves_marker_empty() = runBlocking {
        val fixture = fullBackup()
        seedAllSixTables()
        val before = sixTableSnapshot()
        val importer = RoomLegacyKbImporter(
            database,
            fixture.store,
            Dispatchers.Unconfined,
            LegacyImportFaultInjector.NONE,
            ForeignKeyChecker { throw InjectedFailure() }
        )

        val result = importer.importVerified(fixture.backup)

        assertEquals(LegacyImportResult.Failed(KnowledgeFailure.ImportFailed), result)
        assertEquals(before, sixTableSnapshot())
        assertEquals(null, database.petMemoryDao().readState()?.knowledgeImportVersion)
    }

    @Test
    fun backup_changed_after_parse_before_marker_is_rejected_and_rolls_back() = runBlocking {
        val fixture = fullBackup()
        seedAllSixTables()
        val before = sixTableSnapshot()
        val notes = fixture.backup.root.resolve("notes.json")
        val importer = RoomLegacyKbImporter(
            database,
            fixture.store,
            Dispatchers.Unconfined,
            LegacyImportFaultInjector { checkpoint ->
                if (checkpoint == LegacyImportCheckpoint.BEFORE_FINAL_BACKUP_VERIFY) {
                    Files.write(notes, "[]".toByteArray(StandardCharsets.UTF_8))
                }
            },
            SqliteForeignKeyChecker
        )

        val result = importer.importVerified(fixture.backup)

        assertEquals(LegacyImportResult.Failed(KnowledgeFailure.ImportFailed), result)
        assertEquals(before, sixTableSnapshot())
        assertEquals("[]", String(Files.readAllBytes(notes), StandardCharsets.UTF_8))
    }

    @Test
    fun cancellation_before_commit_rolls_back_but_after_commit_preserves_complete_marker() = runBlocking {
        val beforeFixture = fullBackup("before")
        seedAllSixTables()
        val before = sixTableSnapshot()
        val beforeImporter = RoomLegacyKbImporter(
            database,
            beforeFixture.store,
            Dispatchers.Unconfined,
            LegacyImportFaultInjector { checkpoint ->
                if (checkpoint == LegacyImportCheckpoint.BEFORE_MARKER_UPDATE) throw CancellationException("before")
            },
            SqliteForeignKeyChecker
        )

        val beforeCancellation = catchCancellation { beforeImporter.importVerified(beforeFixture.backup) }
        assertEquals("before", beforeCancellation.message)
        assertEquals(before, sixTableSnapshot())

        clearKnowledgeAndMarker()
        val afterFixture = fullBackup("after")
        val afterImporter = RoomLegacyKbImporter(
            database,
            afterFixture.store,
            Dispatchers.Unconfined,
            LegacyImportFaultInjector { checkpoint ->
                if (checkpoint == LegacyImportCheckpoint.AFTER_TRANSACTION_COMMIT) throw CancellationException("after")
            },
            SqliteForeignKeyChecker
        )

        val afterCancellation = catchCancellation { afterImporter.importVerified(afterFixture.backup) }
        assertEquals("after", afterCancellation.message)
        val state = checkNotNull(database.petMemoryDao().readState())
        assertEquals(1, state.knowledgeImportVersion)
        assertEquals(afterFixture.backup.manifest.manifestHash, state.knowledgeImportHash)
    }

    @Test
    fun unverified_or_tampered_backup_fails_before_database_touch() = runBlocking {
        val fixture = fullBackup()
        seedAllSixTables()
        val before = sixTableSnapshot()
        Files.write(fixture.backup.root.resolve("notes.json"), "[]".toByteArray(StandardCharsets.UTF_8))

        val result = RoomLegacyKbImporter(database, fixture.store).importVerified(fixture.backup)

        assertTrue(result is LegacyImportResult.Failed)
        assertEquals(before, sixTableSnapshot())
    }

    private fun fullBackup(suffix: String = "full"): BackupFixture = backup(
        mapOf(
            "notes.json" to """[
                {"id":"n1","title":"T1","content":"C1","tags":["one","one"],"alwaysOn":true,"enabled":false,"updatedAt":11},
                {"id":"n2","title":"T2","content":"C2","tags":[],"alwaysOn":false,"enabled":true,"updatedAt":12}
            ]""".trimIndent(),
            "contacts.json" to """[
                {"id":"c1","name":"Ada","aliases":["A","阿达"],"apps":["pkg.b","pkg.a"],"relationship":"friend","notes":"memo","autoSummary":"sum","updatedAt":21},
                {"id":"c2","name":"Bob","aliases":[],"apps":["pkg.c"],"relationship":"work","notes":"note","autoSummary":"auto","updatedAt":22}
            ]""".trimIndent(),
            "logs/c1.json" to """[
                {"side":"other","text":"hello","ts":31,"app":"pkg.b"},
                {"side":"me","text":"world","ts":32,"app":"pkg.b"}
            ]""".trimIndent(),
            "logs/c1.screen.json" to "[\"other\\u0000hello\",\"me\\u0000world\"]"
        ),
        name = suffix
    )

    private fun backup(
        files: Map<String, String>,
        createSource: Boolean = true,
        name: String = "fixture"
    ): BackupFixture {
        val source = root.resolve("source-$name")
        if (createSource) Files.createDirectories(source)
        files.forEach { (relative, text) ->
            val path = source.resolve(relative)
            Files.createDirectories(path.parent)
            Files.write(path, text.toByteArray(StandardCharsets.UTF_8))
        }
        val store = LegacyBackupStore(root.resolve("backups-$name"))
        val ready = store.createOrReuse(source) as LegacyBackupResult.Ready
        return BackupFixture(store, ready.backup)
    }

    private suspend fun seedProtectedRows() {
        database.petMemoryDao().insertSingleton(PetStateEntity(
            runtimeVersion = 7,
            runtimeStateJson = "runtime",
            recentEventIdsJson = "[\"e\"]",
            recentActionIdsJson = "[\"a\"]",
            pendingReservationsJson = "{}",
            runtimeBatchHash = "batch",
            wipePhase = "PENDING"
        ))
        database.petMemoryDao().insertRecord(PetEventEntity(
            "EVENT", "e1", "CHAT_OBSERVED", null, null, null, "2026-09-24T00:00:00Z", "opaque", "{}"
        ))
        database.knowledgeDao().insertMemoryFacts(listOf(MemoryFactEntity("m1", "profile", "safe", 1, 2)))
    }

    private suspend fun seedAllSixTables() {
        database.knowledgeDao().insertNotes(listOf(
            KnowledgeNoteEntity("old-note", "old", "old", "[]", false, true, 1, 0)
        ))
        database.knowledgeDao().insertContacts(listOf(
            ContactEntity("old-contact", "old", "[]", "[]", "", "", "", "[]", 1, 0)
        ))
        database.knowledgeDao().insertChatLogs(listOf(
            ChatLogEntity("old-log", "old-contact", 0, "other", "old", 1, "pkg")
        ))
        seedProtectedRows()
    }

    private suspend fun clearKnowledgeAndMarker() {
        sql.execSQL("DELETE FROM chat_log")
        sql.execSQL("DELETE FROM contact")
        sql.execSQL("DELETE FROM knowledge_note")
        setMarker(null, null, null)
    }

    private fun setMarker(version: Int?, hash: String?, schema: Int?) {
        sql.execSQL(
            "UPDATE pet_state SET knowledgeImportVersion=?, knowledgeImportHash=?, knowledgeImportSchemaVersion=? WHERE id=1",
            arrayOf(version, hash, schema)
        )
    }

    private suspend fun catchCancellation(block: suspend () -> Unit): CancellationException {
        var caught: CancellationException? = null
        try {
            block()
        } catch (failure: CancellationException) {
            caught = failure
        }
        assertNotNull(caught)
        return checkNotNull(caught)
    }

    private fun sixTableSnapshot(): Map<String, List<List<String?>>> = linkedMapOf(
        "knowledge_note" to queryRows("SELECT * FROM knowledge_note ORDER BY id"),
        "contact" to queryRows("SELECT * FROM contact ORDER BY id"),
        "chat_log" to queryRows("SELECT * FROM chat_log ORDER BY id"),
        "pet_state" to queryRows("SELECT * FROM pet_state ORDER BY id"),
        "pet_event" to queryRows("SELECT * FROM pet_event ORDER BY recordKind,eventOrActionId"),
        "memory_fact" to queryRows("SELECT * FROM memory_fact ORDER BY id")
    )

    private fun queryRows(query: String): List<List<String?>> = buildList {
        sql.query(query).use { cursor ->
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).map { column -> cursor.valueAt(column) })
            }
        }
    }

    private fun Cursor.valueAt(column: Int): String? = when (getType(column)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_BLOB -> getBlob(column).joinToString("") { "%02x".format(it) }
        else -> getString(column)
    }

    private data class BackupFixture(val store: LegacyBackupStore, val backup: VerifiedBackup)
    private class InjectedFailure : RuntimeException()
}
