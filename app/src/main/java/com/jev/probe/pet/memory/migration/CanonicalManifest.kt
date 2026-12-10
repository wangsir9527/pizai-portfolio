package com.jev.probe.pet.memory.migration

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

object CanonicalManifest {
    const val FORMAT_VERSION = 1

    fun capture(root: Path): ManifestCaptureResult = capture(root, emptySet())

    internal fun capture(root: Path, excludedRelativePaths: Set<String>): ManifestCaptureResult {
        try {
            if (Files.isSymbolicLink(root)) return rejected(LegacyMigrationFailureReason.SYMBOLIC_LINK, "")
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
                return ManifestCaptureResult.Captured(build(emptyList()))
            }
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                return rejected(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, "")
            }
            val absoluteRoot = root.toAbsolutePath().normalize()
            val entries = ArrayList<LegacyBackupEntry>()
            Files.walk(root).use { paths ->
                val iterator = paths.iterator()
                while (iterator.hasNext()) {
                    val path = iterator.next()
                    if (path == root) continue
                    val absolute = path.toAbsolutePath().normalize()
                    if (!absolute.startsWith(absoluteRoot)) {
                        return rejected(LegacyMigrationFailureReason.PATH_ESCAPE)
                    }
                    val relative = absoluteRoot.relativize(absolute).toString().replace('\\', '/')
                    if (Files.isSymbolicLink(path)) {
                        return rejected(LegacyMigrationFailureReason.SYMBOLIC_LINK, relative)
                    }
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        return rejected(LegacyMigrationFailureReason.UNKNOWN_ARTIFACT, relative)
                    }
                    if (relative !in excludedRelativePaths) {
                        entries += LegacyBackupEntry(relative, Files.size(path), sha256(path))
                    }
                }
            }
            return ManifestCaptureResult.Captured(build(entries))
        } catch (_: Exception) {
            return rejected(LegacyMigrationFailureReason.BACKUP_IO)
        }
    }

    internal fun build(entries: List<LegacyBackupEntry>): LegacyBackupManifest {
        val sorted = entries.sortedWith { left, right -> compareUtf8(left.relativePath, right.relativePath) }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.updateField(MANIFEST_ID)
        digest.updateField(FORMAT_VERSION.toString())
        digest.updateField(sorted.size.toString())
        sorted.forEach { entry ->
            digest.updateField(entry.relativePath)
            digest.updateField(entry.size.toString())
            digest.updateField(entry.sha256)
        }
        return LegacyBackupManifest(FORMAT_VERSION, sorted, digest.digest().hex())
    }

    internal fun isCanonical(manifest: LegacyBackupManifest): Boolean =
        manifest.formatVersion == FORMAT_VERSION && build(manifest.entries) == manifest

    private fun MessageDigest.updateField(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
        update(bytes)
    }

    private fun compareUtf8(left: String, right: String): Int {
        val leftBytes = left.toByteArray(StandardCharsets.UTF_8)
        val rightBytes = right.toByteArray(StandardCharsets.UTF_8)
        val common = minOf(leftBytes.size, rightBytes.size)
        for (index in 0 until common) {
            val difference = (leftBytes[index].toInt() and 0xff) - (rightBytes[index].toInt() and 0xff)
            if (difference != 0) return difference
        }
        return leftBytes.size - rightBytes.size
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().hex()
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private fun rejected(reason: LegacyMigrationFailureReason, path: String? = null) =
        ManifestCaptureResult.Rejected(LegacyMigrationFailure(reason, path))

    private const val MANIFEST_ID = "jev-chat-jarvis/kb-json-manifest-v1"
}
