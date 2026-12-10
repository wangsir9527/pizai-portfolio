package com.jev.probe.pet.fixtures

import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg

object ChatFixtures {
    fun incomingConversation() = ChatSnapshot(
        title = "测试会话",
        messages = listOf(Msg("me", "我晚点到"), Msg("other", "好，记得告诉我"))
    )
}
