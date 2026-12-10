package com.jev.probe.settings

import android.content.Context
import com.jev.probe.security.AndroidKeystoreSecretCodec
import com.jev.probe.security.LegacySecretMigrator
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.security.SharedPreferencesLegacySecrets
import java.io.File
import java.util.WeakHashMap

class ModelSettingsRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val path = File(
        File(appContext.applicationInfo.dataDir, NO_BACKUP_DIRECTORY_NAME),
        MODEL_SETTINGS_FILE_NAME
    )
    private val legacyPrefs = appContext.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = ModelSettingsLockRegistry.forContext(appContext)
    private val legacy = SharedPreferencesLegacySecrets(legacyPrefs, lock)
    private val secretCodec = AndroidKeystoreSecretCodec()
    val provider = StoredModelEndpointProvider()
    private val store = AtomicModelSettingsStore(
        AndroidModelSettingsFile(path),
        secretCodec,
        provider,
        lock,
        migrationComplete = {
            !legacy.commitUncertain() &&
                legacy.snapshot().migrationVersion == LegacySecretMigrator.TARGET_VERSION
        }
    )
    private val migrator = LegacySecretMigrator(
        legacy,
        store,
        lock,
        secretCodec::deleteProductionAliasForWipe,
        secretCodec::productionAliasExists
    )
    private val saver = SettingsSaver(
        migrate = migrator::migrateIfNeeded,
        modelSettings = store,
        appSettings = AppSettings(legacyPrefs, lock)
    )

    suspend fun prepare(): SecretMigrationResult = migrator.migrateIfNeeded()

    suspend fun save(model: SettingsDraft, app: AppSettingsDraft): SettingsSaveReport =
        saver.save(model, app)

    internal suspend fun clearForWipe(): ModelWipeResult = store.clearForWipe(
        legacy = legacy,
        deleteAlias = secretCodec::deleteProductionAliasForWipe,
        aliasExists = secretCodec::productionAliasExists
    )

    internal suspend fun replaceClearedWithValidatedSettings(
        draft: SettingsDraft,
        appDraft: AppSettingsDraft,
        onModelConfigured: suspend () -> Unit
    ): SettingsSaveResult = store.replaceClearedWithValidatedSettings(
        draft = draft,
        appDraft = appDraft,
        legacy = legacy,
        cleanupAlias = secretCodec::deleteProductionAliasForWipe,
        aliasExists = secretCodec::productionAliasExists,
        afterConfigured = onModelConfigured
    )

    fun currentDraft(): SettingsDraft? = provider.currentDraft()

    companion object {
        private val instances = java.util.WeakHashMap<Context, ModelSettingsRuntime>()

        fun get(context: Context): ModelSettingsRuntime {
            val app = context.applicationContext ?: context
            return synchronized(instances) { instances.getOrPut(app) { ModelSettingsRuntime(app) } }
        }
    }
}

internal const val MODEL_SETTINGS_FILE_NAME = "pet-model-settings-v1"
private const val NO_BACKUP_DIRECTORY_NAME = "no_backup"

/** One process lock for the model file and its shared app-settings preferences. */
internal object ModelSettingsLockRegistry {
    private val locks = WeakHashMap<Context, ModelSettingsLock>()

    fun forContext(context: Context): ModelSettingsLock {
        val app = context.applicationContext ?: context
        return synchronized(locks) { locks.getOrPut(app) { ModelSettingsLock() } }
    }
}
