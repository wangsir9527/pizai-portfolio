package com.jev.probe.core.kb

import android.util.Log
import com.jev.probe.pet.memory.migration.BoundedFileReadException
import com.jev.probe.pet.memory.migration.BoundedFileReadFailure
import com.jev.probe.pet.memory.migration.BoundedFileReader
import com.jev.probe.pet.memory.migration.LegacyJsonCodec
import com.jev.probe.pet.memory.migration.LegacyJsonCodecException
import com.jev.probe.pet.memory.migration.LegacyKbReadResult
import com.jev.probe.pet.memory.migration.LegacyKbReader
import com.jev.probe.pet.memory.migration.LegacyMigrationFailure
import com.jev.probe.pet.memory.migration.LegacyMigrationFailureReason
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class KbCounts(val notes: Int, val contacts: Int, val logLines: Int)

internal enum class LegacyKbAccessFailure { SOURCE_DAMAGED, WRITE_FAILED }

internal class LegacyKbAccessException(
    val reason: LegacyKbAccessFailure,
    val sourceFailure: LegacyMigrationFailure? = null
) : IllegalStateException(reason.name)

internal fun interface LegacyAtomicMover {
    fun move(source: Path, target: Path)

    companion object {
        val SYSTEM = LegacyAtomicMover { source, target ->
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/** The only JSON CRUD implementation retained for the pre-migration legacy source. */
class KbStore internal constructor(
    private val rootPath: Path,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val atomicMover: LegacyAtomicMover = LegacyAtomicMover.SYSTEM,
    private val boundedFileReader: BoundedFileReader = BoundedFileReader(),
    private val fileDeleter: (Path) -> Boolean = Files::deleteIfExists,
    private val maxFileBytes: Int = MAX_FILE_BYTES
) {
    private val lock = Any()
    private val notesFile get() = rootPath.resolve(NOTES_FILE)
    private val contactsFile get() = rootPath.resolve(CONTACTS_FILE)
    private fun logFile(contactId: String): Path {
        requireLegalContactId(contactId)
        return rootPath.resolve(LOGS_DIR).resolve("$contactId.json")
    }

    private fun screenFile(contactId: String): Path {
        requireLegalContactId(contactId)
        return rootPath.resolve(LOGS_DIR).resolve("$contactId.screen.json")
    }

    fun notes(): List<Note> = synchronized(lock) { loadNotes() }
    fun note(id: String): Note? = synchronized(lock) { loadNotes().firstOrNull { it.id == id } }

    fun saveNote(note: Note): Boolean = synchronized(lock) {
        validateWholeSourceForWrite()
        val list = loadNotes().toMutableList()
        val index = list.indexOfFirst { it.id == note.id }
        val stamped = note.copy(updatedAt = nowMillis())
        if (index >= 0) list[index] = stamped else list += stamped
        writeNotes(list)
    }

    fun deleteNote(id: String): Boolean = synchronized(lock) {
        validateWholeSourceForWrite()
        val list = loadNotes().toMutableList()
        if (!list.removeAll { it.id == id }) return@synchronized true
        writeNotes(list)
    }

    fun contacts(): List<Contact> = synchronized(lock) { loadContacts() }
    fun contact(id: String): Contact? = synchronized(lock) { loadContacts().firstOrNull { it.id == id } }

    fun saveContact(contact: Contact): Boolean = synchronized(lock) {
        validateWholeSourceForWrite()
        saveContactLocked(contact)
    }

    private fun saveContactLocked(contact: Contact): Boolean {
        val list = loadContacts().toMutableList()
        val index = list.indexOfFirst { it.id == contact.id }
        val stamped = contact.copy(updatedAt = nowMillis())
        if (index >= 0) list[index] = stamped else list += stamped
        return writeContacts(list)
    }

    fun deleteContact(id: String): Boolean = synchronized(lock) {
        validateWholeSourceForWrite()
        val list = loadContacts().toMutableList()
        if (!list.removeAll { it.id == id }) return@synchronized true
        if (!deleteIfPresent(screenFile(id))) return@synchronized false
        if (!deleteIfPresent(logFile(id))) return@synchronized false
        writeContacts(list)
    }

    fun findContact(title: String, app: String): Contact? = synchronized(lock) {
        val wanted = KnowledgeTextNormalizer.normalizeName(title)
        if (wanted.isEmpty()) return@synchronized null
        val hits = loadContacts().filter { contact ->
            KnowledgeTextNormalizer.normalizeName(contact.name) == wanted ||
                contact.aliases.any { KnowledgeTextNormalizer.normalizeName(it) == wanted }
        }
        hits.firstOrNull { app.isNotBlank() && app in it.apps } ?: hits.firstOrNull()
    }

    fun saveOrMergeContact(title: String, app: String): String = synchronized(lock) {
        validateWholeSourceForWrite()
        val display = KnowledgeTextNormalizer.displayName(title)
        if (display.isEmpty()) return@synchronized "当前会话没有标题，存不了"
        val existing = findContact(title, app)
        if (existing == null) {
            val raw = title.trim()
            val aliases = if (display != raw) listOf(raw) else emptyList()
            if (!saveContactLocked(Contact(
                    id = newId(),
                    name = display,
                    aliases = aliases,
                    apps = app.takeIf(String::isNotBlank)?.let(::listOf) ?: emptyList()
                ))) writeFailed()
            return@synchronized "已存为联系人「$display」"
        }
        val apps = if (app.isBlank() || app in existing.apps) existing.apps else existing.apps + app
        val raw = title.trim()
        val known = (listOf(existing.name) + existing.aliases).map(KnowledgeTextNormalizer::normalizeName)
        val aliases = if (raw.isNotEmpty() && KnowledgeTextNormalizer.normalizeName(raw) !in known) {
            existing.aliases + raw
        } else existing.aliases
        if (apps == existing.apps && aliases == existing.aliases) {
            return@synchronized "联系人「${existing.name}」已存在"
        }
        if (!saveContactLocked(existing.copy(apps = apps, aliases = aliases))) writeFailed()
        "已并入联系人「${existing.name}」"
    }

    fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean = true): Boolean =
        synchronized(lock) {
            validateWholeSourceForWrite()
            val current = loadLog(contactId)
            val plan = ScreenBatchMerger.plan(current, loadLastScreen(contactId), entries, screenBatch)
            if (plan.skippedScrollBack || plan.append.isEmpty() && plan.nextLastScreenKeys == null) {
                return@synchronized true
            }
            val next = (current + plan.append).drop(plan.trimHeadCount)
            if (plan.append.isNotEmpty() && !writeLog(contactId, next)) {
                return@synchronized false
            }
            val screenSaved = plan.nextLastScreenKeys?.let {
                writeScreen(contactId, it)
            } ?: true
            screenSaved
        }

    fun recentLog(contactId: String, n: Int): List<LogEntry> = synchronized(lock) {
        if (n <= 0) emptyList() else loadLog(contactId).takeLast(n)
    }

    fun logSize(contactId: String): Int = synchronized(lock) { loadLog(contactId).size }

    fun clearLog(contactId: String): Boolean = synchronized(lock) {
        validateWholeSourceForWrite()
        deleteIfPresent(screenFile(contactId)) && deleteIfPresent(logFile(contactId))
    }

    fun counts(): KbCounts = synchronized(lock) {
        val contacts = loadContacts()
        KbCounts(loadNotes().size, contacts.size, contacts.sumOf { loadLog(it.id).size })
    }

    private fun loadNotes(): List<Note> = readOptional(notesFile)?.let { bytes ->
        decode(notesFile) { LegacyJsonCodec.notes(bytes) }
    } ?: emptyList()

    private fun loadContacts(): List<Contact> = readOptional(contactsFile)?.let { bytes ->
        decode(contactsFile) { LegacyJsonCodec.contacts(bytes) }
    } ?: emptyList()

    private fun loadLog(contactId: String): List<LogEntry> = readOptional(logFile(contactId))?.let { bytes ->
        decode(logFile(contactId)) { LegacyJsonCodec.log(contactId, bytes).map { it.entry } }
    } ?: emptyList()

    private fun loadLastScreen(contactId: String): List<String> =
        readOptional(screenFile(contactId))?.let { bytes ->
            decode(screenFile(contactId)) { LegacyJsonCodec.screen(bytes) }
        } ?: emptyList()

    private fun readOptional(path: Path): ByteArray? {
        val trustedPath = try {
            trustedTarget(path, createParents = false)
        } catch (failure: LegacyKbAccessException) {
            throw failure
        } catch (_: Exception) {
            sourceDamaged(LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_IO, path.fileName.toString()))
        } ?: return null
        if (!Files.exists(trustedPath, LinkOption.NOFOLLOW_LINKS)) {
            if (hasRecoveryArtifact(trustedPath)) sourceDamaged(
                LegacyMigrationFailure(
                    LegacyMigrationFailureReason.RECOVERY_ARTIFACT_PRESENT,
                    trustedPath.fileName.toString()
                )
            )
            return null
        }
        if (Files.isSymbolicLink(trustedPath) || !Files.isRegularFile(trustedPath, LinkOption.NOFOLLOW_LINKS)) {
            sourceDamaged(
                LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK, trustedPath.fileName.toString())
            )
        }
        return try {
            boundedFileReader.read(trustedPath, maxFileBytes)
        } catch (failure: BoundedFileReadException) {
            val reason = when (failure.reason) {
                BoundedFileReadFailure.LIMIT_EXCEEDED -> LegacyMigrationFailureReason.FILE_LIMIT_EXCEEDED
                BoundedFileReadFailure.SIZE_CHANGED -> LegacyMigrationFailureReason.FILE_CHANGED_DURING_READ
            }
            sourceDamaged(LegacyMigrationFailure(reason, trustedPath.fileName.toString()))
        } catch (failure: LegacyKbAccessException) {
            throw failure
        } catch (_: Exception) {
            sourceDamaged(
                LegacyMigrationFailure(LegacyMigrationFailureReason.BACKUP_IO, trustedPath.fileName.toString())
            )
        }
    }

    private inline fun <T> decode(path: Path, block: () -> T): T = try {
        block()
    } catch (failure: LegacyJsonCodecException) {
        sourceDamaged(LegacyMigrationFailure(failure.reason, path.fileName.toString()))
    }

    private fun validateWholeSourceForWrite() {
        when (val result = LegacyKbReader().read(rootPath)) {
            is LegacyKbReadResult.Success -> Unit
            is LegacyKbReadResult.Rejected -> sourceDamaged(result.failure)
        }
    }

    private fun hasRecoveryArtifact(path: Path, excluded: Path? = null): Boolean {
        val parent = path.parent ?: return false
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return false
        val prefix = path.fileName.toString()
        return Files.newDirectoryStream(parent).use { entries ->
            entries.any { candidate ->
                if (candidate == excluded) return@any false
                val name = candidate.fileName.toString()
                name == "$prefix.tmp" || name.startsWith("$prefix.tmp.") || name.startsWith("$prefix.corrupt.")
            }
        }
    }

    private fun writeNotes(list: List<Note>): Boolean =
        writeAtomic(notesFile, notesJson(list), LegacyJsonCodec::notes)

    private fun writeContacts(list: List<Contact>): Boolean =
        writeAtomic(contactsFile, contactsJson(list), LegacyJsonCodec::contacts)

    private fun writeLog(contactId: String, list: List<LogEntry>): Boolean =
        writeAtomic(logFile(contactId), logJson(list)) { LegacyJsonCodec.log(contactId, it) }

    private fun writeScreen(contactId: String, keys: List<String>): Boolean =
        writeAtomic(screenFile(contactId), stringArrayJson(keys), LegacyJsonCodec::screen)

    private fun writeAtomic(path: Path, text: String, validate: (ByteArray) -> Unit): Boolean {
        val expected = text.toByteArray(StandardCharsets.UTF_8)
        if (expected.size > maxFileBytes) return false
        try {
            validate(expected)
        } catch (_: LegacyJsonCodecException) {
            return false
        }
        val trustedPath = try {
            trustedTarget(path, createParents = true) ?: return false
        } catch (failure: LegacyKbAccessException) {
            throw failure
        } catch (_: Exception) {
            return false
        }
        if (Files.exists(trustedPath, LinkOption.NOFOLLOW_LINKS) &&
            (Files.isSymbolicLink(trustedPath) || !Files.isRegularFile(trustedPath, LinkOption.NOFOLLOW_LINKS))) {
            sourceDamaged(
                LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK, trustedPath.fileName.toString())
            )
        }
        val tmp = trustedPath.resolveSibling(trustedPath.fileName.toString() + ".tmp." + UUID.randomUUID())
        var ownsTmp = false
        return try {
            Files.newBufferedWriter(
                tmp,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            ).also { ownsTmp = true }.use { it.write(text) }
            if (hasRecoveryArtifact(trustedPath, excluded = tmp)) return false
            atomicMover.move(tmp, trustedPath)
            targetMatches(trustedPath, expected)
        } catch (_: Exception) {
            safeWarn("stage=legacy_write result=failed")
            false
        } finally {
            if (ownsTmp) runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun targetMatches(path: Path, expected: ByteArray): Boolean {
        return try {
            val trustedPath = trustedTarget(path, createParents = false) ?: return false
            !Files.isSymbolicLink(trustedPath) && Files.isRegularFile(trustedPath, LinkOption.NOFOLLOW_LINKS) &&
                boundedFileReader.read(trustedPath, maxFileBytes).contentEquals(expected)
        } catch (_: Exception) {
            false
        }
    }

    private fun deleteIfPresent(path: Path): Boolean {
        return try {
            val trustedPath = trustedTarget(path, createParents = false) ?: return true
            if (!Files.exists(trustedPath, LinkOption.NOFOLLOW_LINKS)) return true
            if (Files.isSymbolicLink(trustedPath) || !Files.isRegularFile(trustedPath, LinkOption.NOFOLLOW_LINKS)) {
                sourceDamaged(
                    LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK, trustedPath.fileName.toString())
                )
            }
            fileDeleter(trustedPath)
        } catch (failure: LegacyKbAccessException) {
            throw failure
        } catch (_: Exception) {
            false
        }
    }

    /** Resolves only beneath a real, non-symlink legacy root and real relative parent directories. */
    private fun trustedTarget(path: Path, createParents: Boolean): Path? {
        val root = rootPath.toAbsolutePath().normalize()
        val target = path.toAbsolutePath().normalize()
        if (target == root || !target.startsWith(root)) {
            sourceDamaged(LegacyMigrationFailure(LegacyMigrationFailureReason.PATH_ESCAPE))
        }
        if (!ensureTrustedDirectory(root, createParents)) return null
        var current = root
        val relativeParent = root.relativize(target.parent)
        relativeParent.forEach { segment ->
            current = current.resolve(segment)
            if (!ensureTrustedDirectory(current, createParents)) return null
        }
        return target
    }

    private fun ensureTrustedDirectory(path: Path, create: Boolean): Boolean {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!create) return false
            Files.createDirectories(path)
        }
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            sourceDamaged(
                LegacyMigrationFailure(LegacyMigrationFailureReason.SYMBOLIC_LINK, path.fileName?.toString())
            )
        }
        return true
    }

    private fun notesJson(list: List<Note>) = JSONArray().apply {
        list.forEach { note ->
            put(JSONObject()
                .put("id", note.id)
                .put("title", note.title)
                .put("content", note.content)
                .put("tags", JSONArray(note.tags))
                .put("alwaysOn", note.alwaysOn)
                .put("enabled", note.enabled)
                .put("updatedAt", note.updatedAt))
        }
    }.toString()

    private fun contactsJson(list: List<Contact>) = JSONArray().apply {
        list.forEach { contact ->
            put(JSONObject()
                .put("id", contact.id)
                .put("name", contact.name)
                .put("aliases", JSONArray(contact.aliases))
                .put("apps", JSONArray(contact.apps))
                .put("relationship", contact.relationship)
                .put("notes", contact.notes)
                .put("autoSummary", contact.autoSummary)
                .put("updatedAt", contact.updatedAt))
        }
    }.toString()

    private fun logJson(list: List<LogEntry>) = JSONArray().apply {
        list.forEach { entry ->
            put(JSONObject()
                .put("side", entry.side)
                .put("text", entry.text)
                .put("ts", entry.ts)
                .put("app", entry.app))
        }
    }.toString()

    private fun stringArrayJson(values: List<String>) = JSONArray(values).toString()

    private fun sourceDamaged(failure: LegacyMigrationFailure): Nothing =
        throw LegacyKbAccessException(LegacyKbAccessFailure.SOURCE_DAMAGED, failure)

    private fun requireLegalContactId(contactId: String) {
        if (!LegacyJsonCodec.isLegalContactId(contactId)) {
            sourceDamaged(
                LegacyMigrationFailure(LegacyMigrationFailureReason.ILLEGAL_CONTACT_ID, contactId)
            )
        }
    }

    private fun writeFailed(): Nothing = throw LegacyKbAccessException(LegacyKbAccessFailure.WRITE_FAILED)

    private fun safeWarn(message: String) { runCatching { Log.w(TAG, message) } }

    companion object {
        private const val TAG = "JEVASSIST"
        private const val NOTES_FILE = "notes.json"
        private const val CONTACTS_FILE = "contacts.json"
        private const val LOGS_DIR = "logs"
        private const val MAX_FILE_BYTES = 16 * 1024 * 1024
        const val MAX_LOG = 300

        @Volatile private var instance: KbStore? = null

        fun get(rootPath: Path): KbStore = instance ?: synchronized(this) {
            instance ?: KbStore(rootPath).also { instance = it }
        }

        fun newId(): String = UUID.randomUUID().toString().substring(0, 12)
        fun normalizeName(value: String?) = KnowledgeTextNormalizer.normalizeName(value)
        fun displayName(value: String?) = KnowledgeTextNormalizer.displayName(value)
        fun normalizeText(value: String?) = KnowledgeTextNormalizer.normalizeText(value)
    }
}
