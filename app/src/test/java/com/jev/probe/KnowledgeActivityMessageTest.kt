package com.jev.probe

import com.jev.probe.pet.core.SafeTextBoundary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeActivityMessageTest {
    @Test
    fun import_failure_reports_committed_count_and_first_failed_position() {
        assertEquals("已导入 0 条，第 1 条失败，请核对", noteImportFailureMessage(0))
        assertEquals("已导入 2 条，第 3 条失败，请核对", noteImportFailureMessage(2))
    }

    @Test
    fun `knowledge card previews keep surrogate pairs whole at their code point limits`() {
        val noteBoundary = "a".repeat(45) + "😀" + "z"
        val contactBoundary = "b".repeat(39) + "🧠" + "z"

        val note = KnowledgeCardText.noteContent(noteBoundary)
        val relationship = KnowledgeCardText.relationship(contactBoundary)
        val notes = KnowledgeCardText.notes(contactBoundary)

        assertEquals("a".repeat(45) + "😀", note)
        assertEquals("关系：" + "b".repeat(39) + "🧠", relationship)
        assertEquals("备注：" + "b".repeat(39) + "🧠", notes)
        listOf(note, relationship, notes).forEach {
            assertTrue(it, SafeTextBoundary.isWellFormed(it))
        }
    }
}
