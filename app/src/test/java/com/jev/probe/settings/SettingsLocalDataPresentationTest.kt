package com.jev.probe.settings

import com.jev.probe.pet.memory.CaptureRecovery
import com.jev.probe.pet.memory.LocalDataCounts
import com.jev.probe.pet.memory.WipeFailure
import com.jev.probe.pet.memory.WipeIntent
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLocalDataPresentationTest {
    @Test fun `knowledge preview names all five actual counts runtime reset and preserved settings`() {
        val message = SettingsLocalDataPresentation.knowledgeConfirmation(
            LocalDataCounts(1, 2, 3, 4, 5, true)
        )

        assertTrue(message.contains("笔记：1 条"))
        assertTrue(message.contains("联系人：2 个"))
        assertTrue(message.contains("聊天记录：3 条"))
        assertTrue(message.contains("长期记忆：4 条"))
        assertTrue(message.contains("皮崽互动记录：5 条"))
        assertTrue(message.contains("重置皮崽当前情绪/互动状态"))
        assertTrue(message.contains("模型密钥、白名单和悬浮窗设置保留"))
    }

    @Test fun `unknown preview says unknown for every category and never invents zero`() {
        val message = SettingsLocalDataPresentation.knowledgeConfirmation(
            LocalDataCounts(null, null, null, null, null, null)
        )

        assertEquals(5, "：未知".toRegex().findAll(message).count())
        assertFalse(message.contains("：0"))
    }

    @Test fun `all local confirmations explicitly cover three keys ordinary settings and irreversibility`() {
        val first = SettingsLocalDataPresentation.allLocalFirstConfirmation
        val second = SettingsLocalDataPresentation.allLocalFinalConfirmation

        assertTrue(first.contains("judge/reply/vision API 密钥"))
        assertTrue(first.contains("白名单"))
        assertTrue(first.contains("悬浮窗位置"))
        assertTrue(first.contains("全部设置"))
        assertTrue(first.contains("不可恢复"))
        assertTrue(second.contains("二次确认"))
        assertTrue(second.contains("不可恢复"))
    }

    @Test fun `knowledge completion uses transaction counts and only restart failure reports pause`() {
        val completed = WipeResult.Completed(
            WipeIntent.KNOWLEDGE_AND_HISTORY,
            LocalDataCounts(6, 7, 8, 9, 10, false),
            CaptureRecovery.NOT_RUNNING
        )
        val restartedFailed = completed.copy(capture = CaptureRecovery.RESTART_FAILED)

        val message = SettingsLocalDataPresentation.feedback(completed)

        assertTrue(message.contains("笔记 6 条"))
        assertTrue(message.contains("皮崽互动记录 10 条"))
        assertFalse(message.contains("助手已暂停"))
        assertTrue(SettingsLocalDataPresentation.feedback(restartedFailed)
            .contains("数据已清空，助手已暂停，可重新开启"))
    }

    @Test fun `recovered persistent wipe never reports fabricated zero counts`() {
        val result = WipeResult.Completed(
            WipeIntent.KNOWLEDGE_AND_HISTORY,
            null,
            CaptureRecovery.RESTARTED
        )

        assertEquals(
            "已完成恢复，原始数量未知",
            SettingsLocalDataPresentation.feedback(result)
        )
    }

    @Test fun `all completion requests blank settings while incomplete stays safely retryable`() {
        val all = WipeResult.Completed(
            WipeIntent.ALL_LOCAL_DATA,
            null,
            CaptureRecovery.LEFT_STOPPED
        )
        val incomplete = WipeResult.Incomplete(
            WipeIntent.ALL_LOCAL_DATA,
            WipeFailure.KEYSTORE_FAILED
        )

        assertEquals(
            "本机数据和模型密钥已清空，需要重新配置",
            SettingsLocalDataPresentation.feedback(all)
        )
        assertTrue(SettingsLocalDataPresentation.requiresBlankSettings(all))
        assertEquals(
            "清除尚未完成，已暂停相关功能，可重试",
            SettingsLocalDataPresentation.feedback(incomplete)
        )
        assertFalse(SettingsLocalDataPresentation.requiresBlankSettings(incomplete))
    }

    @Test fun `cleared screen has blank visible model fields and keys but keeps a valid hidden vision default`() {
        val draft = SettingsLocalDataPresentation.blankModelDraft()

        assertEquals("", draft.judge.baseUrl)
        assertEquals("", draft.judge.model)
        assertEquals("", draft.reply.baseUrl)
        assertEquals("", draft.reply.model)
        assertEquals(SecretId.entries.toSet(), draft.keys.keys)
        assertTrue(draft.keys.values.all(String::isBlank))
        assertEquals(ModelSettingsDefaults.VISION_BASE, draft.vision.baseUrl)
        assertEquals(ModelSettingsDefaults.VISION_MODEL, draft.vision.model)
    }
}
