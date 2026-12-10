package com.jev.probe.pet.memory

import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeStoragePathsTest {
    @Test
    fun app_storage_paths_are_derived_without_touching_context_directories() {
        val data = Paths.get("sandbox", "app-data").toAbsolutePath().normalize()

        val paths = KnowledgeStoragePaths.fromDataDir(data.toString())

        assertEquals(data.resolve("files"), paths.filesAnchor)
        assertEquals(data.resolve("no_backup"), paths.noBackupAnchor)
        assertEquals(data.resolve("files/kb"), paths.legacyRoot)
        assertEquals(data.resolve("no_backup/pet-migration/kb-json-v1"), paths.backupRoot)
        assertEquals(
            data.resolve("no_backup/pet-database/.pizai-schema-check"),
            paths.databaseValidationRoot
        )
        assertEquals(data.resolve("no_backup/pet-database/pizai-v1.db").toFile(), paths.databaseFile)
    }
}
