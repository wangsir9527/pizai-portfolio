package com.jev.probe.pet.memory

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.capture.CaptureRuntimeFence
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.db.entity.MemoryFactEntity
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import com.jev.probe.security.AndroidKeystoreSecretCodec
import com.jev.probe.security.LegacySecretMigrator
import com.jev.probe.security.SecretId
import com.jev.probe.security.SharedPreferencesLegacySecrets
import com.jev.probe.settings.AndroidModelSettingsFile
import com.jev.probe.settings.AtomicModelSettingsStore
import com.jev.probe.settings.CLEARED_BYTES
import com.jev.probe.settings.EndpointSettings
import com.jev.probe.settings.ModelSettingsLock
import com.jev.probe.settings.SettingsDraft
import com.jev.probe.settings.SettingsSaveResult
import com.jev.probe.settings.StoredModelEndpointProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalDataWipeTest {
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var root: File
    private lateinit var paths: KnowledgeStoragePaths
    private lateinit var prefsName: String
    private lateinit var alias: String
    private lateinit var codec: AndroidKeystoreSecretCodec

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val id = UUID.randomUUID().toString()
        root = File(context.cacheDir, "local-data-wipe-$id").apply { mkdirs() }
        File(root, "files").mkdirs()
        File(root, "no_backup").mkdirs()
        paths = KnowledgeStoragePaths.fromDataDir(root.absolutePath)
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        prefsName = "local_data_wipe_$id"
        alias = "pet_model_secrets_test_$id"
        codec = AndroidKeystoreSecretCodec(alias)
    }

    @After
    fun tearDown() {
        database.close()
        codec.deleteAliasForTest()
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        check(root.canonicalFile.parentFile == context.cacheDir.canonicalFile)
        root.deleteRecursively()
    }

    @Test
    fun fullClearCrossesRoomOwnedTreesAtomicFilePrefsAndKeystoreWithoutRestartingCapture() =
        runBlocking {
            seedRoom()
            paths.legacyRoot.toFile().apply { mkdirs(); resolve("legacy.json").writeText("legacy") }
            paths.backupRoot.toFile().apply { mkdirs(); resolve("backup.json").writeText("backup") }
            paths.databaseValidationRoot.toFile().apply {
                resolve("run-crashed").mkdirs()
                resolve("run-crashed/pizai-v1.db").writeText("validation-main")
                resolve("run-crashed/pizai-v1.db-wal").writeText("validation-wal")
                resolve("run-crashed/pizai-v1.db-shm").writeText("validation-shm")
            }
            val databaseMain = paths.databaseFile.apply { parentFile?.mkdirs(); writeText("main") }
            val databaseWal = File(databaseMain.path + "-wal").apply { writeText("wal") }
            val databaseShm = File(databaseMain.path + "-shm").apply { writeText("shm") }
            val validationNeighbor = File(
                paths.databaseValidationRoot.parent.toFile(),
                ".pizai-schema-check.keep"
            ).apply { writeText("neighbor-validation") }
            val snapshot = File(root, "no_backup/pet-model-settings-v1")
            val neighbor = File(snapshot.path + ".keep").apply { writeText("neighbor") }
            val neighborBefore = neighbor.readBytes()
            val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            assertTrue(prefs.edit()
                .putInt("secret_migration_version", LegacySecretMigrator.TARGET_VERSION)
                .putString("relationship", "private")
                .putString("judge_key", "legacy-should-go")
                .commit())
            val lock = ModelSettingsLock()
            val legacy = SharedPreferencesLegacySecrets(prefs, lock)
            val provider = StoredModelEndpointProvider()
            val modelStore = AtomicModelSettingsStore(
                AndroidModelSettingsFile(snapshot), codec, provider, lock,
                migrationComplete = { true }, ioDispatcher = Dispatchers.Unconfined)
            assertTrue(modelStore.replaceValidated(draft()) is SettingsSaveResult.Saved)
            assertTrue(codec.configuredAliasExists())
            var keepAliveStops = 0
            val storage = RoomWipeStorage(database, Dispatchers.Unconfined)
            val coordinator = LocalDataWipeCoordinator(
                captureFence = CaptureRuntimeFence<Unit>(stopAndJoin = {}),
                inspectPhase = storage::inspectPhaseRaw,
                withExclusiveWipe = { block -> block(KbCounts(1, 1, 1)) },
                inspectStoragePhase = storage::inspectPhaseRaw,
                previewCounts = { counts -> storage.preview(counts) },
                beginWipe = storage::begin,
                completeKnowledgeLayer = storage::completeKnowledgeLayer,
                deleteLegacy = OwnedDataTreeDeleter(
                    paths, ioDispatcher = Dispatchers.Unconfined)::deleteLegacyRoot,
                deleteBackup = OwnedDataTreeDeleter(
                    paths, ioDispatcher = Dispatchers.Unconfined)::deleteBackupRoot,
                deleteDatabaseValidation = OwnedDataTreeDeleter(
                    paths, ioDispatcher = Dispatchers.Unconfined)::deleteDatabaseValidationRoot,
                keepAliveStop = { keepAliveStops++ },
                wipeModel = {
                    modelStore.clearForWipe(
                        legacy,
                        codec::deleteConfiguredAliasForWipe,
                        codec::configuredAliasExists
                    )
                },
                completeSecretLayer = storage::completeSecretLayer
            )

            val result = coordinator.clearAllLocalData()

            assertEquals(
                WipeResult.Completed(
                    WipeIntent.ALL_LOCAL_DATA,
                    LocalDataCounts(1, 1, 1, 1, 1, true),
                    CaptureRecovery.LEFT_STOPPED
                ),
                result
            )
            assertEquals(1, keepAliveStops)
            assertEquals(WipePhase.NONE.stored, storage.inspectPhaseRaw())
            assertEquals(0, database.knowledgeDao().noteCount())
            assertEquals(0, database.knowledgeDao().contactCount())
            assertEquals(0, database.knowledgeDao().chatLogCount())
            assertEquals(0, database.knowledgeDao().memoryFactCount())
            assertEquals(0, database.petMemoryDao().recordCount())
            assertFalse(paths.legacyRoot.toFile().exists())
            assertFalse(paths.backupRoot.toFile().exists())
            assertFalse(paths.databaseValidationRoot.toFile().exists())
            assertEquals("main", databaseMain.readText())
            assertEquals("wal", databaseWal.readText())
            assertEquals("shm", databaseShm.readText())
            assertEquals("neighbor-validation", validationNeighbor.readText())
            assertArrayEquals(CLEARED_BYTES, snapshot.readBytes())
            assertArrayEquals(neighborBefore, neighbor.readBytes())
            assertEquals(mapOf("secret_migration_version" to 1), prefs.all)
            assertFalse(codec.configuredAliasExists())
            assertNull(provider.currentDraft())
        }

    private suspend fun seedRoom() {
        val knowledge = database.knowledgeDao()
        knowledge.insertNotes(listOf(KnowledgeNoteEntity("n", "t", "c", "[]", false, true, 1, 0)))
        knowledge.insertContacts(listOf(ContactEntity("c", "name", "[]", "[]", "", "", "", "[]", 1, 0)))
        knowledge.insertChatLogs(listOf(ChatLogEntity("l", "c", 0, "other", "text", 1, "pkg")))
        knowledge.insertMemoryFacts(listOf(MemoryFactEntity("m", "profile", "summary", 1, 2)))
        database.petMemoryDao().insertSingleton(PetStateEntity(
            runtimeVersion = 1,
            runtimeStateJson = "state",
            recentEventIdsJson = "[]",
            recentActionIdsJson = "[]",
            pendingReservationsJson = "{}",
            runtimeBatchHash = "batch",
            knowledgeImportVersion = 1,
            knowledgeImportHash = "old",
            knowledgeImportSchemaVersion = 1
        ))
        database.petMemoryDao().insertRecord(PetEventEntity(
            "EVENT", "e", "CHAT_OBSERVED", null, null, null,
            "2026-09-25T00:00:00Z", "opaque", "{}"
        ))
    }

    private fun draft() = SettingsDraft(
        judge = EndpointSettings("openrouter", "https://judge.example", "judge"),
        reply = EndpointSettings("openai", "https://reply.example/v1", "reply"),
        vision = EndpointSettings("openai", "https://vision.example/v1", "vision"),
        keys = mapOf(
            SecretId.JUDGE_API_KEY to "judge-secret",
            SecretId.REPLY_API_KEY to "reply-secret",
            SecretId.VISION_API_KEY to "vision-secret"
        )
    )
}
