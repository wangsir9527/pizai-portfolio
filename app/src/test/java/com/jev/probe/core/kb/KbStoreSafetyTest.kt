package com.jev.probe.core.kb

import com.jev.probe.pet.memory.migration.BoundedFileReader
import com.jev.probe.pet.memory.migration.LegacyKbReadResult
import com.jev.probe.pet.memory.migration.LegacyKbReader
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KbStoreSafetyTest {
    @Test
    fun growing_file_is_rejected_by_bounded_reader_before_decode() {
        val root = Files.createTempDirectory("kb-store-growing")
        Files.write(root.resolve("notes.json"), "[]".toByteArray())
        val bounded = BoundedFileReader(
            sizeProvider = { 2L },
            streamOpener = { ByteArrayInputStream("[]x".toByteArray()) }
        )
        val store = KbStore(root, boundedFileReader = bounded)

        val failure = runCatching { store.notes() }.exceptionOrNull()

        assertTrue(failure is LegacyKbAccessException)
        assertEquals(
            com.jev.probe.pet.memory.migration.LegacyMigrationFailureReason.FILE_CHANGED_DURING_READ,
            (failure as LegacyKbAccessException).sourceFailure?.reason
        )
    }

    @Test
    fun corrupt_legacy_json_keeps_exact_paths_and_bytes_and_rejects_write() {
        val root = Files.createTempDirectory("kb-store-corrupt")
        val notes = root.resolve("notes.json")
        val bytes = "[{broken".toByteArray()
        Files.write(notes, bytes)
        val store = KbStore(root)

        val readFailure = runCatching { store.notes() }.exceptionOrNull()
        val writeFailure = runCatching {
            store.saveNote(Note("n", "title", "content"))
        }.exceptionOrNull()

        assertTrue(readFailure is LegacyKbAccessException)
        assertTrue(writeFailure is LegacyKbAccessException)
        assertArrayEquals(bytes, Files.readAllBytes(notes))
        assertEquals(listOf("notes.json"), Files.list(root).use { stream ->
            stream.map { it.fileName.toString() }.sorted().toList()
        })
    }

    @Test
    fun atomic_move_failure_does_not_overwrite_canonical_in_place() {
        val root = Files.createTempDirectory("kb-store-move")
        val contacts = root.resolve("contacts.json")
        val original = "[]".toByteArray()
        Files.write(contacts, original)
        val store = KbStore(root, atomicMover = LegacyAtomicMover { _, _ ->
            throw IllegalStateException("injected move failure")
        })

        val saved = store.saveContact(Contact("c", "name"))

        assertFalse(saved)
        assertArrayEquals(original, Files.readAllBytes(contacts))
        assertFalse(Files.exists(root.resolve("contacts.json.tmp")))
    }

    @Test
    fun recovery_artifact_created_after_validation_is_never_deleted_as_owned_temp() {
        val root = Files.createTempDirectory("kb-store-racing-temp")
        Files.write(root.resolve("contacts.json"), "[]".toByteArray())
        val recovery = root.resolve("contacts.json.tmp")
        val recoveryBytes = "recovery-evidence".toByteArray()
        val store = KbStore(root, nowMillis = {
            Files.write(recovery, recoveryBytes)
            1L
        })

        val saved = store.saveContact(Contact("c", "name"))

        assertFalse(saved)
        assertTrue(Files.exists(recovery))
        assertArrayEquals(recoveryBytes, Files.readAllBytes(recovery))
    }

    @Test
    fun atomic_mover_that_does_not_publish_target_never_reports_success() {
        val root = Files.createTempDirectory("kb-store-noop-move")
        val contacts = root.resolve("contacts.json")
        val original = "[]".toByteArray()
        Files.write(contacts, original)
        val store = KbStore(root, atomicMover = LegacyAtomicMover { _, _ -> Unit })

        val saved = store.saveContact(Contact("c", "name"))

        assertFalse(saved)
        assertArrayEquals(original, Files.readAllBytes(contacts))
    }

    @Test
    fun save_or_merge_write_failure_never_returns_success_copy() {
        val root = Files.createTempDirectory("kb-store-merge")
        Files.write(root.resolve("contacts.json"), "[]".toByteArray())
        val store = KbStore(root, atomicMover = LegacyAtomicMover { _, _ ->
            throw IllegalStateException("injected move failure")
        })

        val failure = runCatching { store.saveOrMergeContact("小王", "app") }.exceptionOrNull()

        assertTrue(failure is LegacyKbAccessException)
        assertEquals(LegacyKbAccessFailure.WRITE_FAILED, (failure as LegacyKbAccessException).reason)
        assertEquals(emptyList<Contact>(), store.contacts())
    }

    @Test
    fun illegal_contact_id_never_escapes_legacy_root() {
        val root = Files.createTempDirectory("kb-store-path")
        val outside = root.parent.resolve("outside-${root.fileName}.json")
        val bytes = "do-not-delete".toByteArray()
        Files.write(outside, bytes)
        val store = KbStore(root)

        val failure = runCatching {
            store.clearLog("../../${outside.fileName.toString().removeSuffix(".json")}")
        }.exceptionOrNull()

        assertTrue(failure is LegacyKbAccessException)
        assertArrayEquals(bytes, Files.readAllBytes(outside))
    }

    @Test
    fun clear_log_removes_screen_before_log_so_a_log_failure_cannot_leave_orphan_screen() {
        val root = Files.createTempDirectory("kb-store-clear-order")
        Files.write(root.resolve("contacts.json"), "[{\"id\":\"c\",\"name\":\"name\"}]".toByteArray())
        val logs = Files.createDirectories(root.resolve("logs"))
        Files.write(logs.resolve("c.json"), "[]".toByteArray())
        Files.write(logs.resolve("c.screen.json"), "[]".toByteArray())
        val deleted = mutableListOf<String>()
        val store = KbStore(root, fileDeleter = { path ->
            deleted += path.fileName.toString()
            path.fileName.toString() != "c.json"
        })

        val cleared = store.clearLog("c")

        assertFalse(cleared)
        assertEquals(listOf("c.screen.json", "c.json"), deleted)
    }

    @Test
    fun delete_contact_screen_failure_keeps_valid_source_and_retry_completes() {
        val root = contactWithHistory("delete-screen")
        var failOnce = true
        val store = KbStore(root, fileDeleter = { path ->
            if (path.fileName.toString() == "c.screen.json" && failOnce) {
                failOnce = false
                false
            } else Files.deleteIfExists(path)
        })

        assertFalse(store.deleteContact("c"))
        assertValidLegacy(root)
        assertTrue(store.deleteContact("c"))
        assertValidLegacy(root)
        assertTrue(store.contacts().isEmpty())
    }

    @Test
    fun delete_contact_log_failure_keeps_valid_source_and_retry_completes() {
        val root = contactWithHistory("delete-log")
        var failOnce = true
        val store = KbStore(root, fileDeleter = { path ->
            if (path.fileName.toString() == "c.json" && failOnce) {
                failOnce = false
                false
            } else Files.deleteIfExists(path)
        })

        assertFalse(store.deleteContact("c"))
        assertValidLegacy(root)
        assertTrue(store.deleteContact("c"))
        assertValidLegacy(root)
        assertTrue(store.contacts().isEmpty())
    }

    @Test
    fun delete_contact_publish_failure_keeps_valid_source_and_retry_completes() {
        val root = contactWithHistory("delete-publish")
        var failOnce = true
        val store = KbStore(root, atomicMover = LegacyAtomicMover { source, target ->
            if (failOnce) {
                failOnce = false
                throw IllegalStateException("injected publish failure")
            }
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        })

        assertFalse(store.deleteContact("c"))
        assertValidLegacy(root)
        assertTrue(store.deleteContact("c"))
        assertValidLegacy(root)
        assertTrue(store.contacts().isEmpty())
    }

    @Test
    fun invalid_pending_note_and_contact_never_reach_atomic_move() {
        val root = Files.createTempDirectory("kb-store-pending-invalid")
        val notes = root.resolve("notes.json")
        val contacts = root.resolve("contacts.json")
        Files.write(notes, "[]".toByteArray())
        Files.write(contacts, "[]".toByteArray())
        val notesBefore = Files.readAllBytes(notes)
        val contactsBefore = Files.readAllBytes(contacts)
        var moves = 0
        val store = KbStore(root, atomicMover = LegacyAtomicMover { _, _ -> moves++ })

        assertFalse(store.saveNote(Note(" ", "title", "content")))
        assertFalse(store.saveContact(Contact("../outside", "name")))

        assertEquals(0, moves)
        assertArrayEquals(notesBefore, Files.readAllBytes(notes))
        assertArrayEquals(contactsBefore, Files.readAllBytes(contacts))
        assertValidLegacy(root)
    }

    @Test
    fun pending_write_limit_is_inclusive_and_overflow_keeps_canonical_bytes() {
        val root = Files.createTempDirectory("kb-store-pending-boundary")
        val notes = root.resolve("notes.json")
        Files.write(notes, "[]".toByteArray())
        val limit = 256
        val store = KbStore(root, nowMillis = { 0L }, maxFileBytes = limit)
        var lastSavedContentLength = -1
        var lastSavedBytes = Files.readAllBytes(notes)

        for (length in 0..limit) {
            if (!store.saveNote(Note("n", "", "x".repeat(length), updatedAt = 0L))) break
            lastSavedContentLength = length
            lastSavedBytes = Files.readAllBytes(notes)
        }

        assertEquals(limit, lastSavedBytes.size)
        assertFalse(store.saveNote(Note("n", "", "x".repeat(lastSavedContentLength + 1), updatedAt = 0L)))
        assertArrayEquals(lastSavedBytes, Files.readAllBytes(notes))
        assertValidLegacy(root)
    }

    @Test
    fun default_sixteen_mebibyte_write_limit_is_checked_before_move() {
        val root = Files.createTempDirectory("kb-store-pending-default-limit")
        val notes = root.resolve("notes.json")
        val original = "[]".toByteArray()
        Files.write(notes, original)
        var moves = 0
        val store = KbStore(root, atomicMover = LegacyAtomicMover { _, _ -> moves++ })

        val saved = store.saveNote(Note("n", "", "x".repeat(16 * 1024 * 1024), updatedAt = 0L))

        assertFalse(saved)
        assertEquals(0, moves)
        assertArrayEquals(original, Files.readAllBytes(notes))
    }

    @Test
    fun pending_log_is_codec_and_size_checked_before_publish() {
        val root = Files.createTempDirectory("kb-store-pending-log")
        Files.write(root.resolve("contacts.json"), "[{\"id\":\"c\",\"name\":\"name\"}]".toByteArray())
        val logs = Files.createDirectories(root.resolve("logs"))
        val log = logs.resolve("c.json")
        val original = "[]".toByteArray()
        Files.write(log, original)
        var moves = 0
        val store = KbStore(root, maxFileBytes = 256, atomicMover = LegacyAtomicMover { _, _ -> moves++ })

        val saved = store.appendLog("c", listOf(LogEntry("other", "x".repeat(256), 0L, "app")))

        assertFalse(saved)
        assertEquals(0, moves)
        assertArrayEquals(original, Files.readAllBytes(log))
        assertValidLegacy(root)
    }

    @Test
    fun root_symlink_blocks_targeted_read_and_write_without_touching_target() {
        val parent = Files.createTempDirectory("kb-store-root-link")
        val outside = Files.createDirectories(parent.resolve("outside"))
        val notes = outside.resolve("notes.json")
        val original = "[{\"id\":\"outside\"}]".toByteArray()
        Files.write(notes, original)
        val rootLink = parent.resolve("kb")
        Files.createSymbolicLink(rootLink, outside)
        var fileReads = 0
        var moves = 0
        val reader = countingReader { fileReads++ }
        val store = KbStore(rootLink, boundedFileReader = reader, atomicMover = LegacyAtomicMover { _, _ -> moves++ })

        assertTrue(runCatching { store.notes() }.exceptionOrNull() is LegacyKbAccessException)
        assertTrue(runCatching { store.saveNote(Note("n", "t", "c")) }.exceptionOrNull()
            is LegacyKbAccessException)
        assertEquals(0, fileReads)
        assertEquals(0, moves)
        assertArrayEquals(original, Files.readAllBytes(notes))
    }

    @Test
    fun logs_symlink_blocks_targeted_read_delete_and_write_without_touching_target() {
        val parent = Files.createTempDirectory("kb-store-logs-link")
        val root = Files.createDirectories(parent.resolve("kb"))
        val outside = Files.createDirectories(parent.resolve("outside-logs"))
        val log = outside.resolve("c.json")
        val original = "[{\"text\":\"outside\"}]".toByteArray()
        Files.write(log, original)
        Files.createSymbolicLink(root.resolve("logs"), outside)
        var fileReads = 0
        var deletes = 0
        var moves = 0
        val store = KbStore(
            root,
            boundedFileReader = countingReader { fileReads++ },
            fileDeleter = { deletes++; Files.deleteIfExists(it) },
            atomicMover = LegacyAtomicMover { _, _ -> moves++ }
        )

        assertTrue(runCatching { store.recentLog("c", 1) }.exceptionOrNull() is LegacyKbAccessException)
        assertTrue(runCatching { store.clearLog("c") }.exceptionOrNull() is LegacyKbAccessException)
        assertTrue(runCatching {
            store.appendLog("c", listOf(LogEntry("other", "new", 1L, "app")))
        }.exceptionOrNull() is LegacyKbAccessException)
        assertEquals(0, fileReads)
        assertEquals(0, deletes)
        assertEquals(0, moves)
        assertArrayEquals(original, Files.readAllBytes(log))
    }

    @Test
    fun leaf_symlink_blocks_targeted_read_and_delete_without_touching_target() {
        val parent = Files.createTempDirectory("kb-store-leaf-link")
        val root = Files.createDirectories(parent.resolve("kb"))
        val logs = Files.createDirectories(root.resolve("logs"))
        val outside = parent.resolve("outside-log.json")
        val original = "[{\"text\":\"outside\"}]".toByteArray()
        Files.write(outside, original)
        Files.createSymbolicLink(logs.resolve("c.json"), outside)
        var fileReads = 0
        var deletes = 0
        val store = KbStore(
            root,
            boundedFileReader = countingReader { fileReads++ },
            fileDeleter = { deletes++; Files.deleteIfExists(it) }
        )

        assertTrue(runCatching { store.recentLog("c", 1) }.exceptionOrNull() is LegacyKbAccessException)
        assertTrue(runCatching { store.clearLog("c") }.exceptionOrNull() is LegacyKbAccessException)
        assertEquals(0, fileReads)
        assertEquals(0, deletes)
        assertArrayEquals(original, Files.readAllBytes(outside))
    }

    private fun contactWithHistory(name: String): Path {
        val root = Files.createTempDirectory("kb-store-$name")
        Files.write(root.resolve("contacts.json"), "[{\"id\":\"c\",\"name\":\"name\"}]".toByteArray())
        val logs = Files.createDirectories(root.resolve("logs"))
        Files.write(logs.resolve("c.json"), "[{\"text\":\"hello\"}]".toByteArray())
        Files.write(logs.resolve("c.screen.json"), "[\"other\\u0000hello\"]".toByteArray())
        assertValidLegacy(root)
        return root
    }

    private fun assertValidLegacy(root: Path) {
        assertTrue(LegacyKbReader().read(root) is LegacyKbReadResult.Success)
    }

    private fun countingReader(onRead: () -> Unit): BoundedFileReader = BoundedFileReader(
        sizeProvider = { path -> onRead(); Files.size(path) },
        streamOpener = { path -> onRead(); Files.newInputStream(path) }
    )
}
