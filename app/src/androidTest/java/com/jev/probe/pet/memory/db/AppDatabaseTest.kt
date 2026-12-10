package com.jev.probe.pet.memory.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseTest {
    private lateinit var database: AppDatabase
    private lateinit var sql: SupportSQLiteDatabase

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        sql = database.openHelper.writableDatabase
    }

    @After fun tearDown() = database.close()

    @Test fun `schema只有六张产品表且chat_log外键级联并有索引`() {
        val tables = queryStrings("SELECT name FROM sqlite_master WHERE type='table'")
            .filterNot { it == "android_metadata" || it == "room_master_table" || it.startsWith("sqlite_") }
            .toSet()
        assertEquals(setOf("knowledge_note", "contact", "chat_log", "pet_state", "pet_event", "memory_fact"), tables)

        val foreignKeys = mutableListOf<List<String>>()
        sql.query("PRAGMA foreign_key_list(`chat_log`)").use { cursor ->
            val table = cursor.getColumnIndexOrThrow("table")
            val from = cursor.getColumnIndexOrThrow("from")
            val to = cursor.getColumnIndexOrThrow("to")
            val onDelete = cursor.getColumnIndexOrThrow("on_delete")
            while (cursor.moveToNext()) foreignKeys += listOf(cursor.getString(table), cursor.getString(from),
                cursor.getString(to), cursor.getString(onDelete))
        }
        assertTrue(foreignKeys.contains(listOf("contact", "contactId", "id", "CASCADE")))
        assertTrue(queryStrings("PRAGMA index_list(`chat_log`)", 1).any { it == "index_chat_log_contactId" })
        assertTrue(queryStrings("PRAGMA index_list(`chat_log`)", 1).any { it == "index_chat_log_contactId_sequence" })
        assertTrue(queryStrings("PRAGMA table_info(`knowledge_note`)", 1).any { it == "sortOrdinal" })
        assertTrue(queryStrings("PRAGMA table_info(`contact`)", 1).any { it == "sortOrdinal" })
        assertTrue(queryStrings("PRAGMA foreign_key_check").isEmpty())
    }

    @Test fun `databaseFile只计算noBackup路径且不打开数据库`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = AppDatabase.databaseFile(context)
        assertEquals("pizai-v1.db", file.name)
        assertEquals("pet-database", file.parentFile?.name)
        assertTrue(file.absolutePath.startsWith(context.noBackupFilesDir.absolutePath))
    }

    @Test fun `note和contact按sortOrdinal稳定返回而不是按时间或rowid`() = runBlocking {
        val dao = database.knowledgeDao()
        dao.insertNotes(listOf(
            KnowledgeNoteEntity("later-row", "B", "", "[]", false, true, 99, 2),
            KnowledgeNoteEntity("first", "A", "", "[]", true, true, 1, 0)
        ))
        dao.insertContacts(listOf(
            ContactEntity("later-row", "同名", "[]", "[]", "", "", "", "[]", 99, 2),
            ContactEntity("first", "同名", "[]", "[]", "", "", "", "[]", 1, 0)
        ))

        assertEquals(listOf("first", "later-row"), dao.notesInLegacyOrder().map { it.id })
        assertEquals(listOf("first", "later-row"), dao.contactsInLegacyOrder().map { it.id })
    }

    @Test fun `聊天日志按联系人sequence从旧到新且导入marker不覆盖runtime列`() = runBlocking {
        val knowledge = database.knowledgeDao()
        knowledge.insertContacts(listOf(ContactEntity("c1", "联系人", "[]", "[]", "", "", "", "[]", 1, 0)))
        knowledge.insertChatLogs(listOf(
            ChatLogEntity("log-2", "c1", 2, "other", "new", 2, "app"),
            ChatLogEntity("log-0", "c1", 0, "other", "old", 0, "app"),
            ChatLogEntity("log-1", "c1", 1, "me", "middle", 1, "app")
        ))
        assertEquals(listOf("old", "middle", "new"),
            knowledge.recentChatLog("c1", 10).map { it.text })

        val pet = database.petMemoryDao()
        pet.insertSingleton(PetStateEntity(runtimeVersion = 7, runtimeStateJson = "runtime"))
        assertEquals(1, pet.updateKnowledgeImport(1, "hash", 1))
        val state = checkNotNull(pet.readState())
        assertEquals(7, state.runtimeVersion)
        assertEquals("runtime", state.runtimeStateJson)
        assertEquals(1, state.knowledgeImportVersion)
        assertEquals("hash", state.knowledgeImportHash)
        assertEquals(1, state.knowledgeImportSchemaVersion)
    }

    private fun queryStrings(statement: String, column: Int = 0): List<String> = buildList {
        sql.query(statement).use { cursor -> while (cursor.moveToNext()) add(cursor.getString(column)) }
    }
}
