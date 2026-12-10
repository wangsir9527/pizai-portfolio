package com.jev.probe.pet.kb

import com.jev.probe.core.kb.ChatContext
import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.Note
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatContextTest {
    @Test fun background_orders_relationship_always_on_contact_details_then_matched_notes() {
        val context = ChatContext(
            contact = Contact("c1", "小林", relationship = "同事", notes = "周三开会", autoSummary = "偏好上午沟通"),
            history = emptyList(),
            notes = listOf(
                Note("n1", "项目", "本周交付", alwaysOn = true),
                Note("n2", "会议", "线上进行")
            )
        )
        assertEquals(
            "关系：同事\n项目: 本周交付\n关于小林：周三开会\n过往摘要：偏好上午沟通\n会议: 线上进行",
            context.background("friend")
        )
    }
}
