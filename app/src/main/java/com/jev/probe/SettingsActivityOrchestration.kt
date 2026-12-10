package com.jev.probe

import com.jev.probe.capture.CaptureStartupRetryResult
import com.jev.probe.pet.memory.KnowledgeFailure
import com.jev.probe.pet.memory.MigrationResult
import com.jev.probe.pet.memory.WipePreview
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.settings.SettingsDraft
import com.jev.probe.settings.SettingsLocalDataPresentation
import com.jev.probe.settings.SettingsMutationGate
import com.jev.probe.settings.SettingsSaveReport
import com.jev.probe.settings.SettingsSaveResult
import kotlinx.coroutines.CancellationException

internal enum class SettingsWipeTarget(
    val buttonLabel: String,
    val dangerous: Boolean
) {
    KNOWLEDGE("清空知识库与历史", false),
    ALL("清空所有本地数据", true)
}

internal data class SettingsWipeConfirmation(
    val title: String,
    val message: String,
    val positiveLabel: String
)

internal data class SettingsActivitySaveOutcome(
    val reconfigured: Boolean,
    val message: String
)

internal suspend fun orchestrateSettingsStartup(
    resumePending: suspend () -> WipeResult,
    prepareModel: suspend () -> SecretMigrationResult,
    currentModel: () -> SettingsDraft?,
    currentApp: () -> AppSettingsDraft,
    onLoaded: (SettingsDraft, AppSettingsDraft, Boolean, String?) -> Unit,
    onUnavailable: (String) -> Unit
) {
    val recovered = try {
        resumePending()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        onUnavailable(MODEL_SETTINGS_UNAVAILABLE)
        return
    }
    if (recovered is WipeResult.Incomplete) {
        onUnavailable(SettingsLocalDataPresentation.feedback(recovered))
        return
    }
    val prepared = try {
        prepareModel()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        onUnavailable(MODEL_SETTINGS_UNAVAILABLE)
        return
    }
    val feedback = (recovered as? WipeResult.Completed)
        ?.let(SettingsLocalDataPresentation::feedback)
    when (prepared) {
        is SecretMigrationResult.Ready -> {
            val model = currentModel()
            if (model == null) onUnavailable(MODEL_SETTINGS_UNAVAILABLE)
            else onLoaded(model, currentApp(), false, feedback)
        }
        SecretMigrationResult.Cleared -> onLoaded(
            SettingsLocalDataPresentation.blankModelDraft(),
            AppSettingsDraft.Default,
            true,
            feedback ?: SettingsLocalDataPresentation.clearedSettingsFeedback
        )
        SecretMigrationResult.WipeInProgress,
        is SecretMigrationResult.Failed -> onUnavailable(MODEL_SETTINGS_UNAVAILABLE)
    }
}

private suspend fun orchestrateSettingsSave(
    cleared: Boolean,
    normalSave: suspend () -> SettingsSaveReport,
    dedicatedSave: suspend () -> SettingsSaveResult
): SettingsActivitySaveOutcome {
    if (cleared) {
        return when (dedicatedSave()) {
            is SettingsSaveResult.Saved -> SettingsActivitySaveOutcome(
                reconfigured = true,
                message = "模型配置与普通设置均已保存"
            )
            is SettingsSaveResult.Failed -> SettingsActivitySaveOutcome(
                reconfigured = false,
                message = "设置未保存，请检查后重试"
            )
        }
    }
    val report = normalSave()
    val message = when {
        report.allSaved -> "模型配置与普通设置均已保存"
        report.model is SettingsSaveResult.Saved -> "模型配置已保存；普通设置保存失败，请重试"
        report.app == AppSettingsSaveResult.Saved -> "普通设置已保存；模型配置未保存，请重试"
        else -> "设置未保存，请检查后重试"
    }
    return SettingsActivitySaveOutcome(reconfigured = false, message = message)
}

private suspend fun orchestrateSettingsWipe(
    target: SettingsWipeTarget,
    preview: suspend () -> WipePreview,
    confirm: suspend (SettingsWipeConfirmation) -> Boolean,
    resumePending: suspend () -> WipeResult,
    clearKnowledge: suspend () -> WipeResult,
    clearAll: suspend () -> WipeResult
): WipeResult? = when (target) {
    SettingsWipeTarget.KNOWLEDGE -> when (val snapshot = preview()) {
        WipePreview.PendingRecovery -> resumePending()
        is WipePreview.Ready -> {
            val accepted = confirm(SettingsWipeConfirmation(
                title = "清空知识库与历史",
                message = SettingsLocalDataPresentation.knowledgeConfirmation(snapshot.counts),
                positiveLabel = "清空"
            ))
            if (accepted) clearKnowledge() else null
        }
    }
    SettingsWipeTarget.ALL -> {
        val confirmations = listOf(
            SettingsWipeConfirmation(
                title = "清空所有本地数据",
                message = SettingsLocalDataPresentation.allLocalFirstConfirmation,
                positiveLabel = "继续"
            ),
            SettingsWipeConfirmation(
                title = "最后确认",
                message = SettingsLocalDataPresentation.allLocalFinalConfirmation,
                positiveLabel = "确认清空"
            )
        )
        if (confirmations.all { confirm(it) }) clearAll() else null
    }
}

private suspend fun <T> runSettingsActivityWriter(
    gate: SettingsMutationGate,
    operation: suspend () -> T,
    onComplete: (Result<T>) -> Unit
): Boolean {
    val ticket = gate.begin() ?: return false
    val result: Result<T> = try {
        Result.success(operation())
    } catch (cancelled: CancellationException) {
        gate.cancel(ticket)
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
    gate.complete(ticket) { onComplete(result) }
    return true
}

internal suspend fun executeSettingsActivityMigration(
    gate: SettingsMutationGate,
    migrate: suspend () -> CaptureStartupRetryResult,
    onComplete: (Result<CaptureStartupRetryResult>) -> Unit
): Boolean = runSettingsActivityWriter(gate, migrate, onComplete)

internal fun knowledgeRetryFeedback(
    result: CaptureStartupRetryResult,
    recoverableMigrationFailure: Boolean
): String {
    if (result.runtimeStartFailed) {
        return "本地知识库已就绪，但助手启动失败，请稍后重试"
    }
    return when (val migration = result.migration) {
        MigrationResult.AlreadyRoom -> "本地知识库已经是最新状态"
        is MigrationResult.Migrated -> "本地知识库升级完成"
        is MigrationResult.Failed -> when {
            migration.reason == KnowledgeFailure.MigrationNotReady ->
                "助手启动条件尚未就绪，未改动知识库，请稍后重试"
            recoverableMigrationFailure ->
                "本地知识库升级失败，原数据和迁移备份都还在，可以稍后重试"
            else -> "当前版本尚未启用数据迁移，本次没有改动任何数据"
        }
    }
}

internal suspend fun executeSettingsActivitySave(
    gate: SettingsMutationGate,
    cleared: Boolean,
    normalSave: suspend () -> SettingsSaveReport,
    dedicatedSave: suspend () -> SettingsSaveResult,
    onComplete: (Result<SettingsActivitySaveOutcome>) -> Unit
): Boolean = runSettingsActivityWriter(
    gate = gate,
    operation = {
        orchestrateSettingsSave(
            cleared = cleared,
            normalSave = normalSave,
            dedicatedSave = dedicatedSave
        )
    },
    onComplete = onComplete
)

internal suspend fun executeSettingsActivityWipe(
    gate: SettingsMutationGate,
    target: SettingsWipeTarget,
    preview: suspend () -> WipePreview,
    confirm: suspend (SettingsWipeConfirmation) -> Boolean,
    resumePending: suspend () -> WipeResult,
    clearKnowledge: suspend () -> WipeResult,
    clearAll: suspend () -> WipeResult,
    onComplete: (Result<WipeResult?>) -> Unit
): Boolean = runSettingsActivityWriter(
    gate = gate,
    operation = {
        orchestrateSettingsWipe(
            target = target,
            preview = preview,
            confirm = confirm,
            resumePending = resumePending,
            clearKnowledge = clearKnowledge,
            clearAll = clearAll
        )
    },
    onComplete = onComplete
)

internal fun publishSettingsWipeResult(
    result: WipeResult,
    showBlank: (SettingsDraft, AppSettingsDraft, String) -> Unit,
    showFeedback: (String) -> Unit
) {
    val feedback = SettingsLocalDataPresentation.feedback(result)
    if (SettingsLocalDataPresentation.requiresBlankSettings(result)) {
        showBlank(
            SettingsLocalDataPresentation.blankModelDraft(),
            AppSettingsDraft.Default,
            feedback
        )
    } else {
        showFeedback(feedback)
    }
}

internal fun destroySettingsActivity(
    gate: SettingsMutationGate,
    cancelScope: () -> Unit
) {
    gate.invalidate()
    cancelScope()
}

private const val MODEL_SETTINGS_UNAVAILABLE =
    "模型设置暂时无法安全读取，现有设置保持原样，未启用不完整配置。"
