package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.migration.LegacyBackupStore
import com.jev.probe.pet.memory.migration.LegacyMigrationFailure
import com.jev.probe.pet.memory.migration.VerifiedBackup
import java.nio.file.Path
import kotlinx.coroutines.flow.StateFlow

enum class KnowledgeMode { LEGACY, MIGRATING, ROOM, RECOVERY }

sealed interface KnowledgeFailure {
    data class Legacy(val failure: LegacyMigrationFailure) : KnowledgeFailure
    data object MigrationNotReady : KnowledgeFailure
    data object ImportFailed : KnowledgeFailure
    data object RoomOpenFailed : KnowledgeFailure
    data object RoomMarkerInvalid : KnowledgeFailure
    data object RoomIntegrityFailed : KnowledgeFailure
    data object WipePending : KnowledgeFailure
}

sealed interface KnowledgeAvailability {
    data object Initializing : KnowledgeAvailability
    data object ReadyLegacy : KnowledgeAvailability
    data object Migrating : KnowledgeAvailability
    data object ReadyRoom : KnowledgeAvailability
    data class RecoverableFailure(
        val reason: KnowledgeFailure,
        val legacyReadOnly: Boolean
    ) : KnowledgeAvailability
}

sealed interface MigrationResult {
    data object AlreadyRoom : MigrationResult
    data class Migrated(val manifestHash: String) : MigrationResult
    data class Failed(val reason: KnowledgeFailure) : MigrationResult
}

enum class KnowledgeAccessFailure { RECOVERY_REQUIRED, SOURCE_DAMAGED, WRITE_FAILED, WIPE_PENDING }

class KnowledgeAccessException(
    val reason: KnowledgeAccessFailure,
    val sourceFailure: LegacyMigrationFailure? = null
) :
    IllegalStateException(reason.name)

interface KnowledgeRepository {
    suspend fun notes(): List<Note>
    suspend fun note(id: String): Note?
    suspend fun saveNote(note: Note): Boolean
    suspend fun deleteNote(id: String): Boolean
    suspend fun contacts(): List<Contact>
    suspend fun contact(id: String): Contact?
    suspend fun saveContact(contact: Contact): Boolean
    suspend fun deleteContact(id: String): Boolean
    suspend fun findContact(title: String, appPackage: String): Contact?
    suspend fun saveOrMergeContact(title: String, appPackage: String): String
    suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean): Boolean
    suspend fun recentLog(contactId: String, limit: Int): List<LogEntry>
    suspend fun logSize(contactId: String): Int
    suspend fun clearLog(contactId: String): Boolean
    suspend fun counts(): KbCounts
}

interface KnowledgeRouter : KnowledgeRepository {
    val availability: StateFlow<KnowledgeAvailability>
    suspend fun migrateIfNeeded(): MigrationResult
}

fun interface KnowledgeIdGenerator { fun next(): String }

data class ContextHistorySettings(val enabled: Boolean, val count: Int)

fun interface VerifiedLegacyImporter {
    suspend fun importVerified(backup: VerifiedBackup): LegacyImportResult
}

sealed interface LegacyImportResult {
    data class Committed(val manifestHash: String) : LegacyImportResult
    data class Failed(val reason: KnowledgeFailure) : LegacyImportResult
}

data class KnowledgeMigrationComponents(
    val sourceRoot: Path,
    val backupStore: LegacyBackupStore,
    val importer: VerifiedLegacyImporter
)

fun interface KnowledgeStartupProbe { suspend fun inspect(): KnowledgeStartup }

sealed interface KnowledgeStartup {
    data object Legacy : KnowledgeStartup
    data class Room(val manifestHash: String, val schemaVersion: Int) : KnowledgeStartup
    data class Recovery(
        val failure: KnowledgeFailure,
        val legacyReadable: Boolean,
        val legacyWriteAllowed: Boolean
    ) : KnowledgeStartup
}
