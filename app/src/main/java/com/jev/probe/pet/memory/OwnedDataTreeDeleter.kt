package com.jev.probe.pet.memory

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class OwnedDataDeleteResult { DELETED, FAILED }

/** Deletes only the application-owned roots frozen by [KnowledgeStoragePaths]. */
internal class OwnedDataTreeDeleter(
    private val paths: KnowledgeStoragePaths,
    private val deleteEntry: (Path) -> Boolean = SYSTEM_DELETE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun deleteLegacyRoot(): OwnedDataDeleteResult =
        delete(paths.filesAnchor, paths.legacyRoot)

    suspend fun deleteBackupRoot(): OwnedDataDeleteResult =
        delete(paths.noBackupAnchor, paths.backupRoot)

    suspend fun deleteDatabaseValidationRoot(): OwnedDataDeleteResult =
        withContext(ioDispatcher) { deleteDatabaseValidationRootNow() }

    /** Synchronous seam for callers that already run inside their owned IO opener. */
    internal fun deleteDatabaseValidationRootNow(): OwnedDataDeleteResult =
        deleteNow(paths.noBackupAnchor, paths.databaseValidationRoot)

    private suspend fun delete(anchor: Path, root: Path): OwnedDataDeleteResult =
        withContext(ioDispatcher) { deleteNow(anchor, root) }

    private fun deleteNow(anchor: Path, root: Path): OwnedDataDeleteResult =
        if (runCatching { deleteExactRoot(anchor, root) }.getOrDefault(false)) {
            OwnedDataDeleteResult.DELETED
        } else {
            OwnedDataDeleteResult.FAILED
        }

    private fun deleteExactRoot(anchor: Path, root: Path): Boolean {
        val normalizedAnchor = anchor.toAbsolutePath().normalize()
        val normalizedRoot = root.toAbsolutePath().normalize()
        if (!normalizedRoot.startsWith(normalizedAnchor) || normalizedRoot == normalizedAnchor) return false
        val anchorAttributes = attributes(normalizedAnchor) ?: return false
        if (anchorAttributes.isSymbolicLink || !anchorAttributes.isDirectory) return false
        val realAnchor = normalizedAnchor.toRealPath()
        if (!validateExistingAncestors(normalizedAnchor, normalizedRoot.parent, realAnchor)) return false

        val rootAttributes = attributes(normalizedRoot) ?: return true
        if (rootAttributes.isSymbolicLink || rootAttributes.isRegularFile) {
            if (deleteEntry === SYSTEM_DELETE) {
                when (secureDeleteRoot(normalizedRoot)) {
                    SecureDeleteResult.DELETED -> return true
                    SecureDeleteResult.FAILED -> return false
                    SecureDeleteResult.UNAVAILABLE -> Unit
                }
            }
            return deleteAndConfirm(normalizedRoot)
        }
        if (!rootAttributes.isDirectory || !trustedDirectory(normalizedRoot, realAnchor)) return false
        if (deleteEntry === SYSTEM_DELETE) {
            when (secureDeleteRoot(normalizedRoot)) {
                SecureDeleteResult.DELETED -> return true
                SecureDeleteResult.FAILED -> return false
                SecureDeleteResult.UNAVAILABLE -> Unit
            }
        }
        if (!deleteDirectoryContents(normalizedAnchor, normalizedRoot, realAnchor)) return false
        if (!validateExistingAncestors(normalizedAnchor, normalizedRoot.parent, realAnchor)) return false
        if (!trustedDirectory(normalizedRoot, realAnchor)) return false
        return deleteAndConfirm(normalizedRoot)
    }

    private fun deleteDirectoryContents(anchor: Path, directory: Path, realAnchor: Path): Boolean {
        if (!validateExistingAncestors(anchor, directory.parent, realAnchor) ||
            !trustedDirectory(directory, realAnchor)) return false
        val children = Files.newDirectoryStream(directory).use { stream -> stream.toList() }
        for (child in children) {
            val childAttributes = attributes(child) ?: continue
            when {
                childAttributes.isSymbolicLink || childAttributes.isRegularFile -> {
                    if (!deleteAndConfirm(child)) return false
                }
                childAttributes.isDirectory -> {
                    if (!deleteDirectoryContents(anchor, child, realAnchor)) return false
                    if (!validateExistingAncestors(anchor, child.parent, realAnchor) ||
                        !trustedDirectory(child, realAnchor) || !deleteAndConfirm(child)) return false
                }
                else -> return false
            }
        }
        return validateExistingAncestors(anchor, directory.parent, realAnchor) &&
            trustedDirectory(directory, realAnchor)
    }

    private fun validateExistingAncestors(anchor: Path, targetParent: Path, realAnchor: Path): Boolean {
        if (targetParent == anchor) return true
        if (!targetParent.startsWith(anchor)) return false
        var current = anchor
        for (segment in anchor.relativize(targetParent)) {
            current = current.resolve(segment)
            val currentAttributes = attributes(current) ?: return true
            if (currentAttributes.isSymbolicLink || !currentAttributes.isDirectory ||
                !trustedDirectory(current, realAnchor)) return false
        }
        return true
    }

    private fun trustedDirectory(path: Path, realAnchor: Path): Boolean {
        val currentAttributes = attributes(path) ?: return false
        if (currentAttributes.isSymbolicLink || !currentAttributes.isDirectory) return false
        return path.toRealPath().startsWith(realAnchor)
    }

    private fun deleteAndConfirm(path: Path): Boolean {
        deleteEntry(path)
        return attributes(path) == null
    }

    private fun secureDeleteRoot(root: Path): SecureDeleteResult {
        val parent = root.parent ?: return SecureDeleteResult.FAILED
        return Files.newDirectoryStream(parent).use { parentStream ->
            if (parentStream !is SecureDirectoryStream<Path>) {
                return@use SecureDeleteResult.UNAVAILABLE
            }
            val name = root.fileName
            val rootAttributes = secureAttributes(parentStream, name)
                ?: return@use SecureDeleteResult.DELETED
            when {
                rootAttributes.isSymbolicLink || rootAttributes.isRegularFile -> {
                    parentStream.deleteFile(name)
                    if (secureAttributes(parentStream, name) == null) {
                        SecureDeleteResult.DELETED
                    } else {
                        SecureDeleteResult.FAILED
                    }
                }
                rootAttributes.isDirectory -> {
                    val cleared = parentStream.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use {
                        deleteSecureContents(it)
                    }
                    if (!cleared) return@use SecureDeleteResult.FAILED
                    parentStream.deleteDirectory(name)
                    if (secureAttributes(parentStream, name) == null) {
                        SecureDeleteResult.DELETED
                    } else {
                        SecureDeleteResult.FAILED
                    }
                }
                else -> SecureDeleteResult.FAILED
            }
        }
    }

    private fun deleteSecureContents(directory: SecureDirectoryStream<Path>): Boolean {
        val names = directory.map { it.fileName }
        for (name in names) {
            val childAttributes = secureAttributes(directory, name) ?: continue
            when {
                childAttributes.isSymbolicLink || childAttributes.isRegularFile -> {
                    directory.deleteFile(name)
                    if (secureAttributes(directory, name) != null) return false
                }
                childAttributes.isDirectory -> {
                    val cleared = directory.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use {
                        deleteSecureContents(it)
                    }
                    if (!cleared) return false
                    directory.deleteDirectory(name)
                    if (secureAttributes(directory, name) != null) return false
                }
                else -> return false
            }
        }
        return true
    }

    private fun secureAttributes(
        directory: SecureDirectoryStream<Path>,
        name: Path
    ): BasicFileAttributes? = try {
        directory.getFileAttributeView(
            name,
            BasicFileAttributeView::class.java,
            LinkOption.NOFOLLOW_LINKS
        ).readAttributes()
    } catch (_: NoSuchFileException) {
        null
    }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }

    private enum class SecureDeleteResult { DELETED, FAILED, UNAVAILABLE }

    private companion object {
        val SYSTEM_DELETE: (Path) -> Boolean = Files::deleteIfExists
    }
}
