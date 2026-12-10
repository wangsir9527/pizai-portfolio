package com.jev.probe.pet.memory.migration

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Strict, side-effect-free decoder for the legacy `filesDir/kb` tree. */
internal class LegacyKbReader(
    private val boundedFileReader: BoundedFileReader = BoundedFileReader(),
    private val maxFileBytes: Int = MAX_LEGACY_FILE_BYTES
) {

    fun read(root: Path): LegacyKbReadResult = readDirectory(root, emptySet(), emptyMap())

    internal fun readBackupContents(root: Path, manifest: LegacyBackupManifest): LegacyKbReadResult =
        readDirectory(
            root = root,
            ignoredRootFiles = setOf(COMPLETE_FILE),
            verifiedSizes = manifest.entries.associate { it.relativePath to it.size }
        )

    private fun readDirectory(
        root: Path,
        ignoredRootFiles: Set<String>,
        verifiedSizes: Map<String, Long>
    ): LegacyKbReadResult {
        try {
            if (Files.isSymbolicLink(root)) return rejected(LegacyMigrationFailureReason.SYMBOLIC_LINK, "")
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return LegacyKbReadResult.Success(EMPTY_SNAPSHOT)
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                return rejected(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, "")
            }

            val layout = inspectLayout(root, ignoredRootFiles)
            if (layout is LayoutResult.Rejected) return LegacyKbReadResult.Rejected(layout.failure)
            layout as LayoutResult.Valid

            val notes = parseNotes(root, root.resolve(NOTES_FILE), verifiedSizes)
            val contacts = parseContacts(root, root.resolve(CONTACTS_FILE), verifiedSizes)
            val contactIds = contacts.map { it.id }.toSet()

            layout.logFiles.keys.firstOrNull { it !in contactIds }?.let {
                return rejected(LegacyMigrationFailureReason.ORPHAN_LOG, "logs/${layout.logFiles.getValue(it).fileName}")
            }
            layout.screenFiles.keys.firstOrNull { it !in contactIds }?.let {
                return rejected(LegacyMigrationFailureReason.ORPHAN_SCREEN, "logs/${layout.screenFiles.getValue(it).fileName}")
            }
            layout.screenFiles.keys.firstOrNull { it !in layout.logFiles }?.let {
                return rejected(LegacyMigrationFailureReason.SCREEN_WITHOUT_LOG, "logs/${layout.screenFiles.getValue(it).fileName}")
            }

            val histories = ArrayList<LegacyContactHistory>()
            contacts.forEach { contact ->
                val logFile = layout.logFiles[contact.id]
                val screenFile = layout.screenFiles[contact.id]
                if (logFile != null || screenFile != null) {
                    val records = if (logFile == null) emptyList() else {
                        parseLog(root, contact.id, logFile, verifiedSizes)
                    }
                    val keys = if (screenFile == null) emptyList() else {
                        parseScreen(root, screenFile, verifiedSizes)
                    }
                    histories += LegacyContactHistory(contact.id, records, keys)
                }
            }
            return LegacyKbReadResult.Success(LegacyKbSnapshot(notes, contacts, histories))
        } catch (failure: ReaderFailure) {
            return LegacyKbReadResult.Rejected(failure.failure)
        } catch (_: Exception) {
            return rejected(LegacyMigrationFailureReason.BACKUP_IO)
        }
    }

    private fun inspectLayout(root: Path, ignoredRootFiles: Set<String>): LayoutResult {
        val rootAbsolute = root.toAbsolutePath().normalize()
        var logsDirectory: Path? = null
        Files.newDirectoryStream(root).use { entries ->
            for (entry in entries) {
                val relative = safeRelative(rootAbsolute, entry) ?: return LayoutResult.Rejected(
                    LegacyMigrationFailure(LegacyMigrationFailureReason.PATH_ESCAPE)
                )
                if (Files.isSymbolicLink(entry)) {
                    return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK, relative))
                }
                when (entry.fileName.toString()) {
                    NOTES_FILE, CONTACTS_FILE -> if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, relative))
                    }
                    LOGS_DIR -> {
                        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                            return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, relative))
                        }
                        logsDirectory = entry
                    }
                    in ignoredRootFiles -> if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, relative))
                    }
                    else -> return LayoutResult.Rejected(unknownArtifact(relative))
                }
            }
        }

        val logs = linkedMapOf<String, Path>()
        val screens = linkedMapOf<String, Path>()
        logsDirectory?.let { directory ->
            Files.newDirectoryStream(directory).use { entries ->
                for (entry in entries) {
                    val relative = safeRelative(rootAbsolute, entry) ?: return LayoutResult.Rejected(
                        LegacyMigrationFailure(LegacyMigrationFailureReason.PATH_ESCAPE)
                    )
                    if (Files.isSymbolicLink(entry)) {
                        return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK, relative))
                    }
                    if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, relative))
                    }
                    val name = entry.fileName.toString()
                    val contactId = when {
                        name.endsWith(SCREEN_SUFFIX) -> name.removeSuffix(SCREEN_SUFFIX)
                        name.endsWith(LOG_SUFFIX) -> name.removeSuffix(LOG_SUFFIX)
                        else -> return LayoutResult.Rejected(unknownArtifact(relative))
                    }
                    if (!LegacyJsonCodec.isLegalContactId(contactId)) {
                        return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.ILLEGAL_CONTACT_ID, relative))
                    }
                    val target = if (name.endsWith(SCREEN_SUFFIX)) screens else logs
                    if (target.put(contactId, entry) != null) {
                        return LayoutResult.Rejected(LegacyMigrationFailure(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, relative))
                    }
                }
            }
        }
        return LayoutResult.Valid(logs, screens)
    }

    private fun parseNotes(root: Path, path: Path, sizes: Map<String, Long>) =
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) emptyList()
        else decode(path) { LegacyJsonCodec.notes(readBytes(root, path, sizes)) }

    private fun parseContacts(root: Path, path: Path, sizes: Map<String, Long>) =
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) emptyList()
        else decode(path) { LegacyJsonCodec.contacts(readBytes(root, path, sizes)) }

    private fun parseLog(
        root: Path,
        contactId: String,
        path: Path,
        sizes: Map<String, Long>
    ): List<LegacyLogRecord> = decode(path) {
        LegacyJsonCodec.log(contactId, readBytes(root, path, sizes))
    }

    private fun parseScreen(root: Path, path: Path, sizes: Map<String, Long>): List<String> =
        decode(path) { LegacyJsonCodec.screen(readBytes(root, path, sizes)) }

    private fun readBytes(root: Path, path: Path, sizes: Map<String, Long>): ByteArray {
        val relative = root.toAbsolutePath().normalize()
            .relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/')
        val bytes = try {
            boundedFileReader.read(
                path = path,
                maxBytes = maxFileBytes,
                expectedSize = sizes[relative]
            )
        } catch (failure: BoundedFileReadException) {
            val reason = when (failure.reason) {
                BoundedFileReadFailure.LIMIT_EXCEEDED -> LegacyMigrationFailureReason.FILE_LIMIT_EXCEEDED
                BoundedFileReadFailure.SIZE_CHANGED -> LegacyMigrationFailureReason.FILE_CHANGED_DURING_READ
            }
            fail(path, reason)
        }
        return bytes
    }

    private inline fun <T> decode(path: Path, block: () -> T): T = try {
        block()
    } catch (failure: LegacyJsonCodecException) {
        fail(path, failure.reason)
    }

    private fun safeRelative(root: Path, child: Path): String? {
        val absolute = child.toAbsolutePath().normalize()
        if (!absolute.startsWith(root)) return null
        return root.relativize(absolute).toString().replace('\\', '/')
    }

    private fun unknownArtifact(relativePath: String): LegacyMigrationFailure {
        val name = relativePath.substringAfterLast('/')
        val reason = if (name.contains(".tmp") || name.contains(".corrupt.")) {
            LegacyMigrationFailureReason.RECOVERY_ARTIFACT_PRESENT
        } else {
            LegacyMigrationFailureReason.UNKNOWN_ARTIFACT
        }
        return LegacyMigrationFailure(reason, relativePath)
    }

    private fun fail(path: Path, reason: LegacyMigrationFailureReason): Nothing =
        throw ReaderFailure(LegacyMigrationFailure(reason, path.fileName.toString()))

    private fun rejected(reason: LegacyMigrationFailureReason, path: String? = null): LegacyKbReadResult.Rejected =
        LegacyKbReadResult.Rejected(LegacyMigrationFailure(reason, path))

    private sealed interface LayoutResult {
        data class Valid(
            val logFiles: Map<String, Path>,
            val screenFiles: Map<String, Path>
        ) : LayoutResult
        data class Rejected(val failure: LegacyMigrationFailure) : LayoutResult
    }

    private class ReaderFailure(val failure: LegacyMigrationFailure) : RuntimeException()

    companion object {
        private const val NOTES_FILE = "notes.json"
        private const val CONTACTS_FILE = "contacts.json"
        private const val LOGS_DIR = "logs"
        private const val LOG_SUFFIX = ".json"
        private const val SCREEN_SUFFIX = ".screen.json"
        private const val COMPLETE_FILE = "complete.json"
        private const val MAX_LEGACY_FILE_BYTES = 16 * 1024 * 1024
        private val EMPTY_SNAPSHOT = LegacyKbSnapshot(emptyList(), emptyList(), emptyList())
    }
}
