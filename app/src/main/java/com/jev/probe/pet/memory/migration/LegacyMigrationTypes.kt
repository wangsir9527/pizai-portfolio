package com.jev.probe.pet.memory.migration

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import java.nio.file.Path
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class LegacyMigrationFailureReason {
    MALFORMED_JSON,
    INVALID_JSON_SHAPE,
    INVALID_FIELD_TYPE,
    BLANK_ID,
    DUPLICATE_ID,
    ILLEGAL_CONTACT_ID,
    ORPHAN_LOG,
    ORPHAN_SCREEN,
    SCREEN_WITHOUT_LOG,
    UNKNOWN_ARTIFACT,
    RECOVERY_ARTIFACT_PRESENT,
    LOG_LIMIT_EXCEEDED,
    FILE_LIMIT_EXCEEDED,
    FILE_CHANGED_DURING_READ,
    SYMBOLIC_LINK,
    PATH_ESCAPE,
    SOURCE_CHANGED,
    BACKUP_IO,
    BACKUP_INVALID,
    BACKUP_CONFLICT
}

data class LegacyMigrationFailure(
    val reason: LegacyMigrationFailureReason,
    val relativePath: String? = null
)

data class LegacyLogRecord(
    val id: String,
    val contactId: String,
    val sequence: Int,
    val entry: LogEntry
)

data class LegacyContactHistory(
    val contactId: String,
    val records: List<LegacyLogRecord>,
    val lastScreenKeys: List<String>
)

data class LegacyKbSnapshot(
    val notes: List<Note>,
    val contacts: List<Contact>,
    val histories: List<LegacyContactHistory>
)

sealed interface LegacyKbReadResult {
    data class Success(val snapshot: LegacyKbSnapshot) : LegacyKbReadResult
    data class Rejected(val failure: LegacyMigrationFailure) : LegacyKbReadResult
}

data class LegacyBackupEntry(
    val relativePath: String,
    val size: Long,
    val sha256: String
)

data class LegacyBackupManifest(
    val formatVersion: Int,
    val entries: List<LegacyBackupEntry>,
    val manifestHash: String
)

sealed interface ManifestCaptureResult {
    data class Captured(val manifest: LegacyBackupManifest) : ManifestCaptureResult
    data class Rejected(val failure: LegacyMigrationFailure) : ManifestCaptureResult
}

/** A backup can only be created by [LegacyBackupStore] after a full byte-level verification. */
data class VerifiedBackup internal constructor(
    val root: Path,
    val manifest: LegacyBackupManifest
)

sealed interface BackupVerificationResult {
    data class Verified(val backup: VerifiedBackup) : BackupVerificationResult
    data class Rejected(val failure: LegacyMigrationFailure) : BackupVerificationResult
}

sealed interface LegacyBackupResult {
    data class Ready(val backup: VerifiedBackup, val reused: Boolean) : LegacyBackupResult
    data class Failed(
        val failure: LegacyMigrationFailure,
        val preservedBackup: VerifiedBackup? = null
    ) : LegacyBackupResult
}

enum class BackupCheckpoint {
    BEFORE_COPY_FILE,
    AFTER_COPY_FILE,
    BEFORE_COMPLETE_WRITE,
    AFTER_COMPLETE_WRITE,
    BEFORE_ATOMIC_MOVE,
    AFTER_ATOMIC_MOVE,
    BEFORE_SOURCE_RECHECK
}

fun interface BackupFaultInjector {
    fun onCheckpoint(checkpoint: BackupCheckpoint, relativePath: String?)

    companion object {
        val NONE = BackupFaultInjector { _, _ -> }
    }
}

fun interface BackupAtomicMover {
    fun move(source: Path, target: Path)

    companion object {
        val SYSTEM = BackupAtomicMover { source, target ->
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
