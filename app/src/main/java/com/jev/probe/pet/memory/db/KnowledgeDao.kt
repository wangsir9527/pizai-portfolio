package com.jev.probe.pet.memory.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.jev.probe.pet.memory.db.entity.*

@Dao
interface KnowledgeDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNotes(rows: List<KnowledgeNoteEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertContacts(rows: List<ContactEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertChatLogs(rows: List<ChatLogEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMemoryFacts(rows: List<MemoryFactEntity>)

    @Query("DELETE FROM chat_log")
    suspend fun deleteAllChatLogs(): Int

    @Query("DELETE FROM contact")
    suspend fun deleteAllContacts(): Int

    @Query("DELETE FROM knowledge_note")
    suspend fun deleteAllNotes(): Int

    @Query("DELETE FROM memory_fact")
    suspend fun deleteAllMemoryFacts(): Int

    @Query("SELECT COUNT(*) FROM knowledge_note")
    suspend fun noteCount(): Int

    @Query("SELECT * FROM knowledge_note ORDER BY sortOrdinal ASC")
    suspend fun notesInLegacyOrder(): List<KnowledgeNoteEntity>

    @Query("SELECT COUNT(*) FROM contact")
    suspend fun contactCount(): Int

    @Query("SELECT * FROM contact ORDER BY sortOrdinal ASC")
    suspend fun contactsInLegacyOrder(): List<ContactEntity>

    @Query("SELECT COUNT(*) FROM chat_log")
    suspend fun chatLogCount(): Int

    @Query("SELECT * FROM chat_log ORDER BY contactId ASC, sequence ASC")
    suspend fun allChatLogsInImportOrder(): List<ChatLogEntity>

    @Query("""
        SELECT * FROM (
          SELECT * FROM chat_log WHERE contactId = :contactId ORDER BY sequence DESC LIMIT :limit
        ) ORDER BY sequence ASC
    """)
    suspend fun recentChatLog(contactId: String, limit: Int): List<ChatLogEntity>

    @Query("SELECT COUNT(*) FROM memory_fact")
    suspend fun memoryFactCount(): Int

    @Query("SELECT * FROM knowledge_note WHERE id = :id LIMIT 1")
    suspend fun noteById(id: String): KnowledgeNoteEntity?

    @Query("SELECT COALESCE(MAX(sortOrdinal), -1) FROM knowledge_note")
    suspend fun maxNoteSortOrdinal(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNote(row: KnowledgeNoteEntity)

    @Update
    suspend fun updateNote(row: KnowledgeNoteEntity): Int

    @Query("DELETE FROM knowledge_note WHERE id = :id")
    suspend fun deleteNote(id: String): Int

    @Query("SELECT * FROM contact WHERE id = :id LIMIT 1")
    suspend fun contactById(id: String): ContactEntity?

    @Query("SELECT COALESCE(MAX(sortOrdinal), -1) FROM contact")
    suspend fun maxContactSortOrdinal(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertContact(row: ContactEntity)

    @Update
    suspend fun updateContact(row: ContactEntity): Int

    @Query("DELETE FROM contact WHERE id = :id")
    suspend fun deleteContact(id: String): Int

    @Query("SELECT * FROM chat_log WHERE contactId = :contactId ORDER BY sequence ASC")
    suspend fun chatLogsForContact(contactId: String): List<ChatLogEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM chat_log WHERE id = :id)")
    suspend fun chatLogIdExists(id: String): Boolean

    @Query("DELETE FROM chat_log WHERE contactId = :contactId")
    suspend fun deleteChatLogsForContact(contactId: String): Int

    @Query("UPDATE contact SET lastScreenKeysJson = :keysJson WHERE id = :contactId")
    suspend fun updateLastScreenKeys(contactId: String, keysJson: String): Int

    @Query("SELECT COUNT(*) FROM chat_log WHERE contactId = :contactId")
    suspend fun chatLogCountForContact(contactId: String): Int

    @Query("SELECT summary FROM memory_fact ORDER BY updatedAt DESC, id ASC LIMIT :limit")
    suspend fun recentMemorySummaries(limit: Int): List<String>
}
