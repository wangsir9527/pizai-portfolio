package com.jev.probe.pet.capture.pipeline

import com.jev.probe.capture.pipeline.ChatSnapshotDecision
import com.jev.probe.capture.pipeline.ChatSnapshotEnvelope
import com.jev.probe.capture.pipeline.ChatSnapshotPipeline
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSnapshotPipelineTest {
    private val ids = ArrayDeque(listOf("conversation-1", "conversation-2", "conversation-3"))
    private val pipeline = ChatSnapshotPipeline { ids.removeFirst() }

    @Test fun changed_messages_keep_conversation_and_advance_generation() {
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")).accepted()
        val second = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "乙")).accepted()

        assertEquals("conversation-1", first.conversationId)
        assertEquals(first.conversationId, second.conversationId)
        assertEquals(first.generationId + 1, second.generationId)
    }

    @Test fun same_messages_in_another_title_are_not_deduplicated() {
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "相同")).accepted()
        val second = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 2, snapshot("小李", "相同")).accepted()
        assertNotEquals(first.conversationId, second.conversationId)
        assertTrue(second.generationId > first.generationId)
    }

    @Test fun exact_repeat_returns_duplicate_without_new_generation() {
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")).accepted()
        val duplicate = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")) as ChatSnapshotDecision.Duplicate
        assertEquals(first, duplicate.envelope)
    }

    @Test fun transient_title_after_navigation_cannot_reuse_old_contact() {
        pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲"))
        val next = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 2, snapshot("连接中…", "乙"))
        assertTrue(next is ChatSnapshotDecision.UnconfirmedTitle)
    }

    @Test fun empty_tree_requests_ocr_without_advancing_generation() {
        val pending = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, ChatSnapshot("小王", emptyList()))
        assertTrue(pending is ChatSnapshotDecision.NeedsOcr)
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")).accepted()
        assertEquals(1L, first.generationId)
    }

    private fun snapshot(title: String, text: String) = ChatSnapshot(title, listOf(Msg("other", text)))
    private fun ChatSnapshotDecision.accepted(): ChatSnapshotEnvelope = (this as ChatSnapshotDecision.Accepted).envelope
}
