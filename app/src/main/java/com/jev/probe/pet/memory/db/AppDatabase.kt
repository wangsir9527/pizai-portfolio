package com.jev.probe.pet.memory.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.jev.probe.pet.memory.db.entity.*
import java.io.File

private const val APP_DATABASE_SCHEMA_VERSION = 1

@Database(
    entities = [
        KnowledgeNoteEntity::class,
        ContactEntity::class,
        ChatLogEntity::class,
        PetStateEntity::class,
        PetEventEntity::class,
        MemoryFactEntity::class
    ],
    version = APP_DATABASE_SCHEMA_VERSION,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun petMemoryDao(): PetMemoryDao

    companion object {
        private const val DATABASE_NAME = "pizai-v1.db"
        internal const val SCHEMA_VERSION = APP_DATABASE_SCHEMA_VERSION

        internal fun databaseFile(context: Context): File =
            File(File(context.noBackupFilesDir, "pet-database"), DATABASE_NAME)

        fun open(context: Context): AppDatabase {
            val file = databaseFile(context)
            return openAt(context, file)
        }

        internal fun openAt(context: Context, file: File): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java,
                file.absolutePath).build()
    }
}
