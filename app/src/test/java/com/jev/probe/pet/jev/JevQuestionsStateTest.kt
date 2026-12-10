package com.jev.probe.pet.jev

import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.jev.JevQuestions
import com.jev.probe.pet.core.SafeTextBoundary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JevQuestionsStateTest {
    @Test fun omits_empty_optional_context_and_keeps_last_ten_messages() {
        val snapshot = ChatSnapshot("A", (0..10).map { Msg("other", "m$it") })
        val state = JevQuestions.buildState(snapshot, "friend")
        assertFalse(state.has("background"))
        assertFalse(state.has("history"))
        assertEquals(10, state.getJSONObject("chat").getJSONArray("messages").length())
        assertEquals("m1", state.getJSONObject("chat").getJSONArray("messages").getJSONObject(0).getString("text"))
    }

    @Test fun bounds_relationship_current_messages_and_context_by_unicode_code_points() {
        val emoji = "\uD83D\uDE3C"
        val snapshot = ChatSnapshot(
            "A",
            (0 until 10).map { Msg("other", "message-$it" + emoji.repeat(2_001)) }
        )
        val history = listOf(LogEntry("other", emoji.repeat(1_000), 1L, "app"))

        val state = JevQuestions.buildState(
            snapshot,
            emoji.repeat(513) + "relationship-tail",
            emoji.repeat(1_000),
            history
        )

        val chat = state.getJSONObject("chat")
        val relationship = chat.getString("relationship")
        assertEquals(512, relationship.codePointCount(0, relationship.length))
        assertTrue(SafeTextBoundary.isWellFormed(relationship))

        val messages = chat.getJSONArray("messages")
        var currentTotal = 0
        for (index in 0 until messages.length()) {
            val text = messages.getJSONObject(index).getString("text")
            val size = text.codePointCount(0, text.length)
            assertTrue(size <= 2_000)
            assertTrue(SafeTextBoundary.isWellFormed(text))
            currentTotal += size
        }
        assertTrue(currentTotal <= 8_000)
        assertFalse(messages.toString().contains("message-5"))
        assertTrue(messages.toString().contains("message-9"))

        val background = state.getString("background")
        var contextTotal = background.codePointCount(0, background.length)
        val outboundHistory = state.optJSONArray("history")
        if (outboundHistory != null) {
            for (index in 0 until outboundHistory.length()) {
                val text = outboundHistory.getJSONObject(index).getString("text")
                contextTotal += text.codePointCount(0, text.length)
                assertTrue(SafeTextBoundary.isWellFormed(text))
            }
        }
        assertTrue(contextTotal <= 1_500)
    }

    @Test fun rank_question_defensively_bounds_each_candidate() {
        val emoji = "\uD83D\uDE3C"
        val criteria = JevQuestions.rankQuestion(
            listOf(emoji.repeat(161) + "tail", "B", "C")
        ).getJSONObject("best_reply").getJSONObject("criteria")

        val first = criteria.getString("reply_a")
        assertEquals(160, first.codePointCount(0, first.length))
        assertTrue(SafeTextBoundary.isWellFormed(first))
        assertFalse(first.contains("tail"))
    }
}
