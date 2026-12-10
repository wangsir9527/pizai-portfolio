package com.jev.probe.pet.memory.migration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class LegacyBackupStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun manifest_is_identical_under_different_creation_order_and_uses_length_prefixed_hash() {
        val first = newRoot("manifest-first")
        write(first, "contacts.json", "[]")
        write(first, "logs/c.json", "[]")
        write(first, "notes.json", "[]")
        val second = newRoot("manifest-second")
        write(second, "notes.json", "[]")
        write(second, "logs/c.json", "[]")
        write(second, "contacts.json", "[]")

        val firstManifest = CanonicalManifest.capture(first).captured()
        val secondManifest = CanonicalManifest.capture(second).captured()

        assertEquals(firstManifest, secondManifest)
        assertEquals(listOf("contacts.json", "logs/c.json", "notes.json"), firstManifest.entries.map { it.relativePath })
        assertEquals("761681659b10bdb95768029dbe4ad28addf02f93d841213be3fcb27067e2e2e0", firstManifest.manifestHash)
    }

    @Test
    fun same_count_but_changed_text_or_contact_assignment_changes_manifest() {
        val original = validSource("manifest-original", "c1", "hello")
        val changedText = validSource("manifest-text", "c1", "hullo")
        val changedContact = validSource("manifest-contact", "c2", "hello")

        val originalHash = CanonicalManifest.capture(original).captured().manifestHash

        assertNotEquals(originalHash, CanonicalManifest.capture(changedText).captured().manifestHash)
        assertNotEquals(originalHash, CanonicalManifest.capture(changedContact).captured().manifestHash)
    }

    @Test
    fun copy_complete_write_and_atomic_move_faults_never_publish_partial_final() {
        val source = validSource("fault-source", "c", "hello")
        val original = sourceState(source)
        val checkpoints = listOf(
            BackupCheckpoint.BEFORE_COPY_FILE,
            BackupCheckpoint.AFTER_COPY_FILE,
            BackupCheckpoint.BEFORE_COMPLETE_WRITE,
            BackupCheckpoint.BEFORE_ATOMIC_MOVE
        )

        checkpoints.forEach { checkpoint ->
            val backupRoot = newRoot("fault-${checkpoint.name}")
            val store = LegacyBackupStore(backupRoot, BackupFaultInjector { actual, _ ->
                if (actual == checkpoint) throw InjectedBackupFault()
            })

            val result = store.createOrReuse(source)

            assertTrue("$checkpoint must fail", result is LegacyBackupResult.Failed)
            assertEquals(original, sourceState(source))
            assertTrue(finalDirectories(backupRoot).isEmpty())
        }
    }

    @Test
    fun fault_after_atomic_move_leaves_a_fully_verified_final() {
        val source = validSource("after-move-source", "c", "hello")
        val backupRoot = newRoot("after-move-backups")
        val store = LegacyBackupStore(backupRoot, BackupFaultInjector { actual, _ ->
            if (actual == BackupCheckpoint.AFTER_ATOMIC_MOVE) throw InjectedBackupFault()
        })

        val result = store.createOrReuse(source) as LegacyBackupResult.Failed

        assertEquals(LegacyMigrationFailureReason.BACKUP_IO, result.failure.reason)
        val preserved = assertNotNull(result.preservedBackup).let { result.preservedBackup!! }
        assertTrue(store.verify(preserved.root) is BackupVerificationResult.Verified)
        assertEquals(1, finalDirectories(backupRoot).size)
    }

    @Test
    fun unsupported_atomic_move_fails_closed_without_non_atomic_fallback() {
        val source = validSource("atomic-unsupported-source", "c", "hello")
        val backupRoot = newRoot("atomic-unsupported-backups")
        val store = LegacyBackupStore(
            backupsRoot = backupRoot,
            atomicMover = BackupAtomicMover { from, to ->
                throw AtomicMoveNotSupportedException(from.toString(), to.toString(), "injected")
            }
        )

        val failure = store.createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.BACKUP_IO, failure.failure.reason)
        assertTrue(finalDirectories(backupRoot).isEmpty())
        assertEquals(1, Files.list(backupRoot).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".staging") }.count()
        })
    }

    @Test
    fun valid_existing_backup_is_reused_but_tampered_target_is_preserved_and_rejected() {
        val source = validSource("reuse-source", "c", "hello")
        val backupRoot = newRoot("reuse-backups")
        val store = LegacyBackupStore(backupRoot)
        val first = store.createOrReuse(source).ready()

        val reused = store.createOrReuse(source).ready()

        assertFalse(first.reused)
        assertTrue(reused.reused)
        assertEquals(first.backup, reused.backup)

        val tamperedFile = first.backup.root.resolve("notes.json")
        Files.write(tamperedFile, "tampered".toByteArray(StandardCharsets.UTF_8))
        val tamperedBytes = Files.readAllBytes(tamperedFile)

        val conflict = store.createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.BACKUP_CONFLICT, conflict.failure.reason)
        assertTrue(tamperedBytes.contentEquals(Files.readAllBytes(tamperedFile)))
    }

    @Test
    fun verified_backup_read_reverifies_legal_tamper_extra_file_and_completion_record() {
        val mutations = listOf<Pair<String, (VerifiedBackup) -> Unit>>(
            "legal-content" to { backup ->
                write(backup.root, "notes.json", "[{\"id\":\"changed\",\"title\":\"still valid\"}]")
            },
            "extra-file" to { backup -> write(backup.root, "extra.bin", "evidence") },
            "completion" to { backup ->
                val complete = backup.root.resolve("complete.json")
                Files.write(complete, (String(Files.readAllBytes(complete), StandardCharsets.UTF_8) + " trailing")
                    .toByteArray(StandardCharsets.UTF_8))
            }
        )

        mutations.forEach { (name, mutate) ->
            val source = validSource("verified-read-source-$name", "c", "hello")
            val backupRoot = newRoot("verified-read-backups-$name")
            val store = LegacyBackupStore(backupRoot)
            val backup = store.createOrReuse(source).ready().backup
            mutate(backup)
            val before = sourceState(backup.root)

            val result = store.readVerified(backup)

            assertTrue("$name should be rejected", result is LegacyKbReadResult.Rejected)
            assertEquals(before, sourceState(backup.root))
        }
    }

    @Test
    fun existing_backup_with_an_extra_file_is_preserved_and_rejected() {
        val source = validSource("extra-source", "c", "hello")
        val backupRoot = newRoot("extra-backups")
        val store = LegacyBackupStore(backupRoot)
        val backup = store.createOrReuse(source).ready().backup
        write(backup.root, "extra.bin", "evidence")
        val before = sourceState(backup.root)

        val conflict = store.createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.BACKUP_CONFLICT, conflict.failure.reason)
        assertEquals(before, sourceState(backup.root))
    }

    @Test
    fun existing_backup_with_tampered_complete_record_is_preserved_and_rejected() {
        val source = validSource("complete-tamper-source", "c", "hello")
        val backupRoot = newRoot("complete-tamper-backups")
        val store = LegacyBackupStore(backupRoot)
        val backup = store.createOrReuse(source).ready().backup
        val complete = backup.root.resolve("complete.json")
        Files.write(complete, "{}".toByteArray(StandardCharsets.UTF_8))
        val before = sourceState(backup.root)

        val conflict = store.createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.BACKUP_CONFLICT, conflict.failure.reason)
        assertEquals(before, sourceState(backup.root))
    }

    @Test
    fun completion_record_requires_exact_schema_version_and_long_size() {
        val source = validSource("complete-schema-source", "c", "hello")
        val mutations = listOf<Pair<String, (String) -> String>>(
            "root-extra" to { json -> json.dropLast(1) + ",\"extra\":1}" },
            "entry-extra" to { json -> json.replaceFirst("}", ",\"extra\":1}") },
            "missing-root" to { json -> json.replaceFirst(Regex("\\\"formatVersion\\\":1,"), "") },
            "duplicate-root" to { json -> json.replaceFirst("{", "{\"formatVersion\":1,") },
            "version-overflow" to { json -> json.replaceFirst("\"formatVersion\":1", "\"formatVersion\":4294967297") },
            "negative-size" to { json -> json.replaceFirst(Regex("\\\"size\\\":\\d+"), "\"size\":-1") },
            "size-overflow" to { json -> json.replaceFirst(Regex("\\\"size\\\":\\d+"), "\"size\":9223372036854775808") },
            "trailing-token" to { json -> "$json trailing" },
            "single-quotes" to { json -> json.replace('"', '\'') }
        )

        mutations.forEach { (name, mutate) ->
            val backupRoot = newRoot("complete-schema-$name")
            val store = LegacyBackupStore(backupRoot)
            val backup = store.createOrReuse(source).ready().backup
            val complete = backup.root.resolve("complete.json")
            val changed = mutate(String(Files.readAllBytes(complete), StandardCharsets.UTF_8))
            Files.write(complete, changed.toByteArray(StandardCharsets.UTF_8))
            val before = sourceState(backup.root)

            assertTrue("$name should be rejected", store.verify(backup.root) is BackupVerificationResult.Rejected)
            assertEquals(before, sourceState(backup.root))
        }
    }

    @Test
    fun completion_size_precheck_rejects_before_opening_and_preserves_backup() {
        val source = validSource("complete-bounded-source", "c", "hello")
        val backupRoot = newRoot("complete-bounded-backups")
        val backup = LegacyBackupStore(backupRoot).createOrReuse(source).ready().backup
        val before = sourceState(backup.root)
        val rejectingReader = BoundedFileReader(
            sizeProvider = { Int.MAX_VALUE.toLong() },
            streamOpener = { throw AssertionError("oversized completion must not be opened") }
        )

        val result = LegacyBackupStore(backupRoot, rejectingReader).verify(backup.root)

        assertTrue(result is BackupVerificationResult.Rejected)
        assertEquals(before, sourceState(backup.root))
    }

    @Test
    fun zero_byte_truncated_or_wrong_completion_staging_is_cleaned_and_retried() {
        val corruptions = listOf<Pair<String, (ByteArray) -> ByteArray>>(
            "zero" to { byteArrayOf() },
            "truncated" to { bytes -> bytes.copyOf(bytes.size / 2) },
            "wrong-hash" to { bytes ->
                String(bytes, StandardCharsets.UTF_8)
                    .replaceFirst(Regex("[0-9a-f]{64}"), "0".repeat(64))
                    .toByteArray(StandardCharsets.UTF_8)
            }
        )

        corruptions.forEach { (name, corrupt) ->
            val source = validSource("staging-corrupt-source-$name", "c", "hello")
            val backupRoot = newRoot("staging-corrupt-backups-$name")
            LegacyBackupStore(backupRoot, BackupFaultInjector { checkpoint, _ ->
                if (checkpoint == BackupCheckpoint.BEFORE_ATOMIC_MOVE) throw InjectedBackupFault()
            }).createOrReuse(source).failed()
            val staging = Files.list(backupRoot).use { paths ->
                paths.filter { it.fileName.toString().endsWith(".staging") }.findFirst().orElseThrow()
            }
            val complete = staging.resolve("complete.json")
            Files.write(complete, corrupt(Files.readAllBytes(complete)))

            val ready = LegacyBackupStore(backupRoot).createOrReuse(source).ready()

            assertFalse(Files.exists(staging))
            assertTrue(LegacyBackupStore(backupRoot).verify(ready.backup.root) is BackupVerificationResult.Verified)
        }
    }

    @Test
    fun valid_complete_staging_is_published_on_retry() {
        val source = validSource("staging-retry-source", "c", "hello")
        val backupRoot = newRoot("staging-retry-backups")
        LegacyBackupStore(backupRoot, BackupFaultInjector { checkpoint, _ ->
            if (checkpoint == BackupCheckpoint.BEFORE_ATOMIC_MOVE) throw InjectedBackupFault()
        }).createOrReuse(source).failed()

        val ready = LegacyBackupStore(backupRoot).createOrReuse(source).ready()

        assertFalse(ready.reused)
        assertTrue(LegacyBackupStore(backupRoot).verify(ready.backup.root) is BackupVerificationResult.Verified)
        assertTrue(Files.list(backupRoot).use { paths ->
            !paths.anyMatch { it.fileName.toString().endsWith(".staging") }
        })
    }

    @Test
    fun source_changed_after_copy_aborts_and_keeps_source_and_verified_backup_evidence() {
        val source = validSource("changing-source", "c", "hello")
        val backupRoot = newRoot("changing-backups")
        val store = LegacyBackupStore(backupRoot, BackupFaultInjector { actual, _ ->
            if (actual == BackupCheckpoint.BEFORE_SOURCE_RECHECK) {
                write(source, "notes.json", "[{\"id\":\"new\",\"title\":\"changed\"}]")
            }
        })

        val failure = store.createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.SOURCE_CHANGED, failure.failure.reason)
        val backup = assertNotNull(failure.preservedBackup).let { failure.preservedBackup!! }
        assertTrue(Files.exists(source.resolve("notes.json")))
        assertTrue(LegacyBackupStore(backupRoot).verify(backup.root) is BackupVerificationResult.Verified)
        assertEquals("n", LegacyBackupStore(backupRoot).readVerified(backup).success().notes.single().id)
        assertEquals("new", LegacyKbReader().read(source).success().notes.single().id)
    }

    @Test
    fun complete_json_is_not_self_referential_and_backup_matches_source_bytes() {
        val source = validSource("complete-source", "c", "hello")
        val backupRoot = newRoot("complete-backups")

        val backup = LegacyBackupStore(backupRoot).createOrReuse(source).ready().backup

        assertFalse(backup.manifest.entries.any { it.relativePath == "complete.json" })
        assertTrue(Files.exists(backup.root.resolve("complete.json")))
        backup.manifest.entries.forEach { entry ->
            assertTrue(Files.readAllBytes(source.resolve(entry.relativePath)).contentEquals(Files.readAllBytes(backup.root.resolve(entry.relativePath))))
        }
    }

    @Test
    fun cleanup_deletes_only_exact_incomplete_staging_and_preserves_complete_or_unrelated_directories() {
        val source = validSource("cleanup-source", "c", "hello")
        val backupRoot = newRoot("cleanup-backups")
        val manifestHash = CanonicalManifest.capture(source).captured().manifestHash
        val incomplete = Files.createDirectories(backupRoot.resolve("${"1".repeat(64)}.staging"))
        write(incomplete, "partial", "x")
        val unrelated = Files.createDirectories(backupRoot.resolve("manual.staging"))
        write(unrelated, "keep", "x")
        val completeStagingStore = LegacyBackupStore(backupRoot, BackupFaultInjector { actual, _ ->
            if (actual == BackupCheckpoint.BEFORE_ATOMIC_MOVE) throw InjectedBackupFault()
        })
        completeStagingStore.createOrReuse(source)
        val completeStaging = backupRoot.resolve("$manifestHash.staging")
        assertTrue(Files.exists(completeStaging.resolve("complete.json")))

        LegacyBackupStore(backupRoot).cleanupIncompleteStaging()

        assertFalse(Files.exists(incomplete))
        assertTrue(Files.exists(unrelated))
        assertTrue(Files.exists(completeStaging))
    }

    @Test
    fun symlink_source_is_rejected_and_no_backup_is_published() {
        val source = newRoot("backup-symlink-source")
        val outside = temporaryFolder.newFile("backup-outside.json").toPath()
        Files.write(outside, "[]".toByteArray(StandardCharsets.UTF_8))
        Files.createSymbolicLink(source.resolve("notes.json"), outside)
        val backupRoot = newRoot("backup-symlink-target")

        val failure = LegacyBackupStore(backupRoot).createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.SYMBOLIC_LINK, failure.failure.reason)
        assertTrue(finalDirectories(backupRoot).isEmpty())
        assertTrue(Files.isSymbolicLink(source.resolve("notes.json")))
    }

    @Test
    fun symlink_backup_root_is_rejected_without_writing_outside() {
        val source = validSource("backup-root-link-source", "c", "hello")
        val outside = newRoot("backup-root-link-outside")
        val link = temporaryFolder.root.toPath().resolve("backup-root-link")
        Files.createSymbolicLink(link, outside)

        val failure = LegacyBackupStore(link).createOrReuse(source).failed()

        assertEquals(LegacyMigrationFailureReason.SYMBOLIC_LINK, failure.failure.reason)
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(Files.list(outside).use { !it.iterator().hasNext() })
    }

    @Test
    fun source_and_backup_roots_must_not_overlap_and_never_mutate_source() {
        val same = validSource("overlap-same", "c", "hello")
        val sameBefore = sourceState(same)
        assertEquals(
            LegacyMigrationFailureReason.PATH_ESCAPE,
            LegacyBackupStore(same).createOrReuse(same).failed().failure.reason
        )
        assertEquals(sameBefore, sourceState(same))

        val parentSource = validSource("overlap-backup-child", "c", "hello")
        val childBackup = parentSource.resolve("backups")
        val parentBefore = sourceState(parentSource)
        assertEquals(
            LegacyMigrationFailureReason.PATH_ESCAPE,
            LegacyBackupStore(childBackup).createOrReuse(parentSource).failed().failure.reason
        )
        assertEquals(parentBefore, sourceState(parentSource))

        val backupParent = newRoot("overlap-source-child")
        val childSource = Files.createDirectory(backupParent.resolve("source"))
        write(childSource, "notes.json", "[]")
        val treeBefore = sourceState(backupParent)
        assertEquals(
            LegacyMigrationFailureReason.PATH_ESCAPE,
            LegacyBackupStore(backupParent).createOrReuse(childSource).failed().failure.reason
        )
        assertEquals(treeBefore, sourceState(backupParent))
    }

    private fun validSource(name: String, contactId: String, text: String): Path {
        val root = newRoot(name)
        write(root, "notes.json", "[{\"id\":\"n\",\"title\":\"note\",\"content\":\"value\"}]")
        write(root, "contacts.json", "[{\"id\":\"$contactId\",\"name\":\"Contact\"}]")
        write(root, "logs/$contactId.json", "[{\"side\":\"other\",\"text\":\"$text\",\"ts\":1,\"app\":\"pkg\"}]")
        write(root, "logs/$contactId.screen.json", "[\"other\\u0000$text\"]")
        return root
    }

    private fun newRoot(name: String): Path = temporaryFolder.newFolder(name).toPath()

    private fun write(root: Path, relativePath: String, text: String) {
        val file = root.resolve(relativePath.replace('/', java.io.File.separatorChar))
        Files.createDirectories(file.parent)
        Files.write(file, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun ManifestCaptureResult.captured(): LegacyBackupManifest =
        (this as ManifestCaptureResult.Captured).manifest

    private fun LegacyBackupResult.ready(): LegacyBackupResult.Ready = this as LegacyBackupResult.Ready

    private fun LegacyBackupResult.failed(): LegacyBackupResult.Failed = this as LegacyBackupResult.Failed

    private fun LegacyKbReadResult.success(): LegacyKbSnapshot =
        (this as LegacyKbReadResult.Success).snapshot

    private fun finalDirectories(root: Path): List<Path> = Files.list(root).use { paths ->
        paths.filter { Files.isDirectory(it) && !it.fileName.toString().endsWith(".staging") }.toList()
    }

    private fun sourceState(root: Path): List<String> = Files.walk(root).use { paths ->
        paths.filter { Files.isRegularFile(it) }.map { path ->
            val relative = root.relativize(path).toString().replace('\\', '/')
            "$relative|${Files.size(path)}|${sha256(Files.readAllBytes(path))}"
        }.sorted().toList()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class InjectedBackupFault : RuntimeException("injected")
}
