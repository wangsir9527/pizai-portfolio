package com.jev.probe.pet.capture.adapter

import com.jev.probe.capture.adapter.XMessageDescriptionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XMessageDescriptionParserTest {
    @Test fun fullwidth_separator_preserves_user_question_and_strips_read_time() {
        assertEquals("你" to "是吗？", XMessageDescriptionParser.parse("你：是吗？。8:11 上午。Read。"))
    }

    @Test fun halfwidth_separator_and_chinese_read_receipt() {
        assertEquals("You" to "Hello?", XMessageDescriptionParser.parse("You: Hello?。10:29 PM。已读。"))
    }

    @Test fun empty_body_or_missing_separator_is_not_a_message() {
        assertNull(XMessageDescriptionParser.parse("你：Read。"))
        assertNull(XMessageDescriptionParser.parse("没有消息分隔符"))
    }
}
