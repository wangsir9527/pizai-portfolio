package com.jev.probe.pet.memory.migration

import androidx.room.withTransaction
import com.jev.probe.pet.memory.KnowledgeFailure
import com.jev.probe.pet.memory.LegacyImportResult
import com.jev.probe.pet.memory.VerifiedLegacyImporter
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RoomLegacyKbImporter internal constructor(
    private val database: AppDatabase,
    private val backupStore: LegacyBackupStore,
    private val ioDispatcher: CoroutineDispatcher,
    private val faultInjector: LegacyImportFaultInjector,
    private val foreignKeyChecker: ForeignKeyChecker
) : VerifiedLegacyImporter {

    constructor(database: AppDatabase, backupStore: LegacyBackupStore) : this(
        database = database,
        backupStore = backupStore,
        ioDispatcher = Dispatchers.IO,
        faultInjector = LegacyImportFaultInjector.NONE,
        foreignKeyChecker = SqliteForeignKeyChecker
    )

    override suspend fun importVerified(backup: VerifiedBackup): LegacyImportResult =
        withContext(ioDispatcher) {
            try {
                val snapshot = when (val read = backupStore.readVerified(backup)) {
                    is LegacyKbReadResult.Success -> read.snapshot
                    is LegacyKbReadResult.Rejected -> return@withContext LegacyImportResult.Failed(
                        KnowledgeFailure.Legacy(read.failure)
                    )
                }
                val rows = LegacyImportMapping.map(snapshot)
                val knowledgeDao = database.knowledgeDao()
                val petDao = database.petMemoryDao()

                val outcome = database.withTransaction {
                    petDao.insertSingleton(PetStateEntity())
                    val before = petDao.readState() ?: throw LegacyImportInvariantException()
                    val schemaVersion = database.openHelper.writableDatabase.version

                    when (LegacyImportMapping.markerDecision(
                        before,
                        backup.manifest.manifestHash,
                        schemaVersion
                    )) {
                        LegacyImportMarkerDecision.CONFLICT -> ImportOutcome.MarkerConflict
                        LegacyImportMarkerDecision.EXACT -> {
                            LegacyImportMapping.verifyReadback(
                                snapshot,
                                knowledgeDao.notesInLegacyOrder(),
                                knowledgeDao.contactsInLegacyOrder(),
                                knowledgeDao.allChatLogsInImportOrder()
                            )
                            foreignKeyChecker.assertClean(database)
                            verifySameBackupAgain(backup)
                            ImportOutcome.AlreadyCommitted
                        }
                        LegacyImportMarkerDecision.UNSTARTED -> {
                            knowledgeDao.deleteAllChatLogs()
                            checkpoint(LegacyImportCheckpoint.AFTER_DELETE_CHAT_LOGS)
                            knowledgeDao.deleteAllContacts()
                            checkpoint(LegacyImportCheckpoint.AFTER_DELETE_CONTACTS)
                            knowledgeDao.deleteAllNotes()
                            checkpoint(LegacyImportCheckpoint.AFTER_DELETE_NOTES)

                            knowledgeDao.insertNotes(rows.notes)
                            checkpoint(LegacyImportCheckpoint.AFTER_INSERT_NOTES)
                            knowledgeDao.insertContacts(rows.contacts)
                            checkpoint(LegacyImportCheckpoint.AFTER_INSERT_CONTACTS)
                            knowledgeDao.insertChatLogs(rows.logs)
                            checkpoint(LegacyImportCheckpoint.AFTER_INSERT_CHAT_LOGS)

                            LegacyImportMapping.verifyReadback(
                                snapshot,
                                knowledgeDao.notesInLegacyOrder(),
                                knowledgeDao.contactsInLegacyOrder(),
                                knowledgeDao.allChatLogsInImportOrder()
                            )
                            checkpoint(LegacyImportCheckpoint.BEFORE_FOREIGN_KEY_CHECK)
                            foreignKeyChecker.assertClean(database)

                            checkpoint(LegacyImportCheckpoint.BEFORE_FINAL_BACKUP_VERIFY)
                            verifySameBackupAgain(backup)

                            checkpoint(LegacyImportCheckpoint.BEFORE_MARKER_UPDATE)
                            val changed = petDao.updateKnowledgeImport(
                                LegacyImportMapping.KNOWLEDGE_IMPORT_VERSION,
                                backup.manifest.manifestHash,
                                schemaVersion
                            )
                            if (changed != 1) throw LegacyImportInvariantException()
                            val after = petDao.readState() ?: throw LegacyImportInvariantException()
                            LegacyImportMapping.verifyMarkerAndNonImportColumns(
                                before,
                                after,
                                backup.manifest.manifestHash,
                                schemaVersion
                            )
                            checkpoint(LegacyImportCheckpoint.AFTER_MARKER_UPDATE)
                            ImportOutcome.NewlyCommitted
                        }
                    }
                }

                when (outcome) {
                    ImportOutcome.MarkerConflict -> LegacyImportResult.Failed(KnowledgeFailure.RoomMarkerInvalid)
                    ImportOutcome.AlreadyCommitted,
                    ImportOutcome.NewlyCommitted -> {
                        checkpoint(LegacyImportCheckpoint.AFTER_TRANSACTION_COMMIT)
                        LegacyImportResult.Committed(backup.manifest.manifestHash)
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                LegacyImportResult.Failed(KnowledgeFailure.ImportFailed)
            }
        }

    private fun verifySameBackupAgain(backup: VerifiedBackup) {
        val verified = backupStore.verify(backup.root) as? BackupVerificationResult.Verified
            ?: throw LegacyImportInvariantException()
        if (verified.backup.root != backup.root || verified.backup.manifest != backup.manifest) {
            throw LegacyImportInvariantException()
        }
    }

    private suspend fun checkpoint(checkpoint: LegacyImportCheckpoint) {
        faultInjector.onCheckpoint(checkpoint)
    }

    private enum class ImportOutcome { MarkerConflict, AlreadyCommitted, NewlyCommitted }
}

internal enum class LegacyImportCheckpoint {
    AFTER_DELETE_CHAT_LOGS,
    AFTER_DELETE_CONTACTS,
    AFTER_DELETE_NOTES,
    AFTER_INSERT_NOTES,
    AFTER_INSERT_CONTACTS,
    AFTER_INSERT_CHAT_LOGS,
    BEFORE_FOREIGN_KEY_CHECK,
    BEFORE_FINAL_BACKUP_VERIFY,
    BEFORE_MARKER_UPDATE,
    AFTER_MARKER_UPDATE,
    AFTER_TRANSACTION_COMMIT
}

internal fun interface LegacyImportFaultInjector {
    suspend fun onCheckpoint(checkpoint: LegacyImportCheckpoint)

    companion object {
        val NONE = LegacyImportFaultInjector { }
    }
}

internal fun interface ForeignKeyChecker {
    fun assertClean(database: AppDatabase)
}

internal object SqliteForeignKeyChecker : ForeignKeyChecker {
    override fun assertClean(database: AppDatabase) {
        database.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { cursor ->
            if (cursor.moveToFirst()) throw LegacyImportInvariantException()
        }
    }
}
