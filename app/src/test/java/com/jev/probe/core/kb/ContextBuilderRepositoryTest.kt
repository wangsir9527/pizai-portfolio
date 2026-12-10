package com.jev.probe.core.kb

import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.pet.memory.KnowledgeRepository
import com.jev.probe.pet.memory.ContextHistorySettings
import com.jev.probe.pet.core.SafeTextBoundary
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBuilderRepositoryTest {
    @Test
    fun context_disabled_uses_notes_and_contact_but_never_touches_log_methods() = runTest {
        val contact = Contact("c", "小王")
        val note = Note("n", "项目", "代号蓝鸟", tags = listOf("测试"))
        val repository = ContextRepository(contact, listOf(note))
        val builder = ContextBuilder(repository, nowMillis = { 10L })

        val context = builder.build(
            ChatSnapshot("小王", listOf(Msg("other", "测试进度如何"))),
            "com.tencent.mm",
            ContextHistorySettings(enabled = false, count = 30)
        )

        assertEquals("c", context.contact?.id)
        assertEquals(listOf("n"), context.notes.map { it.id })
        assertEquals(0, repository.appendCalls)
        assertEquals(0, repository.recentCalls)
    }

    @Test
    fun context_budget_drops_oldest_history_then_whole_low_priority_notes() = runTest {
        val contact = Contact("c", "小王")
        val high = Note("high", "high", "x".repeat(800), tags = listOf("命中"), updatedAt = 2)
        val low = Note("low", "low", "y".repeat(800), tags = listOf("命中"), updatedAt = 1)
        val repository = ContextRepository(contact, listOf(high, low)).apply {
            history = listOf(LogEntry("other", "z".repeat(100), 1, "app"))
        }

        val context = ContextBuilder(repository).build(
            ChatSnapshot("小王", listOf(Msg("other", "命中"))),
            "app",
            ContextHistorySettings(enabled = true, count = 30)
        )

        assertTrue(context.history.isEmpty())
        assertEquals(listOf("high"), context.notes.map { it.id })
        assertEquals(800, context.notes.single().content.length)
    }

    @Test
    fun oversized_always_on_note_is_bounded_without_splitting_emoji() = runTest {
        val emoji = "\uD83D\uDE3C"
        val alwaysOn = Note("always", "常驻", emoji.repeat(1_600), alwaysOn = true)
        val context = ContextBuilder(ContextRepository(null, listOf(alwaysOn))).build(
            ChatSnapshot("小王", listOf(Msg("other", "你好"))),
            "app",
            ContextHistorySettings(enabled = false, count = 0)
        )

        val note = context.notes.single()
        assertTrue(note.title.codePointCount(0, note.title.length) +
            note.content.codePointCount(0, note.content.length) + 2 <= ContextBuilder.BUDGET_CHARS)
        assertTrue(SafeTextBoundary.isWellFormed(note.content))
    }
}

private class ContextRepository(
    private val matchedContact: Contact?,
    private val storedNotes: List<Note>
) : KnowledgeRepository {
    var appendCalls = 0
    var recentCalls = 0
    var history: List<LogEntry> = emptyList()
    override suspend fun notes() = storedNotes
    override suspend fun note(id: String) = storedNotes.firstOrNull { it.id == id }
    override suspend fun saveNote(note: Note) = true
    override suspend fun deleteNote(id: String) = true
    override suspend fun contacts() = listOfNotNull(matchedContact)
    override suspend fun contact(id: String) = matchedContact?.takeIf { it.id == id }
    override suspend fun saveContact(contact: Contact) = true
    override suspend fun deleteContact(id: String) = true
    override suspend fun findContact(title: String, appPackage: String) = matchedContact
    override suspend fun saveOrMergeContact(title: String, appPackage: String) = "ok"
    override suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean): Boolean {
        appendCalls++
        return true
    }
    override suspend fun recentLog(contactId: String, limit: Int): List<LogEntry> { recentCalls++; return history }
    override suspend fun logSize(contactId: String) = history.size
    override suspend fun clearLog(contactId: String) = true
    override suspend fun counts() = KbCounts(storedNotes.size, if (matchedContact == null) 0 else 1, history.size)
}
