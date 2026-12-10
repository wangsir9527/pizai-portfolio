package com.jev.probe.pet.memory.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.jev.probe.pet.memory.KnowledgeStoragePaths
import com.jev.probe.pet.memory.OwnedDataDeleteResult
import com.jev.probe.pet.memory.OwnedDataTreeDeleter
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun interface AppDatabaseProvider {
    suspend fun get(): AppDatabase
}

internal fun hasOrphanDatabaseSidecars(
    mainExists: Boolean,
    walExists: Boolean,
    shmExists: Boolean
): Boolean = !mainExists && (walExists || shmExists)

internal fun hasSupportedSqliteV1Header(
    header: ByteArray,
    fileSize: Long,
    hasWal: Boolean = false
): Boolean {
    if (fileSize < SQLITE_MIN_HEADER_BYTES || header.size != SQLITE_MIN_HEADER_BYTES.toInt() ||
        !header.copyOfRange(0, SQLITE_HEADER.size).contentEquals(SQLITE_HEADER)) return false
    val mainVersion = ByteBuffer.wrap(header, SQLITE_USER_VERSION_OFFSET, Int.SIZE_BYTES).int
    return mainVersion == AppDatabase.SCHEMA_VERSION ||
        hasWal && mainVersion == UNSTARTED_SCHEMA_VERSION
}

private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
private const val SQLITE_MIN_HEADER_BYTES = 100L
private const val SQLITE_USER_VERSION_OFFSET = 60
private const val UNSTARTED_SCHEMA_VERSION = 0

internal class ProcessSingleton<T : Any>(
    private val ioDispatcher: CoroutineDispatcher,
    private val opener: () -> T
) {
    private val lock = Mutex()
    @Volatile private var instance: T? = null

    suspend fun get(): T = instance ?: lock.withLock {
        instance ?: withContext(ioDispatcher) {
            opener().also { instance = it }
        }
    }
}

internal class ProcessAppDatabaseProvider(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val opener: (Context) -> AppDatabase = { AppDatabase.open(it) }
) : AppDatabaseProvider {
    private val appContext = context.applicationContext
    private val storagePaths = KnowledgeStoragePaths.fromDataDir(appContext.applicationInfo.dataDir)
    private val validationDeleter = OwnedDataTreeDeleter(storagePaths)
    private val database = ProcessSingleton(ioDispatcher) {
        verifyPrivateDatabasePath(appContext)
        opener(appContext)
    }

    override suspend fun get(): AppDatabase = database.get()

    private fun verifyPrivateDatabasePath(context: Context) {
        val noBackup = context.noBackupFilesDir.toPath().toAbsolutePath().normalize()
        val database = AppDatabase.databaseFile(context).toPath().toAbsolutePath().normalize()
        if (noBackup != storagePaths.noBackupAnchor || database != storagePaths.databaseFile.toPath() ||
            validationDeleter.deleteDatabaseValidationRootNow() != OwnedDataDeleteResult.DELETED) fail()
        val parent = database.parent ?: fail()
        if (!database.startsWith(noBackup) || parent == noBackup) fail()
        requireRealDirectory(noBackup, create = false)
        requireRealDirectory(parent, create = true)
        val realRoot = noBackup.toRealPath(LinkOption.NOFOLLOW_LINKS)
        val realParent = parent.toRealPath(LinkOption.NOFOLLOW_LINKS)
        if (!realParent.startsWith(realRoot)) fail()
        val name = database.fileName.toString()
        val wal = database.resolveSibling("$name-wal")
        val shm = database.resolveSibling("$name-shm")
        val paths = listOf(database, wal, shm)
        paths
            .filter { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
            .forEach { path ->
                if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) fail()
            }
        val mainExists = Files.exists(database, LinkOption.NOFOLLOW_LINKS)
        if (hasOrphanDatabaseSidecars(
                mainExists,
                Files.exists(wal, LinkOption.NOFOLLOW_LINKS),
                Files.exists(shm, LinkOption.NOFOLLOW_LINKS)
            )) fail()
        val walExists = Files.exists(wal, LinkOption.NOFOLLOW_LINKS)
        if (mainExists && !hasSupportedSqliteV1Header(
                readHeader(database), Files.size(database), walExists
            )) fail()
        if (mainExists) validateIsolatedCopy(context, database, wal)
    }

    private fun readHeader(path: java.nio.file.Path): ByteArray {
        val header = ByteBuffer.allocate(SQLITE_MIN_HEADER_BYTES.toInt())
        Files.newByteChannel(path).use { channel ->
            while (header.hasRemaining() && channel.read(header) >= 0) Unit
        }
        return if (header.position() == SQLITE_MIN_HEADER_BYTES.toInt()) header.array() else ByteArray(0)
    }

    /** Room validates a disposable byte-for-byte copy before the original is ever opened writable. */
    private fun validateIsolatedCopy(context: Context, main: Path, wal: Path) {
        val parent = main.parent ?: fail()
        val validationRoot = storagePaths.databaseValidationRoot
        if (validationRoot.parent != parent) fail()
        try {
            Files.createDirectory(validationRoot)
            requireRealDirectory(validationRoot, create = false)
            val isolated = Files.createTempDirectory(validationRoot, "run-")
            if (isolated.parent != validationRoot ||
                !isolated.fileName.toString().startsWith("run-")) fail()
            requireRealDirectory(isolated, create = false)
            val copy = isolated.resolve(main.fileName)
            Files.copy(main, copy)
            if (Files.exists(wal, LinkOption.NOFOLLOW_LINKS)) {
                Files.copy(wal, isolated.resolve(copy.fileName.toString() + "-wal"))
            }
            requireIdentityRow(copy)
            openAndCloseCopy(context, copy)
            SQLiteDatabase.openDatabase(
                copy.toString(),
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { sqlite ->
                sqlite.execSQL("DROP TABLE IF EXISTS room_master_table")
            }
            val checked = AppDatabase.openAt(context, copy.toFile())
            try {
                val sqlite = checked.openHelper.writableDatabase
                if (sqlite.version != AppDatabase.SCHEMA_VERSION) fail()
                val quick = buildList {
                    sqlite.query("PRAGMA quick_check(1)").use { cursor ->
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
                if (quick != listOf("ok")) fail()
                sqlite.query("PRAGMA foreign_key_check").use { cursor ->
                    if (cursor.moveToFirst()) fail()
                }
            } finally {
                checked.close()
            }
        } finally {
            if (validationDeleter.deleteDatabaseValidationRootNow() !=
                OwnedDataDeleteResult.DELETED) fail()
        }
    }

    private fun requireIdentityRow(copy: Path) {
        SQLiteDatabase.openDatabase(
            copy.toString(),
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        ).use { sqlite ->
            sqlite.rawQuery(
                "SELECT identity_hash FROM room_master_table WHERE id=42",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst() || cursor.isNull(0) || cursor.getString(0).isBlank() ||
                    cursor.moveToNext()) fail()
            }
        }
    }

    private fun openAndCloseCopy(context: Context, copy: Path) {
        val checked = AppDatabase.openAt(context, copy.toFile())
        try {
            checked.openHelper.writableDatabase
        } finally {
            checked.close()
        }
    }

    private fun requireRealDirectory(path: java.nio.file.Path, create: Boolean) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!create) fail()
            Files.createDirectory(path)
        }
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) fail()
    }

    private fun fail(): Nothing = throw IllegalStateException("Unsafe database path")
}
