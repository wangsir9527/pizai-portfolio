package com.jev.probe.pet.memory

import android.content.Context
import android.os.StrictMode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbStore
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.AppDatabaseProvider
import com.jev.probe.pet.memory.migration.LegacyBackupStore
import com.jev.probe.pet.memory.migration.RoomLegacyKbImporter
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeServicesIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val roots = mutableListOf<File>()
    private val databases = mutableListOf<AppDatabase>()

    @After
    fun tearDown() {
        databases.forEach { runCatching { it.close() } }
        roots.forEach { it.deleteRecursively() }
    }

    @Test
    fun application_entry_points_share_one_router_and_one_composed_memory_graph() {
        val violations = mutableListOf<String>()

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val previous = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .penaltyListener(Executor { it.run() }) { violation ->
                    violations += violation.javaClass.simpleName
                }
                .build())
            try {
                KnowledgeServices.unopenedForTest(context)
            } finally {
                StrictMode.setThreadPolicy(previous)
            }
        }

        val singleton = KnowledgeServices.get(context)
        val second = KnowledgeServices.get(context.applicationContext)

        assertTrue("main-thread disk violations: $violations", violations.isEmpty())
        assertSame(singleton, second)
        assertSame(singleton.router, second.router)
        assertSame(singleton.petMemory, second.petMemory)
        assertSame(singleton.memorySummaries, second.memorySummaries)
        assertSame(singleton.captureFence, second.captureFence)
        assertSame(singleton.wipeCoordinator, second.wipeCoordinator)
        val paths = KnowledgeStoragePaths.fromDataDir(context.applicationInfo.dataDir)
        assertEquals(context.filesDir.toPath().resolve("kb"), paths.legacyRoot)
        assertEquals(context.noBackupFilesDir.toPath().resolve("pet-migration/kb-json-v1"), paths.backupRoot)
    }

    @Test
    fun legacy_json_is_backed_up_imported_and_after_database_restart_only_room_is_read() = runBlocking {
        val root = File(context.cacheDir, "knowledge-e2e-${System.nanoTime()}")
            .also { roots += it; it.mkdirs() }
        val source = File(root, "legacy").toPath()
        val backups = File(root, "backups").toPath()
        val databaseFile = File(root, "pizai-v1.db")
        val legacy = LegacyKnowledgeRepository(KbStore(source, nowMillis = { 100 }), Dispatchers.IO)
        assertTrue(legacy.saveNote(Note("n", "项目", "蓝鸟", tags = listOf("进度"))))
        assertTrue(legacy.saveContact(Contact("c", "小王", aliases = listOf("王总"), apps = listOf("wx"))))
        assertTrue(legacy.appendLog(
            "c", listOf(LogEntry("other", "旧消息", 1, "wx")), screenBatch = true
        ))

        val firstDatabase = fileDatabase(databaseFile)
        val first = graph(firstDatabase, databaseFile, source, backups, legacy)
        val migrated = first.migrateIfNeeded()

        assertTrue(migrated is MigrationResult.Migrated)
        assertEquals(listOf("n"), first.notes().map { it.id })
        assertEquals(listOf("旧消息"), first.recentLog("c", 10).map { it.text })
        assertTrue(Files.walk(backups).use { paths ->
            paths.anyMatch { it.fileName.toString() == "manifest.json" }
        })
        firstDatabase.close()
        databases -= firstDatabase

        Files.write(source.resolve("notes.json"), "[{broken".toByteArray())
        val secondDatabase = fileDatabase(databaseFile)
        val second = graph(secondDatabase, databaseFile, source, backups, legacy)

        assertEquals(MigrationResult.AlreadyRoom, second.migrateIfNeeded())
        assertEquals(listOf("n"), second.notes().map { it.id })
        assertEquals(listOf("c"), second.contacts().map { it.id })
        assertEquals(KnowledgeAvailability.ReadyRoom, second.availability.value)
    }

    private fun graph(
        database: AppDatabase,
        databaseFile: File,
        source: Path,
        backups: Path,
        legacy: KnowledgeRepository
    ): KnowledgeRouter {
        val provider = AppDatabaseProvider { database }
        val room = RoomKnowledgeRepository(
            provider,
            KnowledgeIdGenerator { "generated-${System.nanoTime()}" },
            ioDispatcher = Dispatchers.IO
        )
        val backupStore = LegacyBackupStore(backups)
        return MigratingKnowledgeRepository(
            legacy = legacy,
            room = room,
            startupProbe = ExistingDatabaseStartupProbe(databaseFile, source, provider, room),
            migrationComponents = KnowledgeMigrationComponents(
                source,
                backupStore,
                VerifiedLegacyImporter { verified ->
                    RoomLegacyKbImporter(database, backupStore).importVerified(verified)
                }
            )
        )
    }

    private fun fileDatabase(file: File): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, file.absolutePath).build().also {
            databases += it
        }
}
