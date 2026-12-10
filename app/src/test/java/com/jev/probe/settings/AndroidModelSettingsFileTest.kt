package com.jev.probe.settings

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidModelSettingsFileTest {
    @Test
    fun `clear owns only base new and bak while a prefix neighbor stays byte identical`() {
        val directory = Files.createTempDirectory("model-settings-file-").toFile()
        try {
            val base = File(directory, BASE_NAME).apply { writeText("ciphertext") }
            File(directory, NEW_NAME).writeText("stale-new")
            File(directory, BAK_NAME).writeText("stale-bak")
            val neighbor = File(directory, KEEP_NAME).apply { writeText("neighbor-bytes") }
            val before = neighbor.readBytes()
            val file = AndroidModelSettingsFile(ExactTestAtomicFile(base))

            assertTrue(file.clearToTombstone())

            assertArrayEquals(CLEARED_BYTES, base.readBytes())
            assertFalse(File(directory, NEW_NAME).exists())
            assertFalse(File(directory, BAK_NAME).exists())
            assertArrayEquals(before, neighbor.readBytes())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `clear fails verification when an exact sidecar survives`() {
        val directory = Files.createTempDirectory("model-settings-sidecar-").toFile()
        try {
            val base = File(directory, BASE_NAME).apply { writeText("ciphertext") }
            File(directory, NEW_NAME).writeText("stale-new")
            val file = AndroidModelSettingsFile(ExactTestAtomicFile(base, leaveNew = true))

            assertFalse(file.clearToTombstone())
        } finally {
            directory.deleteRecursively()
        }
    }

    private class ExactTestAtomicFile(
        override val baseFile: File,
        private val leaveNew: Boolean = false
    ) : ModelSettingsAtomicFile {
        override fun readFully(): ByteArray = baseFile.readBytes()
        override fun replace(content: ByteArray) = baseFile.writeBytes(content)
        override fun delete() {
            baseFile.delete()
            if (!leaveNew) File(baseFile.path + ".new").delete()
            File(baseFile.path + ".bak").delete()
        }
    }

    private companion object {
        const val BASE_NAME = "pet-model-settings-v1"
        const val NEW_NAME = "pet-model-settings-v1.new"
        const val BAK_NAME = "pet-model-settings-v1.bak"
        const val KEEP_NAME = "pet-model-settings-v1.keep"
    }
}
