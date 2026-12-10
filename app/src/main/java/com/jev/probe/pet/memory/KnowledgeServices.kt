package com.jev.probe.pet.memory

import android.content.Context
import com.jev.probe.capture.CaptureRuntimeFence
import com.jev.probe.capture.CaptureEnablement
import com.jev.probe.capture.CaptureStartupRetryResult
import com.jev.probe.capture.ChatCaptureComposition
import com.jev.probe.capture.KeepAliveControl
import com.jev.probe.capture.retryCaptureStartup as retryCaptureStartupForCurrentService
import com.jev.probe.core.kb.KbStore
import com.jev.probe.pet.integration.chat.MemorySummaryLoader
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.AppDatabaseProvider
import com.jev.probe.pet.memory.db.ProcessAppDatabaseProvider
import com.jev.probe.pet.memory.migration.LegacyBackupStore
import com.jev.probe.pet.memory.migration.LegacyKbReadResult
import com.jev.probe.pet.memory.migration.LegacyKbReader
import com.jev.probe.pet.memory.migration.RoomLegacyKbImporter
import com.jev.probe.settings.ModelSettingsRuntime
import com.jev.probe.settings.AppSettings
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Application-wide composition root. Construction is path-only; SQLite opens lazily on IO. */
class KnowledgeServices private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val paths = KnowledgeStoragePaths.fromDataDir(appContext.applicationInfo.dataDir)
    private val databases = ProcessAppDatabaseProvider(appContext)
    private val legacyRoot = paths.legacyRoot
    private val backupStore = LegacyBackupStore(paths.backupRoot)
    val idGenerator = KnowledgeIdGenerator { UUID.randomUUID().toString().substring(0, 12) }
    private val legacy = LegacyKnowledgeRepository(KbStore.get(legacyRoot))
    private val room = RoomKnowledgeRepository(databases, idGenerator)
    private val importer = VerifiedLegacyImporter { backup ->
        RoomLegacyKbImporter(databases.get(), backupStore).importVerified(backup)
    }
    private val migratingRouter = MigratingKnowledgeRepository(
        legacy = legacy,
        room = room,
        startupProbe = ExistingDatabaseStartupProbe(
            databaseFile = paths.databaseFile,
            legacyRoot = legacyRoot,
            databases = databases,
            roomKnowledge = room
        ),
        migrationComponents = KnowledgeMigrationComponents(legacyRoot, backupStore, importer),
        wipePhaseReader = {
            withContext(Dispatchers.IO) {
                databases.get().petMemoryDao().readState()?.wipePhase ?: WipePhase.NONE.stored
            }
        }
    )
    val router: KnowledgeRouter = migratingRouter
    val petMemory: PetMemoryRepository = RoomPetMemoryRepository(databases)
    val memorySummaries: MemorySummaryLoader = RoomMemoryContextProvider(databases)
    internal val captureFence = CaptureRuntimeFence<ChatCaptureComposition>(
        stopAndJoin = ChatCaptureComposition::stopAndJoin
    )
    private val keepAliveControl = KeepAliveControl(appContext)
    private val captureSettings = AppSettings(appContext)
    internal val captureEnablement = CaptureEnablement(
        persistEnabled = captureSettings::writeCaptureEnabled,
        captureFence = captureFence,
        stopKeepAlive = keepAliveControl::stop,
        ioDispatcher = Dispatchers.IO
    )
    internal val wipeCoordinator = LocalDataWipeCoordinator(
        captureFence = captureFence,
        router = migratingRouter,
        storage = {
            withContext(Dispatchers.IO) { RoomWipeStorage(databases.get()) }
        },
        deleter = OwnedDataTreeDeleter(paths),
        keepAliveStop = { keepAliveControl.stop() },
        wipeModel = {
            withContext(Dispatchers.IO) {
                ModelSettingsRuntime.get(appContext).clearForWipe()
            }
        }
    )

    internal suspend fun retryCaptureStartup(
        mayCompleteStartup: () -> Boolean = { true }
    ): CaptureStartupRetryResult =
        retryCaptureStartupForCurrentService(
            captureFence = captureFence,
            resumePending = wipeCoordinator::resumePending,
            prepareModel = { ModelSettingsRuntime.get(appContext).prepare() },
            onModelCleared = { captureFence.keepBlocked(modelCleared = true) },
            migrate = router::migrateIfNeeded,
            observeMigration = {},
            mayCompleteStartup = mayCompleteStartup
        )

    companion object {
        @Volatile private var instance: KnowledgeServices? = null

        fun get(context: Context): KnowledgeServices = instance ?: synchronized(this) {
            instance ?: KnowledgeServices(context.applicationContext).also { instance = it }
        }

        /** Builds an unopened graph so instrumentation can verify first construction under StrictMode. */
        internal fun unopenedForTest(context: Context): KnowledgeServices =
            KnowledgeServices(context.applicationContext)
    }
}

internal class ExistingDatabaseStartupProbe(
    private val databaseFile: File,
    private val legacyRoot: Path,
    private val databases: AppDatabaseProvider? = null,
    private val roomKnowledge: RoomKnowledgeRepository? = null,
    private val legacyReader: LegacyKbReader = LegacyKbReader(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : KnowledgeStartupProbe {
    override suspend fun inspect(): KnowledgeStartup = withContext(ioDispatcher) {
        val main = databaseFile.toPath().toAbsolutePath().normalize()
        val name = main.fileName.toString()
        val wal = main.resolveSibling("$name-wal")
        val shm = main.resolveSibling("$name-shm")
        if (!safeEvidencePaths(main, wal, shm)) return@withContext roomFailure(KnowledgeFailure.RoomOpenFailed)
        val mainExists = Files.exists(main, LinkOption.NOFOLLOW_LINKS)
        val sidecarExists = listOf(wal, shm).any { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
        if (!mainExists) {
            if (sidecarExists) return@withContext roomFailure(KnowledgeFailure.RoomOpenFailed)
            return@withContext inspectLegacy()
        }

        val provider = databases ?: return@withContext roomFailure(KnowledgeFailure.RoomOpenFailed)
        val room = roomKnowledge ?: return@withContext roomFailure(KnowledgeFailure.RoomOpenFailed)
        val database = try {
            provider.get()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext roomFailure(KnowledgeFailure.RoomOpenFailed)
        }
        inspectOpenedDatabase(database, room)
    }

    private suspend fun inspectOpenedDatabase(
        database: AppDatabase,
        room: RoomKnowledgeRepository
    ): KnowledgeStartup {
        val sqlite = try { database.openHelper.writableDatabase }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return roomFailure(KnowledgeFailure.RoomOpenFailed) }
        if (sqlite.version != SCHEMA_VERSION) return roomFailure(KnowledgeFailure.RoomOpenFailed)
        return try {
            if (!quickCheckClean(database) || !foreignKeysClean(database)) {
                return roomFailure(KnowledgeFailure.RoomIntegrityFailed)
            }
            val state = singletonState(database) ?: return roomFailure(KnowledgeFailure.RoomIntegrityFailed)
            when (val marker = KnowledgeStartupClassifier.classify(state.value, sqlite.version)) {
                KnowledgeMarkerClassification.Unstarted -> inspectLegacy()
                KnowledgeMarkerClassification.Invalid -> roomFailure(KnowledgeFailure.RoomMarkerInvalid)
                KnowledgeMarkerClassification.WipePending -> roomFailure(KnowledgeFailure.WipePending)
                is KnowledgeMarkerClassification.Completed -> {
                    verifyRoomRows(database, room)
                    KnowledgeStartup.Room(marker.manifestHash, marker.schemaVersion)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            roomFailure(KnowledgeFailure.RoomIntegrityFailed)
        }
    }

    /** Null value means no row; a null wrapper means an invalid singleton set. */
    private suspend fun singletonState(database: AppDatabase): OptionalState? {
        val ids = buildList {
            database.openHelper.writableDatabase.query("SELECT id FROM pet_state ORDER BY id").use { cursor ->
                while (cursor.moveToNext()) add(cursor.getInt(0))
            }
        }
        if (ids.isEmpty()) return OptionalState(null)
        if (ids != listOf(1)) return null
        return OptionalState(database.petMemoryDao().readState() ?: return null)
    }

    private suspend fun verifyRoomRows(database: AppDatabase, room: RoomKnowledgeRepository) {
        room.notes()
        val contactIds = room.contacts().map { it.id }.toSet()
        val rows = database.knowledgeDao().allChatLogsInImportOrder()
        if (rows.any { it.contactId !in contactIds }) throw IllegalStateException()
        rows.groupBy { it.contactId }.forEach { (contactId, history) ->
            RoomKnowledgePolicy.decodeLogs(history, contactId)
        }
    }

    private fun quickCheckClean(database: AppDatabase): Boolean {
        val values = buildList {
            database.openHelper.writableDatabase.query("PRAGMA quick_check(1)").use { cursor ->
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
        return values == listOf("ok")
    }

    private fun foreignKeysClean(database: AppDatabase): Boolean =
        database.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { !it.moveToFirst() }

    private fun safeEvidencePaths(main: Path, wal: Path, shm: Path): Boolean {
        val parent = main.parent ?: return false
        if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS) &&
            (Files.isSymbolicLink(parent) || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS))) return false
        return listOf(main, wal, shm).all { path ->
            !Files.exists(path, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isSymbolicLink(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
        }
    }

    private fun inspectLegacy(): KnowledgeStartup = when (val legacy = legacyReader.read(legacyRoot)) {
        is LegacyKbReadResult.Success -> KnowledgeStartup.Legacy
        is LegacyKbReadResult.Rejected -> KnowledgeStartup.Recovery(
            failure = KnowledgeFailure.Legacy(legacy.failure),
            legacyReadable = true,
            legacyWriteAllowed = false
        )
    }

    private fun roomFailure(failure: KnowledgeFailure) = KnowledgeStartup.Recovery(
        failure,
        legacyReadable = false,
        legacyWriteAllowed = false
    )

    private data class OptionalState(val value: com.jev.probe.pet.memory.db.entity.PetStateEntity?)

    private companion object { const val SCHEMA_VERSION = 1 }
}
