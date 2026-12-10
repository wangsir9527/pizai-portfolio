package com.jev.probe.pet.memory

import java.io.File
import java.nio.file.Path
import java.nio.file.Paths

internal data class KnowledgeStoragePaths(
    val filesAnchor: Path,
    val noBackupAnchor: Path,
    val legacyRoot: Path,
    val backupRoot: Path,
    val databaseValidationRoot: Path,
    val databaseFile: File
) {
    init {
        require(legacyRoot == filesAnchor.resolve("kb").normalize())
        require(backupRoot == noBackupAnchor.resolve("pet-migration/kb-json-v1").normalize())
        require(
            databaseValidationRoot ==
                noBackupAnchor.resolve("pet-database/.pizai-schema-check").normalize()
        )
    }

    companion object {
        fun fromDataDir(dataDir: String): KnowledgeStoragePaths {
            val data = Paths.get(dataDir).toAbsolutePath().normalize()
            val noBackup = data.resolve("no_backup")
            return KnowledgeStoragePaths(
                filesAnchor = data.resolve("files"),
                noBackupAnchor = noBackup,
                legacyRoot = data.resolve("files/kb").normalize(),
                backupRoot = noBackup.resolve("pet-migration/kb-json-v1"),
                databaseValidationRoot = noBackup.resolve("pet-database/.pizai-schema-check"),
                databaseFile = noBackup.resolve("pet-database/pizai-v1.db").toFile()
            )
        }
    }
}
