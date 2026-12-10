package com.jev.probe.pet.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.AppDatabaseProvider
import com.jev.probe.pet.memory.db.PetMemoryCorruptionException
import com.jev.probe.pet.memory.db.ProcessAppDatabaseProvider
import com.jev.probe.pet.memory.db.SnapshotDecodeFailure
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeStartupProbeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<AppDatabase>()
    private val roots = mutableListOf<File>()

    @After
    fun tearDown() {
        opened.forEach { runCatching { it.close() } }
        roots.forEach { it.deleteRecursively() }
        AppDatabase.databaseFile(context).parentFile?.deleteRecursively()
    }

    @Test
    fun no_db_evidence_selects_legacy_without_calling_provider_or_creating_parent_directory() = runBlocking {
        val root = testRoot("absent")
        val db = File(root, "missing-parent/pizai-v1.db")
        val legacy = File(root, "kb").toPath()
        var providerCalls = 0
        val provider = AppDatabaseProvider { providerCalls++; error("must not open") }

        val startup = ExistingDatabaseStartupProbe(db, legacy, provider, room(provider)).inspect()

        assertEquals(KnowledgeStartup.Legacy, startup)
        assertEquals(0, providerCalls)
        assertFalse(db.parentFile!!.exists())
    }

    @Test
    fun wal_or_shm_without_main_db_fails_closed_and_preserves_all_bytes() = runBlocking {
        listOf("-wal", "-shm").forEach { suffix ->
            val root = testRoot("orphan-${suffix.drop(1)}")
            val db = File(root, "pizai-v1.db")
            val evidence = File(db.path + suffix)
            evidence.writeBytes(byteArrayOf(1, 2, 3, 4))
            var providerCalls = 0
            val provider = AppDatabaseProvider { providerCalls++; error("must not open") }

            assertEquals(roomOpenFailure(),
                ExistingDatabaseStartupProbe(db, File(root, "kb").toPath(), provider, room(provider)).inspect())
            assertEquals(0, providerCalls)
            assertEquals(listOf<Byte>(1, 2, 3, 4), evidence.readBytes().toList())
            assertFalse(db.exists())
        }
    }

    @Test
    fun symlinked_database_parent_fails_closed_without_following_or_opening() = runBlocking {
        val root = testRoot("parent-symlink")
        val target = File(root, "real-parent").also { it.mkdirs() }
        val linkedParent = File(root, "linked-parent")
        Files.createSymbolicLink(linkedParent.toPath(), target.toPath())
        val evidence = File(target, "pizai-v1.db").also {
            it.writeBytes(byteArrayOf(4, 3, 2, 1))
        }
        var providerCalls = 0
        val provider = AppDatabaseProvider { providerCalls++; error("must not open") }

        assertEquals(roomOpenFailure(), ExistingDatabaseStartupProbe(
            File(linkedParent, "pizai-v1.db"),
            File(root, "kb").toPath(),
            provider,
            room(provider)
        ).inspect())

        assertEquals(0, providerCalls)
        assertEquals(listOf<Byte>(4, 3, 2, 1), evidence.readBytes().toList())
    }

    @Test
    fun unstarted_clean_db_selects_legacy_and_keeps_runtime_columns() = runBlocking {
        val root = testRoot("unstarted")
        val file = File(root, "pizai-v1.db")
        val database = fileDatabase(file)
        database.petMemoryDao().insertSingleton(PetStateEntity(runtimeVersion = 7))
        val provider = AppDatabaseProvider { database }

        val startup = ExistingDatabaseStartupProbe(
            file, File(root, "kb").toPath(), provider, room(provider)
        ).inspect()

        assertEquals(KnowledgeStartup.Legacy, startup)
        assertEquals(7, database.petMemoryDao().readState()?.runtimeVersion)
    }

    @Test
    fun exact_marker_clean_schema_fk_and_rows_selects_room_without_legacy_read() = runBlocking {
        val root = testRoot("complete")
        val file = File(root, "pizai-v1.db")
        val database = fileDatabase(file)
        val hash = "a".repeat(64)
        database.petMemoryDao().insertSingleton(PetStateEntity(
            knowledgeImportVersion = 1,
            knowledgeImportHash = hash,
            knowledgeImportSchemaVersion = 1
        ))
        database.knowledgeDao().insertNotes(listOf(
            KnowledgeNoteEntity("n", "title", "body", "[]", false, true, 1, 0)
        ))
        val legacy = Files.createDirectories(File(root, "kb").toPath())
        Files.write(legacy.resolve("notes.json"), "[{broken".toByteArray())
        val provider = AppDatabaseProvider { database }

        val startup = ExistingDatabaseStartupProbe(file, legacy, provider, room(provider)).inspect()

        assertEquals(KnowledgeStartup.Room(hash, 1), startup)
    }

    @Test
    fun completed_marker_with_foreign_key_violation_fails_room_integrity() = runBlocking {
        val root = testRoot("foreign-key")
        val file = File(root, "pizai-v1.db")
        val database = fileDatabase(file)
        database.petMemoryDao().insertSingleton(PetStateEntity(
            knowledgeImportVersion = 1,
            knowledgeImportHash = "a".repeat(64),
            knowledgeImportSchemaVersion = 1
        ))
        database.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys=OFF")
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO chat_log(id, contactId, sequence, side, text, ts, app) " +
                "VALUES ('orphan-log', 'missing-contact', 0, 'other', 'hello', 1, 'wechat')"
        )
        database.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys=ON")
        val provider = AppDatabaseProvider { database }

        assertEquals(integrityFailure(), ExistingDatabaseStartupProbe(
            file, File(root, "kb").toPath(), provider, room(provider)
        ).inspect())
    }

    @Test
    fun partial_marker_and_wipe_pending_fail_closed() = runBlocking {
        val partialRoot = testRoot("partial")
        val partialFile = File(partialRoot, "pizai-v1.db")
        val partialDb = fileDatabase(partialFile)
        partialDb.petMemoryDao().insertSingleton(PetStateEntity(knowledgeImportVersion = 1))
        val partialProvider = AppDatabaseProvider { partialDb }
        assertEquals(markerFailure(), ExistingDatabaseStartupProbe(
            partialFile, File(partialRoot, "kb").toPath(), partialProvider, room(partialProvider)
        ).inspect())

        val wipeRoot = testRoot("wipe")
        val wipeFile = File(wipeRoot, "pizai-v1.db")
        val wipeDb = fileDatabase(wipeFile)
        wipeDb.petMemoryDao().insertSingleton(PetStateEntity(wipePhase = "FUTURE_PHASE"))
        val wipeProvider = AppDatabaseProvider { wipeDb }
        assertEquals(wipeFailure(), ExistingDatabaseStartupProbe(
            wipeFile, File(wipeRoot, "kb").toPath(), wipeProvider, room(wipeProvider)
        ).inspect())
    }

    @Test
    fun corrupt_sqlite_with_sidecars_is_preserved_and_never_falls_back_to_legacy() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        main.writeBytes(ByteArray(128) { index -> (index * 17).toByte() })
        File(main.path + "-wal").writeBytes(byteArrayOf(7, 6, 5, 4))
        File(main.path + "-shm").writeBytes(byteArrayOf(3, 2, 1, 0))
        val legacy = malformedLegacyRoot("corrupt-sqlite")
        val before = evidenceWithHashes(main)
        var opens = 0
        val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
            opens++
            error("must not open")
        }

        assertEquals(roomOpenFailure(), ExistingDatabaseStartupProbe(
            main, legacy, provider, room(provider)
        ).inspect())
        assertEquals(0, opens)
        assertEquals(
            setOf(main.path, main.path + "-wal", main.path + "-shm"),
            before.keys
        )
        assertEvidenceUnchanged(before, main)
        assertNoValidationWorkspace()
    }

    @Test
    fun future_user_version_with_sidecars_is_preserved_and_never_falls_back_to_legacy() =
        runBlocking {
            val main = AppDatabase.databaseFile(context)
            main.parentFile?.deleteRecursively()
            check(main.parentFile?.mkdirs() == true)
            val v1 = fileDatabase(main)
            v1.close()
            opened -= v1
            SQLiteDatabase.openDatabase(main.path, null, SQLiteDatabase.OPEN_READWRITE).use {
                assertEquals(1, it.version)
                it.version = 2
            }
            File(main.path + "-wal").writeBytes(byteArrayOf(11, 12, 13, 14))
            File(main.path + "-shm").writeBytes(byteArrayOf(21, 22, 23, 24))
            val legacy = malformedLegacyRoot("future-version")
            val before = evidenceWithHashes(main)
            var opens = 0
            val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
                opens++
                error("must not open")
            }

            assertEquals(roomOpenFailure(), ExistingDatabaseStartupProbe(
                main, legacy, provider, room(provider)
            ).inspect())
            assertEquals(0, opens)
            assertEquals(
                setOf(main.path, main.path + "-wal", main.path + "-shm"),
                before.keys
            )
            assertEvidenceUnchanged(before, main)
            assertNoValidationWorkspace()
        }

    @Test
    fun corrupt_pet_state_json_reports_structured_recovery_without_switching_to_legacy_or_writing() =
        runBlocking {
            val root = testRoot("corrupt-pet-state")
            val main = File(root, "pizai-v1.db")
            val database = fileDatabase(main)
            database.openHelper.writableDatabase.execSQL("PRAGMA wal_autocheckpoint=0")
            database.petMemoryDao().insertSingleton(PetStateEntity(
                runtimeVersion = 9,
                runtimeStateJson = "{broken-json",
                recentEventIdsJson = "[]",
                recentActionIdsJson = "[]",
                pendingReservationsJson = "{}",
                runtimeBatchHash = "0".repeat(64),
                knowledgeImportVersion = 1,
                knowledgeImportHash = "a".repeat(64),
                knowledgeImportSchemaVersion = 1
            ))
            val legacy = malformedLegacyRoot("corrupt-pet-state")
            val provider = AppDatabaseProvider { database }
            val before = evidenceWithHashes(main)
            assertEquals(
                setOf(main.path, main.path + "-wal", main.path + "-shm"),
                before.keys
            )

            assertEquals(
                KnowledgeStartup.Room("a".repeat(64), 1),
                ExistingDatabaseStartupProbe(main, legacy, provider, room(provider)).inspect()
            )
            try {
                RoomPetMemoryRepository(database).load()
                throw AssertionError("corrupt pet_state must not be exposed as runtime state")
            } catch (failure: PetMemoryCorruptionException) {
                assertEquals(SnapshotDecodeFailure.CORRUPT_JSON, failure.reason)
            }
            assertEvidenceUnchanged(before, main)
        }

    @Test
    fun finished_marker_with_corrupt_entity_json_never_falls_back_to_legacy() = runBlocking {
        val root = testRoot("bad-row")
        val file = File(root, "pizai-v1.db")
        val database = fileDatabase(file)
        database.petMemoryDao().insertSingleton(PetStateEntity(
            knowledgeImportVersion = 1,
            knowledgeImportHash = "a".repeat(64),
            knowledgeImportSchemaVersion = 1
        ))
        database.knowledgeDao().insertNotes(listOf(
            KnowledgeNoteEntity("n", "title", "body", "{}", false, true, 1, 0)
        ))
        val legacy = Files.createDirectories(File(root, "kb").toPath())
        Files.write(legacy.resolve("notes.json"), "[]".toByteArray())
        val provider = AppDatabaseProvider { database }

        assertEquals(integrityFailure(),
            ExistingDatabaseStartupProbe(file, legacy, provider, room(provider)).inspect())
    }

    @Test
    fun process_provider_opens_once_on_io_and_returns_same_database_to_concurrent_callers() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        opened += database
        val calls = AtomicInteger()
        var openedOnMain = true
        val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
            calls.incrementAndGet()
            openedOnMain = Looper.myLooper() == Looper.getMainLooper()
            Thread.sleep(20)
            database
        }

        val results = coroutineScope { List(12) { async { provider.get() } }.awaitAll() }

        assertEquals(1, calls.get())
        assertTrue(results.all { it === database })
        assertSame(database, provider.get())
        assertFalse(openedOnMain)
    }

    @Test
    fun process_provider_rejects_orphan_sidecar_without_opening_or_changing_evidence() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        val wal = File(main.path + "-wal").also { it.writeBytes(byteArrayOf(7, 6, 5)) }
        var opens = 0
        val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
            opens++
            error("must not open")
        }

        assertThrows(IllegalStateException::class.java) { runBlocking { provider.get() } }
        assertEquals(0, opens)
        assertFalse(main.exists())
        assertEquals(listOf<Byte>(7, 6, 5), wal.readBytes().toList())
    }

    @Test
    fun process_provider_rejects_symlinked_database_parent_without_touching_target() = runBlocking {
        val parent = AppDatabase.databaseFile(context).parentFile!!
        parent.deleteRecursively()
        val target = testRoot("provider-parent-target")
        val evidence = File(target, "pizai-v1.db").also { it.writeBytes(byteArrayOf(4, 2, 4, 2)) }
        try {
            Files.createSymbolicLink(parent.toPath(), target.toPath())
        } catch (unsupported: Exception) {
            Assume.assumeNoException("symbolic links unavailable", unsupported)
        }
        try {
            var opens = 0
            val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
                opens++
                error("must not open")
            }

            assertThrows(IllegalStateException::class.java) { runBlocking { provider.get() } }
            assertEquals(0, opens)
            assertEquals(listOf<Byte>(4, 2, 4, 2), evidence.readBytes().toList())
        } finally {
            Files.deleteIfExists(parent.toPath())
        }
    }

    @Test
    fun process_provider_rejects_empty_or_invalid_main_before_opener_and_preserves_bytes() = runBlocking {
        listOf(byteArrayOf(), "not a sqlite database".toByteArray()).forEach { evidence ->
            val main = AppDatabase.databaseFile(context)
            main.parentFile?.deleteRecursively()
            check(main.parentFile?.mkdirs() == true)
            main.writeBytes(evidence)
            var opens = 0
            val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
                opens++
                error("must not open")
            }

            assertThrows(IllegalStateException::class.java) { runBlocking { provider.get() } }
            assertEquals(0, opens)
            assertTrue(evidence.contentEquals(main.readBytes()))
            assertFalse(File(main.path + "-wal").exists())
            assertFalse(File(main.path + "-shm").exists())
        }
    }

    @Test
    fun process_provider_rejects_valid_but_unstarted_sqlite_before_opener_and_preserves_bytes() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        SQLiteDatabase.openOrCreateDatabase(main, null).use { database ->
            assertEquals(0, database.version)
        }
        val before = main.readBytes()
        var opens = 0
        val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
            opens++
            error("must not open")
        }

        assertThrows(IllegalStateException::class.java) { runBlocking { provider.get() } }
        assertEquals(0, opens)
        assertTrue(before.contentEquals(main.readBytes()))
        assertFalse(File(main.path + "-wal").exists())
        assertFalse(File(main.path + "-shm").exists())
    }

    @Test
    fun process_provider_rejects_non_room_v1_sqlite_without_changing_any_evidence() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        SQLiteDatabase.openOrCreateDatabase(main, null).use { database ->
            database.version = 1
            database.execSQL("CREATE TABLE unrelated(id INTEGER PRIMARY KEY)")
        }
        val before = evidence(main)
        var opens = 0
        val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
            opens++
            error("must not open")
        }

        assertThrows(IllegalStateException::class.java) { runBlocking { provider.get() } }
        assertEquals(0, opens)
        val after = evidence(main)
        assertEquals(before.keys, after.keys)
        before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
        assertNoValidationWorkspace()
    }

    @Test
    fun startup_rejects_spoofed_identity_with_incomplete_schema_without_changing_evidence() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        val complete = fileDatabase(main)
        complete.close()
        opened -= complete
        SQLiteDatabase.openOrCreateDatabase(main, null).use { sqlite ->
            sqlite.execSQL("DROP TABLE knowledge_note")
        }
        val before = evidence(main)
        val legacy = Files.createDirectories(testRoot("spoof-legacy").toPath().resolve("kb"))
        Files.write(legacy.resolve("notes.json"), "[{broken".toByteArray())
        val provider = ProcessAppDatabaseProvider(context)

        assertEquals(roomOpenFailure(), ExistingDatabaseStartupProbe(
            main, legacy, provider, room(provider)
        ).inspect())
        val after = evidence(main)
        assertEquals(before.keys, after.keys)
        before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
        assertNoValidationWorkspace()
    }

    @Test
    fun startup_rejects_complete_schema_with_wrong_identity_without_changing_evidence() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        val complete = fileDatabase(main)
        complete.close()
        opened -= complete
        SQLiteDatabase.openOrCreateDatabase(main, null).use { sqlite ->
            sqlite.execSQL("UPDATE room_master_table SET identity_hash='wrong' WHERE id=42")
        }
        val before = evidence(main)
        val provider = ProcessAppDatabaseProvider(context)

        assertEquals(roomOpenFailure(), ExistingDatabaseStartupProbe(
            main, testRoot("wrong-identity-legacy").toPath().resolve("kb"), provider, room(provider)
        ).inspect())
        val after = evidence(main)
        assertEquals(before.keys, after.keys)
        before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
        assertNoValidationWorkspace()
    }

    @Test
    fun process_provider_accepts_complete_room_v1_schema_held_in_wal() = runBlocking {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        val source = Room.databaseBuilder(context, AppDatabase::class.java, main.absolutePath)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        opened += source
        try {
            source.openHelper.writableDatabase.execSQL("PRAGMA wal_autocheckpoint=0")
            source.petMemoryDao().insertSingleton(PetStateEntity(runtimeVersion = 1))
            val mainBytes = main.readBytes()
            val wal = File(main.path + "-wal")
            assertEquals(0, ByteBuffer.wrap(mainBytes, 60, Int.SIZE_BYTES).int)
            assertFalse(mainBytes.containsAscii("room_master_table"))
            assertTrue(wal.exists())
            assertTrue(wal.readBytes().containsAscii("room_master_table"))
            val before = evidence(main)
            val openedDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            opened += openedDatabase
            var opens = 0
            val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
                opens++
                openedDatabase
            }

            assertSame(openedDatabase, provider.get())
            assertEquals(1, opens)
            assertNoValidationWorkspace()
            val after = evidence(main)
            assertEquals(before.keys, after.keys)
            before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
        } finally {
            source.close()
        }
    }

    @Test
    fun process_provider_removes_stale_validation_copy_before_opener_and_preserves_database() =
        runBlocking {
            val main = prepareProviderDatabase()
            val before = evidence(main)
            val validationRoot = providerPaths().databaseValidationRoot
            Files.createDirectories(validationRoot.resolve("run-crashed"))
            Files.copy(main.toPath(), validationRoot.resolve("run-crashed/pizai-v1.db"))
            Files.write(validationRoot.resolve("run-crashed/pizai-v1.db-wal"), byteArrayOf(4, 5))
            Files.write(validationRoot.resolve("run-crashed/pizai-v1.db-shm"), byteArrayOf(6, 7))
            val openedDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            opened += openedDatabase
            var opens = 0
            val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
                opens++
                openedDatabase
            }

            assertSame(openedDatabase, provider.get())

            assertEquals(1, opens)
            assertFalse(Files.exists(validationRoot))
            val after = evidence(main)
            assertEquals(before.keys, after.keys)
            before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
        }

    @Test
    fun process_provider_open_failure_removes_validation_workspace_and_preserves_database() =
        runBlocking {
            val main = prepareProviderDatabase()
            val before = evidence(main)
            val validationRoot = providerPaths().databaseValidationRoot
            val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) {
                error("opener failed")
            }

            assertThrows(IllegalStateException::class.java) { runBlocking { provider.get() } }

            assertFalse(Files.exists(validationRoot))
            val after = evidence(main)
            assertEquals(before.keys, after.keys)
            before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
        }

    @Test
    fun validation_root_symlink_never_touches_external_target_or_database_neighbor() = runBlocking {
        val main = prepareProviderDatabase()
        val before = evidence(main)
        val paths = providerPaths()
        val outside = testRoot("validation-link-target")
        val sentinel = File(outside, "sentinel.bin").also { it.writeBytes(byteArrayOf(8, 6, 4, 2)) }
        val neighbor = File(main.parentFile, ".pizai-schema-check.keep")
            .also { it.writeBytes(byteArrayOf(9, 7, 5, 3)) }
        try {
            Files.createSymbolicLink(paths.databaseValidationRoot, outside.toPath())
        } catch (unsupported: Exception) {
            Assume.assumeNoException("symbolic links unavailable", unsupported)
        }
        val openedDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        opened += openedDatabase
        val provider = ProcessAppDatabaseProvider(context, Dispatchers.IO) { openedDatabase }

        assertSame(openedDatabase, provider.get())

        assertFalse(Files.exists(paths.databaseValidationRoot))
        assertEquals(listOf<Byte>(8, 6, 4, 2), sentinel.readBytes().toList())
        assertEquals(listOf<Byte>(9, 7, 5, 3), neighbor.readBytes().toList())
        val after = evidence(main)
        assertEquals(before.keys, after.keys)
        before.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(after.getValue(path))) }
    }

    private fun room(provider: AppDatabaseProvider) = RoomKnowledgeRepository(
        provider,
        KnowledgeIdGenerator { "id" },
        ioDispatcher = Dispatchers.IO
    )

    private fun fileDatabase(file: File): AppDatabase {
        file.parentFile?.mkdirs()
        return Room.databaseBuilder(context, AppDatabase::class.java, file.absolutePath).build().also {
            opened += it
            it.openHelper.writableDatabase
        }
    }

    private fun prepareProviderDatabase(): File {
        val main = AppDatabase.databaseFile(context)
        main.parentFile?.deleteRecursively()
        check(main.parentFile?.mkdirs() == true)
        val complete = fileDatabase(main)
        complete.close()
        opened -= complete
        return main
    }

    private fun providerPaths(): KnowledgeStoragePaths =
        KnowledgeStoragePaths.fromDataDir(context.applicationInfo.dataDir)

    private fun testRoot(name: String): File = File(context.cacheDir,
        "startup-$name-${System.nanoTime()}").also { roots += it; it.mkdirs() }

    private fun evidence(main: File): Map<String, ByteArray> =
        listOf(main, File(main.path + "-wal"), File(main.path + "-shm"))
            .filter(File::exists)
            .associate { it.path to it.readBytes() }

    private fun evidenceWithHashes(main: File): Map<String, FileEvidence> =
        evidence(main).mapValues { (_, bytes) ->
            FileEvidence(bytes, MessageDigest.getInstance("SHA-256").digest(bytes).toHex())
        }

    private fun assertEvidenceUnchanged(before: Map<String, FileEvidence>, main: File) {
        val after = evidenceWithHashes(main)
        assertEquals(before.keys, after.keys)
        before.forEach { (path, expected) ->
            val actual = after.getValue(path)
            assertEquals(expected.sha256, actual.sha256)
            assertTrue(expected.bytes.contentEquals(actual.bytes))
        }
    }

    private fun malformedLegacyRoot(name: String) =
        Files.createDirectories(testRoot("$name-legacy").toPath().resolve("kb")).also {
            Files.write(it.resolve("notes.json"), "[{broken".toByteArray())
        }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun ByteArray.containsAscii(value: String): Boolean =
        String(this, Charsets.ISO_8859_1).contains(value)

    private fun assertNoValidationWorkspace() {
        val paths = providerPaths()
        assertFalse(Files.exists(paths.databaseValidationRoot))
        assertTrue(paths.databaseFile.parentFile!!.listFiles().orEmpty().none {
            it.name.startsWith(".pizai-schema-check-")
        })
    }

    private fun roomOpenFailure() = KnowledgeStartup.Recovery(
        KnowledgeFailure.RoomOpenFailed, legacyReadable = false, legacyWriteAllowed = false)
    private fun markerFailure() = KnowledgeStartup.Recovery(
        KnowledgeFailure.RoomMarkerInvalid, legacyReadable = false, legacyWriteAllowed = false)
    private fun integrityFailure() = KnowledgeStartup.Recovery(
        KnowledgeFailure.RoomIntegrityFailed, legacyReadable = false, legacyWriteAllowed = false)
    private fun wipeFailure() = KnowledgeStartup.Recovery(
        KnowledgeFailure.WipePending, legacyReadable = false, legacyWriteAllowed = false)

    private data class FileEvidence(val bytes: ByteArray, val sha256: String)
}
