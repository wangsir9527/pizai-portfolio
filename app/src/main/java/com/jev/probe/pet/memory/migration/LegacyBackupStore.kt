package com.jev.probe.pet.memory.migration

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.name

/** Creates immutable, content-addressed backups below `noBackupFilesDir`. */
class LegacyBackupStore private constructor(
    private val backupsRoot: Path,
    private val faultInjector: BackupFaultInjector,
    private val atomicMover: BackupAtomicMover,
    private val boundedFileReader: BoundedFileReader
) {
    constructor(
        backupsRoot: Path,
        faultInjector: BackupFaultInjector = BackupFaultInjector.NONE,
        atomicMover: BackupAtomicMover = BackupAtomicMover.SYSTEM
    ) : this(backupsRoot, faultInjector, atomicMover, BoundedFileReader())

    internal constructor(
        backupsRoot: Path,
        boundedFileReader: BoundedFileReader
    ) : this(backupsRoot, BackupFaultInjector.NONE, BackupAtomicMover.SYSTEM, boundedFileReader)

    private val lock = Any()
    private val reader = LegacyKbReader(boundedFileReader)

    fun createOrReuse(sourceRoot: Path): LegacyBackupResult = synchronized(lock) {
        if (rootsOverlap(sourceRoot, backupsRoot)) {
            return@synchronized LegacyBackupResult.Failed(
                LegacyMigrationFailure(LegacyMigrationFailureReason.PATH_ESCAPE)
            )
        }
        val sourceRead = reader.read(sourceRoot)
        if (sourceRead is LegacyKbReadResult.Rejected) return@synchronized LegacyBackupResult.Failed(sourceRead.failure)

        val initial = CanonicalManifest.capture(sourceRoot)
        if (initial is ManifestCaptureResult.Rejected) return@synchronized LegacyBackupResult.Failed(initial.failure)
        val manifest = (initial as ManifestCaptureResult.Captured).manifest
        val finalRoot = backupsRoot.resolve(manifest.manifestHash)
        val stagingRoot = backupsRoot.resolve("${manifest.manifestHash}.staging")

        try {
            if (Files.isSymbolicLink(backupsRoot)) {
                return@synchronized LegacyBackupResult.Failed(
                    LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK)
                )
            }
            Files.createDirectories(backupsRoot)
            if (Files.exists(finalRoot, LinkOption.NOFOLLOW_LINKS)) {
                val existing = verifyExpected(finalRoot, manifest)
                if (existing !is BackupVerificationResult.Verified) {
                    return@synchronized LegacyBackupResult.Failed(
                        LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_CONFLICT, finalRoot.name)
                    )
                }
                return@synchronized finishWithSourceCheck(sourceRoot, manifest, existing.backup, reused = true)
            }

            if (Files.exists(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
                val complete = stagingRoot.resolve(COMPLETE_FILE)
                if (Files.isSymbolicLink(stagingRoot)) {
                    return@synchronized conflict(stagingRoot)
                }
                if (Files.exists(complete, LinkOption.NOFOLLOW_LINKS)) {
                    val staged = verifyExpected(stagingRoot, manifest)
                    if (staged is BackupVerificationResult.Verified) {
                        atomicMover.move(stagingRoot, finalRoot)
                        faultInjector.onCheckpoint(BackupCheckpoint.AFTER_ATOMIC_MOVE, null)
                        val published = (verifyExpected(finalRoot, manifest) as? BackupVerificationResult.Verified)?.backup
                            ?: return@synchronized LegacyBackupResult.Failed(
                                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, finalRoot.name)
                            )
                        return@synchronized finishWithSourceCheck(sourceRoot, manifest, published, reused = false)
                    }
                    deleteIncompleteStaging(stagingRoot)
                } else {
                    deleteIncompleteStaging(stagingRoot)
                }
            }

            Files.createDirectory(stagingRoot)
            manifest.entries.forEach { entry ->
                faultInjector.onCheckpoint(BackupCheckpoint.BEFORE_COPY_FILE, entry.relativePath)
                copyEntry(sourceRoot, stagingRoot, entry)
                faultInjector.onCheckpoint(BackupCheckpoint.AFTER_COPY_FILE, entry.relativePath)
            }

            val copied = CanonicalManifest.capture(stagingRoot)
            if (copied !is ManifestCaptureResult.Captured || copied.manifest != manifest) {
                return@synchronized LegacyBackupResult.Failed(
                    LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, stagingRoot.name)
                )
            }
            val decoded = reader.read(stagingRoot)
            if (decoded is LegacyKbReadResult.Rejected) {
                return@synchronized LegacyBackupResult.Failed(decoded.failure)
            }

            faultInjector.onCheckpoint(BackupCheckpoint.BEFORE_COMPLETE_WRITE, null)
            writeComplete(stagingRoot.resolve(COMPLETE_FILE), manifest)
            faultInjector.onCheckpoint(BackupCheckpoint.AFTER_COMPLETE_WRITE, null)
            if (verifyExpected(stagingRoot, manifest) !is BackupVerificationResult.Verified) {
                return@synchronized LegacyBackupResult.Failed(
                    LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, stagingRoot.name)
                )
            }

            faultInjector.onCheckpoint(BackupCheckpoint.BEFORE_ATOMIC_MOVE, null)
            atomicMover.move(stagingRoot, finalRoot)
            faultInjector.onCheckpoint(BackupCheckpoint.AFTER_ATOMIC_MOVE, null)
            val published = (verifyExpected(finalRoot, manifest) as? BackupVerificationResult.Verified)?.backup
                ?: return@synchronized LegacyBackupResult.Failed(
                    LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, finalRoot.name)
                )
            finishWithSourceCheck(sourceRoot, manifest, published, reused = false)
        } catch (_: Exception) {
            val preserved = if (Files.exists(finalRoot, LinkOption.NOFOLLOW_LINKS)) {
                (verifyExpected(finalRoot, manifest) as? BackupVerificationResult.Verified)?.backup
            } else {
                null
            }
            LegacyBackupResult.Failed(
                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_IO),
                preserved
            )
        }
    }

    fun verify(backupRoot: Path): BackupVerificationResult {
        try {
            if (Files.isSymbolicLink(backupRoot)) return verificationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK)
            if (!Files.isDirectory(backupRoot, LinkOption.NOFOLLOW_LINKS)) {
                return verificationFailure(LegacyMigrationFailureReason.BACKUP_INVALID)
            }
            val complete = backupRoot.resolve(COMPLETE_FILE)
            if (Files.isSymbolicLink(complete) || !Files.isRegularFile(complete, LinkOption.NOFOLLOW_LINKS)) {
                return verificationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, COMPLETE_FILE)
            }
            val declared = readComplete(complete) ?: return verificationFailure(
                LegacyMigrationFailureReason.BACKUP_INVALID,
                COMPLETE_FILE
            )
            if (!CanonicalManifest.isCanonical(declared)) {
                return verificationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, COMPLETE_FILE)
            }
            val actual = CanonicalManifest.capture(backupRoot, setOf(COMPLETE_FILE))
            if (actual !is ManifestCaptureResult.Captured || actual.manifest != declared) {
                return verificationFailure(LegacyMigrationFailureReason.BACKUP_INVALID)
            }
            val decoded = reader.readBackupContents(backupRoot, declared)
            if (decoded is LegacyKbReadResult.Rejected) {
                return BackupVerificationResult.Rejected(decoded.failure)
            }
            return BackupVerificationResult.Verified(VerifiedBackup(backupRoot, declared))
        } catch (_: Exception) {
            return verificationFailure(LegacyMigrationFailureReason.BACKUP_INVALID)
        }
    }

    /** The importer-facing read: verification brackets parsing so returned data matches the manifest. */
    fun readVerified(backup: VerifiedBackup): LegacyKbReadResult {
        val verification = verifyExpected(backup.root, backup.manifest)
        if (verification !is BackupVerificationResult.Verified) {
            return LegacyKbReadResult.Rejected(
                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, backup.root.name)
            )
        }
        val parsed = reader.readBackupContents(backup.root, backup.manifest)
        if (parsed is LegacyKbReadResult.Rejected) return parsed
        if (verifyExpected(backup.root, backup.manifest) !is BackupVerificationResult.Verified) {
            return LegacyKbReadResult.Rejected(
                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, backup.root.name)
            )
        }
        return parsed
    }

    /** Deletes only our exact `<sha256>.staging` directories without a valid completion record. */
    fun cleanupIncompleteStaging() = synchronized(lock) {
        if (!Files.isDirectory(backupsRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(backupsRoot)) return@synchronized
        Files.newDirectoryStream(backupsRoot).use { entries ->
            entries.forEach { candidate ->
                if (!STAGING_NAME.matches(candidate.fileName.toString())) return@forEach
                if (Files.isSymbolicLink(candidate) || !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) return@forEach
                if (Files.exists(candidate.resolve(COMPLETE_FILE), LinkOption.NOFOLLOW_LINKS) &&
                    verify(candidate) is BackupVerificationResult.Verified
                ) return@forEach
                deleteIncompleteStaging(candidate)
            }
        }
    }

    private fun finishWithSourceCheck(
        sourceRoot: Path,
        expected: LegacyBackupManifest,
        backup: VerifiedBackup,
        reused: Boolean
    ): LegacyBackupResult {
        faultInjector.onCheckpoint(BackupCheckpoint.BEFORE_SOURCE_RECHECK, null)
        val current = CanonicalManifest.capture(sourceRoot)
        if (current !is ManifestCaptureResult.Captured || current.manifest != expected) {
            return LegacyBackupResult.Failed(
                LegacyMigrationFailure(LegacyMigrationFailureReason.SOURCE_CHANGED),
                backup
            )
        }
        val sourceRead = reader.read(sourceRoot)
        if (sourceRead is LegacyKbReadResult.Rejected) {
            return LegacyBackupResult.Failed(
                LegacyMigrationFailure(LegacyMigrationFailureReason.SOURCE_CHANGED),
                backup
            )
        }
        return LegacyBackupResult.Ready(backup, reused)
    }

    private fun copyEntry(sourceRoot: Path, stagingRoot: Path, entry: LegacyBackupEntry) {
        val sourceAbsoluteRoot = sourceRoot.toAbsolutePath().normalize()
        val source = sourceRoot.resolve(entry.relativePath).toAbsolutePath().normalize()
        if (!source.startsWith(sourceAbsoluteRoot)) throw IllegalStateException("source path escaped")
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw IllegalStateException("source is no longer a regular file")
        }
        val target = stagingRoot.resolve(entry.relativePath)
        Files.createDirectories(target.parent)
        Files.copy(source, target)
        FileChannel.open(target, StandardOpenOption.WRITE).use { it.force(true) }
    }

    private fun rootsOverlap(left: Path, right: Path): Boolean {
        val normalizedLeft = left.toAbsolutePath().normalize()
        val normalizedRight = right.toAbsolutePath().normalize()
        return normalizedLeft == normalizedRight || normalizedLeft.startsWith(normalizedRight) ||
            normalizedRight.startsWith(normalizedLeft)
    }

    private fun writeComplete(path: Path, manifest: LegacyBackupManifest) {
        val bytes = completeJson(manifest).toByteArray(StandardCharsets.UTF_8)
        FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
            var buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
    }

    private fun completeJson(manifest: LegacyBackupManifest): String = buildString {
        append("{\"formatVersion\":").append(manifest.formatVersion)
        append(",\"manifestHash\":").append(JSONObject.quote(manifest.manifestHash))
        append(",\"entries\":[")
        manifest.entries.forEachIndexed { index, entry ->
            if (index > 0) append(',')
            append("{\"relativePath\":").append(JSONObject.quote(entry.relativePath))
            append(",\"size\":").append(entry.size)
            append(",\"sha256\":").append(JSONObject.quote(entry.sha256)).append('}')
        }
        append("]}")
    }

    private fun readComplete(path: Path): LegacyBackupManifest? {
        return try {
            val bytes = boundedFileReader.read(path, MAX_COMPLETE_BYTES)
            LegacyCompleteManifestCodec.decode(bytes, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun verifyExpected(root: Path, expected: LegacyBackupManifest): BackupVerificationResult {
        val verification = verify(root)
        return if (verification is BackupVerificationResult.Verified && verification.backup.manifest == expected) {
            verification
        } else {
            BackupVerificationResult.Rejected(
                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_INVALID, root.name)
            )
        }
    }

    private fun deleteIncompleteStaging(root: Path) {
        val normalizedRoot = root.toAbsolutePath().normalize()
        val normalizedBackups = backupsRoot.toAbsolutePath().normalize()
        if (normalizedRoot.parent != normalizedBackups || !STAGING_NAME.matches(normalizedRoot.fileName.toString())) return
        val paths = ArrayList<Path>()
        Files.walk(root).use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext()) {
                val path = iterator.next()
                if (path != root && Files.isSymbolicLink(path)) return
                paths.add(path)
            }
        }
        paths.sortedByDescending { it.nameCount }.forEach(Files::deleteIfExists)
    }

    private fun conflict(path: Path) = LegacyBackupResult.Failed(
        LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_CONFLICT, path.name)
    )

    private fun verificationFailure(reason: LegacyMigrationFailureReason, path: String? = null) =
        BackupVerificationResult.Rejected(LegacyMigrationFailure(reason, path))

    companion object {
        private const val COMPLETE_FILE = "complete.json"
        private const val MAX_COMPLETE_BYTES = 16 * 1024 * 1024
        private val STAGING_NAME = Regex("[0-9a-f]{64}\\.staging")
    }
}
