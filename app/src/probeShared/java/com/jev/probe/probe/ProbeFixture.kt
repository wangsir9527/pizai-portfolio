package com.jev.probe.probe

data class ProbeExpectedMessage(val text: String, val side: String)

object ProbeFixture {
    const val expectedConversationTitle = "皮崽探针会话"
    val expectedSettingsTitles = setOf("无障碍", "Accessibility")

    val expectedMessages = listOf(
        ProbeExpectedMessage("探针甲一号", "other"),
        ProbeExpectedMessage("探针乙二号", "me"),
        ProbeExpectedMessage("探针丙三号", "other")
    )
}
