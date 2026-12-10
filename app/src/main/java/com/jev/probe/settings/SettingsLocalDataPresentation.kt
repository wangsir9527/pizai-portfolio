package com.jev.probe.settings

import com.jev.probe.pet.memory.CaptureRecovery
import com.jev.probe.pet.memory.LocalDataCounts
import com.jev.probe.pet.memory.WipeIntent
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretId

/** User-facing copy for local-data previews and durable wipe outcomes. */
internal object SettingsLocalDataPresentation {
    val clearedSettingsFeedback = "本机数据和模型密钥已清空，需要重新配置"

    fun knowledgeConfirmation(counts: LocalDataCounts): String = buildString {
        appendLine("将清空以下本机数据：")
        appendLine("笔记：${count(counts.notes, "条")}")
        appendLine("联系人：${count(counts.contacts, "个")}")
        appendLine("聊天记录：${count(counts.chatLogs, "条")}")
        appendLine("长期记忆：${count(counts.memoryFacts, "条")}")
        appendLine("皮崽互动记录：${count(counts.petRecords, "条")}")
        appendLine()
        appendLine("同时会重置皮崽当前情绪/互动状态。")
        append("模型密钥、白名单和悬浮窗设置保留。此操作不可恢复。")
    }

    val allLocalFirstConfirmation: String =
        "将清空笔记、联系人、聊天记录、长期记忆、皮崽互动记录与当前情绪/互动状态，" +
            "以及 judge/reply/vision API 密钥、白名单、悬浮窗位置和全部设置；不可恢复。"

    val allLocalFinalConfirmation: String =
        "二次确认：确定清空所有本地数据吗？此操作不可恢复。"

    fun feedback(result: WipeResult): String = when (result) {
        is WipeResult.Completed -> completedFeedback(result)
        is WipeResult.Incomplete -> "清除尚未完成，已暂停相关功能，可重试"
        WipeResult.NoPendingWipe -> "当前没有需要恢复的清除任务"
    }

    fun requiresBlankSettings(result: WipeResult): Boolean =
        result is WipeResult.Completed && result.intent == WipeIntent.ALL_LOCAL_DATA

    fun blankModelDraft(): SettingsDraft = SettingsDraft(
        judge = EndpointSettings(ModelSettingsDefaults.PROVIDER_OPENROUTER, "", ""),
        reply = EndpointSettings(ModelSettingsDefaults.PROVIDER_OPENAI, "", ""),
        vision = EndpointSettings(
            ModelSettingsDefaults.PROVIDER_OPENAI,
            ModelSettingsDefaults.VISION_BASE,
            ModelSettingsDefaults.VISION_MODEL
        ),
        keys = SecretId.entries.associateWith { "" }
    )

    private fun completedFeedback(result: WipeResult.Completed): String {
        if (result.intent == WipeIntent.ALL_LOCAL_DATA) {
            return clearedSettingsFeedback
        }
        val base = result.cleared?.let { counts ->
            "已清空笔记 ${count(counts.notes, "条")}、联系人 ${count(counts.contacts, "个")}、" +
                "聊天记录 ${count(counts.chatLogs, "条")}、长期记忆 ${count(counts.memoryFacts, "条")}、" +
                "皮崽互动记录 ${count(counts.petRecords, "条")}"
        } ?: "已完成恢复，原始数量未知"
        return if (result.capture == CaptureRecovery.RESTART_FAILED) {
            "$base；数据已清空，助手已暂停，可重新开启"
        } else {
            base
        }
    }

    private fun count(value: Int?, unit: String): String = value?.let { "$it $unit" } ?: "未知"
}
