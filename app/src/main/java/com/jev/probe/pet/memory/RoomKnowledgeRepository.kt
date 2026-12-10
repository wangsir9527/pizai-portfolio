package com.jev.probe.pet.memory

import androidx.room.withTransaction
import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.AppDatabaseProvider
import com.jev.probe.pet.memory.db.KnowledgeFieldCodecException
import com.jev.probe.pet.memory.migration.LegacyJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RoomKnowledgeRepository internal constructor(
    private val databases: AppDatabaseProvider,
    private val ids: KnowledgeIdGenerator,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : KnowledgeRepository {
    internal constructor(
        database: AppDatabase,
        ids: KnowledgeIdGenerator,
        nowMillis: () -> Long = System::currentTimeMillis,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(AppDatabaseProvider { database }, ids, nowMillis, ioDispatcher)

    override suspend fun notes(): List<Note> = access { database ->
        database.knowledgeDao().notesInLegacyOrder().map(RoomKnowledgePolicy::note)
    }

    override suspend fun note(id: String): Note? = access { database ->
        database.knowledgeDao().noteById(id)?.let(RoomKnowledgePolicy::note)
    }

    override suspend fun saveNote(note: Note): Boolean = access { database ->
        database.withTransaction {
            val dao = database.knowledgeDao()
            val existing = dao.noteById(note.id)
            existing?.let(RoomKnowledgePolicy::note)
            val row = try {
                RoomKnowledgePolicy.noteWrite(existing, dao.maxNoteSortOrdinal(), note, nowMillis())
            } catch (_: KnowledgeFieldCodecException) {
                return@withTransaction false
            } ?: return@withTransaction false
            if (existing == null) dao.insertNote(row) else check(dao.updateNote(row) == 1)
            true
        }
    }

    override suspend fun deleteNote(id: String): Boolean = access { database ->
        database.withTransaction { database.knowledgeDao().deleteNote(id); true }
    }

    override suspend fun contacts(): List<Contact> = access { database ->
        database.knowledgeDao().contactsInLegacyOrder().map(RoomKnowledgePolicy::contact)
    }

    override suspend fun contact(id: String): Contact? = access { database ->
        database.knowledgeDao().contactById(id)?.let(RoomKnowledgePolicy::contact)
    }

    override suspend fun saveContact(contact: Contact): Boolean = access { database ->
        if (!LegacyJsonCodec.isLegalContactId(contact.id)) return@access false
        database.withTransaction {
            val dao = database.knowledgeDao()
            val existing = dao.contactById(contact.id)
            existing?.let(RoomKnowledgePolicy::contact)
            val row = try {
                RoomKnowledgePolicy.contactWrite(existing, dao.maxContactSortOrdinal(), contact, nowMillis())
            } catch (_: KnowledgeFieldCodecException) {
                return@withTransaction false
            } ?: return@withTransaction false
            if (existing == null) dao.insertContact(row) else check(dao.updateContact(row) == 1)
            true
        }
    }

    override suspend fun deleteContact(id: String): Boolean = access { database ->
        if (!LegacyJsonCodec.isLegalContactId(id)) return@access false
        database.withTransaction { database.knowledgeDao().deleteContact(id); true }
    }

    override suspend fun findContact(title: String, appPackage: String): Contact? = access { database ->
        val contacts = database.knowledgeDao().contactsInLegacyOrder().map(RoomKnowledgePolicy::contact)
        RoomKnowledgePolicy.findContact(contacts, title, appPackage)
    }

    override suspend fun saveOrMergeContact(title: String, appPackage: String): String = access { database ->
        database.withTransaction {
            val dao = database.knowledgeDao()
            val rows = dao.contactsInLegacyOrder()
            val display = com.jev.probe.core.kb.KnowledgeTextNormalizer.displayName(title)
            if (display.isEmpty()) return@withTransaction "当前会话没有标题，存不了"
            val domains = rows.map(RoomKnowledgePolicy::contact)
            val existing = RoomKnowledgePolicy.findContact(domains, title, appPackage)
            val newId = if (existing == null) nextContactId(dao) else "unused"
            val plan = RoomKnowledgePolicy.contactMerge(
                rows, title, appPackage, newId, dao.maxContactSortOrdinal(), nowMillis()
            )
            val row = plan.row
            if (row != null) {
                if (existing == null) dao.insertContact(row) else check(dao.updateContact(row) == 1)
            } else if (existing == null && plan.message.startsWith("已存为联系人")) {
                throw KnowledgeAccessException(KnowledgeAccessFailure.WRITE_FAILED)
            }
            plan.message
        }
    }

    override suspend fun appendLog(
        contactId: String,
        entries: List<LogEntry>,
        screenBatch: Boolean
    ): Boolean = access { database ->
        if (!LegacyJsonCodec.isLegalContactId(contactId)) return@access false
        database.withTransaction {
            val dao = database.knowledgeDao()
            val contact = dao.contactById(contactId) ?: return@withTransaction false
            when (val plan = RoomKnowledgePolicy.logWrite(
                contactId,
                dao.chatLogsForContact(contactId),
                contact.lastScreenKeysJson,
                entries,
                screenBatch,
                dao::chatLogIdExists,
                ids::next
            )) {
                RoomLogWrite.Invalid -> false
                RoomLogWrite.NoChange -> true
                is RoomLogWrite.Mutation -> {
                    dao.deleteChatLogsForContact(contactId)
                    dao.insertChatLogs(plan.rows)
                    plan.nextLastScreenKeysJson?.let { keys ->
                        check(dao.updateLastScreenKeys(contactId, keys) == 1)
                    }
                    true
                }
            }
        }
    }

    override suspend fun recentLog(contactId: String, limit: Int): List<LogEntry> = access { database ->
        if (limit <= 0 || !LegacyJsonCodec.isLegalContactId(contactId)) return@access emptyList()
        RoomKnowledgePolicy.decodeLogs(
            database.knowledgeDao().chatLogsForContact(contactId), contactId
        ).takeLast(limit.coerceAtMost(300))
    }

    override suspend fun logSize(contactId: String): Int = access { database ->
        if (!LegacyJsonCodec.isLegalContactId(contactId)) return@access 0
        database.knowledgeDao().chatLogCountForContact(contactId)
    }

    override suspend fun clearLog(contactId: String): Boolean = access { database ->
        if (!LegacyJsonCodec.isLegalContactId(contactId)) return@access false
        database.withTransaction {
            val dao = database.knowledgeDao()
            if (dao.contactById(contactId) == null) return@withTransaction true
            dao.deleteChatLogsForContact(contactId)
            check(dao.updateLastScreenKeys(contactId, "[]") == 1)
            true
        }
    }

    override suspend fun counts(): KbCounts = access { database ->
        database.withTransaction {
            val dao = database.knowledgeDao()
            KbCounts(dao.noteCount(), dao.contactCount(), dao.chatLogCount())
        }
    }

    private suspend fun nextContactId(dao: com.jev.probe.pet.memory.db.KnowledgeDao): String {
        repeat(MAX_ID_ATTEMPTS) {
            val candidate = ids.next()
            if (LegacyJsonCodec.isLegalContactId(candidate) && dao.contactById(candidate) == null) {
                return candidate
            }
        }
        throw KnowledgeAccessException(KnowledgeAccessFailure.WRITE_FAILED)
    }

    private suspend fun <T> access(block: suspend (AppDatabase) -> T): T = withContext(ioDispatcher) {
        try {
            block(databases.get())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: KnowledgeAccessException) {
            throw failure
        } catch (_: Exception) {
            throw KnowledgeAccessException(KnowledgeAccessFailure.RECOVERY_REQUIRED)
        }
    }

    private companion object { const val MAX_ID_ATTEMPTS = 8 }
}
