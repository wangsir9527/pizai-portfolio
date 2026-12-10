package com.jev.probe.settings

import com.jev.probe.security.SecretMigrationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SettingsSaveReport(
    val model: SettingsSaveResult,
    val app: AppSettingsSaveResult
) {
    val allSaved: Boolean
        get() = model is SettingsSaveResult.Saved && app == AppSettingsSaveResult.Saved
}

class SettingsSaver(
    private val migrate: suspend () -> SecretMigrationResult,
    private val modelSettings: ModelSettingsStore,
    private val appSettings: AppSettingsStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun save(model: SettingsDraft, app: AppSettingsDraft): SettingsSaveReport {
        val migration = migrate()
        val modelResult = when (migration) {
            is SecretMigrationResult.Ready -> modelSettings.replaceValidated(model)
            SecretMigrationResult.Cleared, SecretMigrationResult.WipeInProgress ->
                SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS)
            is SecretMigrationResult.Failed ->
                SettingsSaveResult.Failed(SettingsFailure.MIGRATION_REQUIRED)
        }
        val appResult = if (modelResult == SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS)) {
            AppSettingsSaveResult.Failed
        } else {
            withContext(ioDispatcher) { appSettings.replace(app) }
        }
        return SettingsSaveReport(modelResult, appResult)
    }
}
