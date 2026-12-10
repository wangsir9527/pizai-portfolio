package com.jev.probe.pet.memory

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OwnedDataTreeDeleterTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun exact_roots_are_deleted_while_anchors_and_neighbors_stay_byte_identical() = runTest {
        val fixture = fixture("exact")
        val legacyNeighbor = fixture.paths.filesAnchor.resolve("neighbor.bin").write("legacy-neighbor")
        val backupParent = fixture.paths.backupRoot.parent
        val backupNeighbor = backupParent.resolve("neighbor.bin").write("backup-neighbor")
        fixture.paths.legacyRoot.resolve("nested/a.bin").write("legacy")
        fixture.paths.backupRoot.resolve("nested/b.bin").write("backup")

        val deleter = OwnedDataTreeDeleter(fixture.paths)

        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteLegacyRoot())
        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteBackupRoot())
        assertFalse(Files.exists(fixture.paths.legacyRoot, LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(fixture.paths.backupRoot, LinkOption.NOFOLLOW_LINKS))
        assertArrayEquals("legacy-neighbor".bytes(), Files.readAllBytes(legacyNeighbor))
        assertArrayEquals("backup-neighbor".bytes(), Files.readAllBytes(backupNeighbor))
        assertTrue(Files.isDirectory(fixture.paths.filesAnchor, LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.isDirectory(fixture.paths.noBackupAnchor, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun validation_root_is_deleted_without_touching_database_sidecars_or_same_prefix_neighbor() =
        runTest {
            val fixture = fixture("validation-root")
            val main = fixture.paths.databaseFile.toPath().write("main")
            val wal = main.resolveSibling("${main.fileName}-wal").write("wal")
            val shm = main.resolveSibling("${main.fileName}-shm").write("shm")
            val neighbor = main.parent.resolve(".pizai-schema-check.keep").write("neighbor")
            val outside = fixture.data.resolve("outside/secret.bin").write("outside")
            fixture.paths.databaseValidationRoot.resolve("run-1/copy.db").write("copy")
            Files.createSymbolicLink(
                fixture.paths.databaseValidationRoot.resolve("run-1/outside-link"),
                outside
            )

            val result = OwnedDataTreeDeleter(fixture.paths).deleteDatabaseValidationRoot()

            assertEquals(OwnedDataDeleteResult.DELETED, result)
            assertFalse(Files.exists(fixture.paths.databaseValidationRoot, LinkOption.NOFOLLOW_LINKS))
            assertArrayEquals("main".bytes(), Files.readAllBytes(main))
            assertArrayEquals("wal".bytes(), Files.readAllBytes(wal))
            assertArrayEquals("shm".bytes(), Files.readAllBytes(shm))
            assertArrayEquals("neighbor".bytes(), Files.readAllBytes(neighbor))
            assertArrayEquals("outside".bytes(), Files.readAllBytes(outside))
        }

    @Test
    fun child_and_root_symlinks_only_unlink_entries_without_touching_external_tree() = runTest {
        val fixture = fixture("links")
        val outside = fixture.data.resolve("outside")
        val first = outside.resolve("one/a.bin").write("one")
        val second = outside.resolve("two/b.bin").write("two")
        Files.createDirectories(fixture.paths.legacyRoot)
        Files.createSymbolicLink(fixture.paths.legacyRoot.resolve("linked-child"), first.parent)
        Files.createDirectories(fixture.paths.backupRoot.parent)
        Files.createSymbolicLink(fixture.paths.backupRoot, second.parent)

        val deleter = OwnedDataTreeDeleter(fixture.paths)

        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteLegacyRoot())
        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteBackupRoot())
        assertArrayEquals("one".bytes(), Files.readAllBytes(first))
        assertArrayEquals("two".bytes(), Files.readAllBytes(second))
        assertFalse(Files.exists(fixture.paths.backupRoot, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun exact_root_regular_file_and_missing_root_are_idempotently_removed() = runTest {
        val fixture = fixture("root-file")
        fixture.paths.legacyRoot.write("damaged-root")
        Files.createDirectories(fixture.paths.backupRoot.parent)
        val deleter = OwnedDataTreeDeleter(fixture.paths)

        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteLegacyRoot())
        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteLegacyRoot())
        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteBackupRoot())
        assertFalse(Files.exists(fixture.paths.legacyRoot, LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(fixture.paths.backupRoot, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun missing_backup_root_with_symlinked_intermediate_parent_fails_closed() = runTest {
        val fixture = fixture("missing-root-link-parent")
        val outside = fixture.data.resolve("outside")
        val sentinel = outside.resolve("kb-json-v1/secret.bin").write("outside-secret")
        Files.createSymbolicLink(fixture.paths.backupRoot.parent, outside)

        val result = OwnedDataTreeDeleter(fixture.paths).deleteBackupRoot()

        assertEquals(OwnedDataDeleteResult.FAILED, result)
        assertArrayEquals("outside-secret".bytes(), Files.readAllBytes(sentinel))
        assertTrue(Files.isSymbolicLink(fixture.paths.backupRoot.parent))
    }

    @Test
    fun anchor_symlink_and_non_directory_intermediate_fail_without_deleting_targets() = runTest {
        val anchorFixture = fixture("anchor-link", createFilesAnchor = false)
        val outside = anchorFixture.data.resolve("outside-anchor")
        val sentinel = outside.resolve("kb/secret.bin").write("anchor-secret")
        Files.createSymbolicLink(anchorFixture.paths.filesAnchor, outside)

        assertEquals(
            OwnedDataDeleteResult.FAILED,
            OwnedDataTreeDeleter(anchorFixture.paths).deleteLegacyRoot()
        )
        assertArrayEquals("anchor-secret".bytes(), Files.readAllBytes(sentinel))

        val parentFixture = fixture("parent-file")
        val parent = parentFixture.paths.backupRoot.parent
        Files.write(parent, "not-a-directory".bytes())
        assertEquals(
            OwnedDataDeleteResult.FAILED,
            OwnedDataTreeDeleter(parentFixture.paths).deleteBackupRoot()
        )
        assertArrayEquals("not-a-directory".bytes(), Files.readAllBytes(parent))
    }

    @Test
    fun partial_delete_failure_keeps_remaining_entries_and_second_attempt_finishes() = runTest {
        val fixture = fixture("retry")
        fixture.paths.legacyRoot.resolve("first.bin").write("first")
        val second = fixture.paths.legacyRoot.resolve("second.bin").write("second")
        var failedOnce = false
        val deleter = OwnedDataTreeDeleter(fixture.paths, deleteEntry = { path ->
            if (path.fileName.toString() == "second.bin" && !failedOnce) {
                failedOnce = true
                false
            } else {
                Files.deleteIfExists(path)
            }
        })

        assertEquals(OwnedDataDeleteResult.FAILED, deleter.deleteLegacyRoot())
        assertTrue(Files.exists(second, LinkOption.NOFOLLOW_LINKS))
        assertEquals(OwnedDataDeleteResult.DELETED, deleter.deleteLegacyRoot())
        assertFalse(Files.exists(fixture.paths.legacyRoot, LinkOption.NOFOLLOW_LINKS))
    }

    private fun fixture(name: String, createFilesAnchor: Boolean = true): Fixture {
        val data = temporaryFolder.newFolder(name).toPath().toAbsolutePath().normalize()
        val paths = KnowledgeStoragePaths.fromDataDir(data.toString())
        if (createFilesAnchor) Files.createDirectories(paths.filesAnchor)
        Files.createDirectories(paths.noBackupAnchor)
        return Fixture(data, paths)
    }

    private fun Path.write(value: String): Path {
        parent?.let(Files::createDirectories)
        return Files.write(this, value.bytes())
    }

    private fun String.bytes(): ByteArray = toByteArray(StandardCharsets.UTF_8)

    private data class Fixture(val data: Path, val paths: KnowledgeStoragePaths)
}
