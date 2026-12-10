package com.jev.probe.pet.memory

import android.content.Context
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OwnedDataTreeDeleterInstrumentedTest {
    private val roots = mutableListOf<Path>()

    @After
    fun tearDown() {
        roots.asReversed().forEach { root -> root.toFile().deleteRecursively() }
    }

    @Test
    fun special_node_fails_closed_and_keeps_pending_tree_for_retry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val data = context.cacheDir.toPath().resolve("owned-wipe-${UUID.randomUUID()}")
        roots.add(data)
        val paths = KnowledgeStoragePaths.fromDataDir(data.toString())
        Files.createDirectories(paths.filesAnchor)
        Files.createDirectories(paths.noBackupAnchor)
        Files.createDirectories(paths.legacyRoot)
        val fifo = paths.legacyRoot.resolve("unexpected.pipe")
        Os.mkfifo(fifo.toString(), 0x180)

        val result = OwnedDataTreeDeleter(paths).deleteLegacyRoot()

        assertEquals(OwnedDataDeleteResult.FAILED, result)
        assertTrue(Files.exists(fifo, LinkOption.NOFOLLOW_LINKS))
        Files.delete(fifo)
    }

    @Test
    fun validation_root_special_node_fails_closed_for_wipe_retry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val data = context.cacheDir.toPath().resolve("owned-validation-${UUID.randomUUID()}")
        roots.add(data)
        val paths = KnowledgeStoragePaths.fromDataDir(data.toString())
        Files.createDirectories(paths.noBackupAnchor)
        Files.createDirectories(paths.databaseValidationRoot.resolve("run-crashed"))
        val fifo = paths.databaseValidationRoot.resolve("run-crashed/unexpected.pipe")
        Os.mkfifo(fifo.toString(), 0x180)

        val result = OwnedDataTreeDeleter(paths).deleteDatabaseValidationRoot()

        assertEquals(OwnedDataDeleteResult.FAILED, result)
        assertTrue(Files.exists(fifo, LinkOption.NOFOLLOW_LINKS))
        Files.delete(fifo)
    }
}
