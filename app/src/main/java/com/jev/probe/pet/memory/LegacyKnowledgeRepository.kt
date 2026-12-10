package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbStore
import com.jev.probe.core.kb.LegacyKbAccessException
import com.jev.probe.core.kb.LegacyKbAccessFailure
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Thin coroutine adapter; all legacy matching, merge and serialization stay in [KbStore]. */
class LegacyKnowledgeRepository(
    private val store: KbStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : KnowledgeRepository {
    override suspend fun notes() = io { store.notes() }
    override suspend fun note(id: String) = io { store.note(id) }
    override suspend fun saveNote(note: Note) = io { store.saveNote(note) }
    override suspend fun deleteNote(id: String) = io { store.deleteNote(id) }
    override suspend fun contacts() = io { store.contacts() }
    override suspend fun contact(id: String) = io { store.contact(id) }
    override suspend fun saveContact(contact: Contact) = io { store.saveContact(contact) }
    override suspend fun deleteContact(id: String) = io { store.deleteContact(id) }
    override suspend fun findContact(title: String, appPackage: String) =
        io { store.findContact(title, appPackage) }
    override suspend fun saveOrMergeContact(title: String, appPackage: String) =
        io { store.saveOrMergeContact(title, appPackage) }
    override suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean) =
        io { store.appendLog(contactId, entries, screenBatch) }
    override suspend fun recentLog(contactId: String, limit: Int) = io { store.recentLog(contactId, limit) }
    override suspend fun logSize(contactId: String) = io { store.logSize(contactId) }
    override suspend fun clearLog(contactId: String) = io { store.clearLog(contactId) }
    override suspend fun counts() = io { store.counts() }

    private suspend fun <T> io(block: () -> T): T = withContext(ioDispatcher) {
        try {
            block()
        } catch (failure: LegacyKbAccessException) {
            throw KnowledgeAccessException(
                reason = when (failure.reason) {
                    LegacyKbAccessFailure.SOURCE_DAMAGED -> KnowledgeAccessFailure.SOURCE_DAMAGED
                    LegacyKbAccessFailure.WRITE_FAILED -> KnowledgeAccessFailure.WRITE_FAILED
                },
                sourceFailure = failure.sourceFailure
            )
        }
    }
}
