package com.jev.probe.security

import android.content.SharedPreferences
import com.jev.probe.settings.AtomicModelSettingsStore
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.EndpointSettings
import com.jev.probe.settings.LegacyModelSnapshot
import com.jev.probe.settings.LegacyCommitResult
import com.jev.probe.settings.LegacySecretPreferences
import com.jev.probe.settings.ModelSettingsLock
import com.jev.probe.settings.ModelWipeResult
import com.jev.probe.settings.ModelSettingsDefaults
import com.jev.probe.settings.SettingsSaveResult
import kotlin.concurrent.withLock
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class MigrationStage {
    SEALED_JUDGE,
    SEALED_REPLY,
    SEALED_VISION,
    SNAPSHOT_COMMITTED,
    BEFORE_LEGACY_COMMIT
}

fun interface MigrationCheckpoint {
    fun reached(stage: MigrationStage)

    data object None : MigrationCheckpoint {
        override fun reached(stage: MigrationStage) = Unit
    }
}

class LegacySecretMigrator(
    private val legacy: LegacySecretPreferences,
    private val store: AtomicModelSettingsStore,
    private val lock: ModelSettingsLock,
    private val deleteAlias: () -> Boolean,
    private val aliasExists: () -> Boolean,
    private val checkpoint: MigrationCheckpoint = MigrationCheckpoint.None,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun migrateIfNeeded(): SecretMigrationResult = withContext(ioDispatcher) {
        lock.delegate.withLock {
            try {
                migrateLocked()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SecretMigrationResult.Failed(error.toSecretFailure())
            }
        }
    }

    private fun migrateLocked(): SecretMigrationResult {
        repeat(MAX_SOURCE_RETRIES) {
            // A durable tombstone is the earliest full-wipe checkpoint. It must
            // dominate stale plaintext prefs even if their marker was not yet committed.
            if (store.isExactTombstoneLocked()) {
                return if (store.clearForWipeLocked(legacy, deleteAlias, aliasExists) ==
                    ModelWipeResult.CLEARED) {
                    SecretMigrationResult.Cleared
                } else {
                    SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED)
                }
            }
            if (lock.wipeBlocked) {
                store.blockForWipeLocked()
                return SecretMigrationResult.WipeInProgress
            }
            if (legacy.commitUncertain())
                return SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED)
            val source = legacy.snapshot()
            if (source.migrationVersion > TARGET_VERSION)
                return SecretMigrationResult.Failed(SecretFailure.UNSUPPORTED_VERSION)
            if (source.migrationVersion == TARGET_VERSION) {
                return try {
                    SecretMigrationResult.Ready(store.loadAndActivateLocked().version)
                } catch (error: Exception) {
                    SecretMigrationResult.Failed(error.toSecretFailure())
                }
            }

            when (val staged = store.stageMigrationLocked(source.toDraft(), checkpoint)) {
                is SettingsSaveResult.Failed -> return SecretMigrationResult.Failed(staged.reason.toSecretFailure())
                is SettingsSaveResult.Saved -> {
                    checkpoint.reached(MigrationStage.BEFORE_LEGACY_COMMIT)
                    when (legacy.compareAndCommitMigration(source)) {
                        LegacyCommitResult.STALE -> return@repeat
                        LegacyCommitResult.FAILED_UNCERTAIN ->
                            return SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED)
                        LegacyCommitResult.COMMITTED -> Unit
                    }
                    return try {
                        store.loadAndActivateLocked()
                        SecretMigrationResult.Ready(staged.version)
                    } catch (error: Exception) {
                        SecretMigrationResult.Failed(error.toSecretFailure())
                    }
                }
            }
        }
        return SecretMigrationResult.Failed(SecretFailure.STORAGE_FAILURE)
    }

    companion object {
        const val TARGET_VERSION = 1
        private const val MAX_SOURCE_RETRIES = 3
    }
}

internal class SharedPreferencesLegacySecrets(
    private val prefs: SharedPreferences,
    private val lock: ModelSettingsLock,
    private val committer: LegacyCommitter = LegacyCommitter.Durable
) : LegacySecretPreferences {
    override fun snapshot(): LegacyModelSnapshot {
        val all = prefs.all.toMap()
        fun string(key: String, default: String = "") = all[key] as? String ?: default
        return LegacyModelSnapshot(
            migrationVersion = LegacyMigrationMarker.parse(all[K_MIGRATION_VERSION]),
            openRouterKey = string(K_OPENROUTER_KEY),
            judgeKey = string(K_JUDGE_KEY),
            replyKey = string(K_REPLY_KEY),
            visionKey = string(K_VISION_KEY),
            judge = EndpointSettings(
                string(K_JUDGE_PROVIDER, ModelSettingsDefaults.PROVIDER_OPENROUTER),
                string(K_JUDGE_BASE, ModelSettingsDefaults.JUDGE_BASE_OPENROUTER),
                string(K_JUDGE_MODEL, ModelSettingsDefaults.JUDGE_MODEL_OPENROUTER)
            ),
            reply = EndpointSettings(
                ModelSettingsDefaults.PROVIDER_OPENAI,
                string(K_REPLY_BASE, ModelSettingsDefaults.REPLY_BASE),
                string(K_REPLY_MODEL, ModelSettingsDefaults.REPLY_MODEL)
            ),
            vision = EndpointSettings(
                ModelSettingsDefaults.PROVIDER_OPENAI,
                string(K_VISION_BASE, ModelSettingsDefaults.VISION_BASE),
                string(K_VISION_MODEL, ModelSettingsDefaults.VISION_MODEL)
            )
        )
    }

    override fun commitUncertain(): Boolean = synchronized(uncertainCommits) {
        uncertainCommits[prefs] == true
    }

    override fun compareAndCommitMigration(expected: LegacyModelSnapshot): LegacyCommitResult =
        lock.delegate.withLock {
            if (commitUncertain()) return@withLock LegacyCommitResult.FAILED_UNCERTAIN
            if (snapshot() != expected) return@withLock LegacyCommitResult.STALE
            val committed = committer.commit(prefs.edit()
                .remove(K_OPENROUTER_KEY)
                .remove(K_JUDGE_KEY)
                .remove(K_REPLY_KEY)
                .remove(K_VISION_KEY)
                .putInt(K_MIGRATION_VERSION, LegacySecretMigrator.TARGET_VERSION))
            if (committed) LegacyCommitResult.COMMITTED else {
                // SharedPreferences updates its in-process map before durable IO.
                // Once commit() lies in the uncertain direction, this process
                // must not trust the apparent marker until a process rebuild.
                synchronized(uncertainCommits) { uncertainCommits[prefs] = true }
                LegacyCommitResult.FAILED_UNCERTAIN
            }
    }

    override fun clearForWipe(): Boolean = lock.delegate.withLock {
        val committed = committer.commit(
            prefs.edit().clear().putInt(K_MIGRATION_VERSION, LegacySecretMigrator.TARGET_VERSION)
        )
        val verified = committed && runCatching { exactClearedMap() }.getOrDefault(false)
        synchronized(uncertainCommits) {
            if (verified) uncertainCommits.remove(prefs) else uncertainCommits[prefs] = true
        }
        if (verified) lock.publishCaptureEnabled(true)
        verified
    }

    override fun isClearedForWipe(): Boolean =
        !commitUncertain() && exactClearedMap()

    override fun replaceAppSettingsForReconfigure(draft: AppSettingsDraft): Boolean =
        lock.delegate.withLock {
            if (!isClearedForWipe()) return@withLock false
            val committed = committer.commit(AppSettings.putDraft(prefs.edit(), draft))
            val verified = committed && runCatching { configuredMapMatches(draft) }.getOrDefault(false)
            synchronized(uncertainCommits) {
                if (verified) uncertainCommits.remove(prefs) else uncertainCommits[prefs] = true
            }
            if (verified) lock.publishCaptureEnabled(true)
            verified
        }

    override fun isConfiguredAfterWipe(draft: AppSettingsDraft): Boolean =
        !commitUncertain() && configuredMapMatches(draft)

    private fun exactClearedMap(): Boolean {
        val all = prefs.all
        return all.size == 1 &&
            LegacyMigrationMarker.parse(all[K_MIGRATION_VERSION]) == LegacySecretMigrator.TARGET_VERSION
    }

    private fun configuredMapMatches(draft: AppSettingsDraft): Boolean =
        AppSettings.matchesReconfiguredMap(
            prefs.all,
            draft,
            K_MIGRATION_VERSION,
            LegacySecretMigrator.TARGET_VERSION
        )

    companion object {
        const val K_MIGRATION_VERSION = "secret_migration_version"
        const val K_OPENROUTER_KEY = "openrouter_key"
        const val K_JUDGE_KEY = "judge_key"
        const val K_REPLY_KEY = "reply_key"
        const val K_VISION_KEY = "vision_key"
        private const val K_JUDGE_PROVIDER = "judge_provider"
        private const val K_JUDGE_BASE = "judge_base_url"
        private const val K_JUDGE_MODEL = "judge_model"
        private const val K_REPLY_BASE = "reply_base_url"
        private const val K_REPLY_MODEL = "reply_model"
        private const val K_VISION_BASE = "vision_base_url"
        private const val K_VISION_MODEL = "vision_model"
        private val uncertainCommits = Collections.synchronizedMap(
            WeakHashMap<SharedPreferences, Boolean>())
    }
}

internal object LegacyMigrationMarker {
    fun parse(raw: Any?): Int = when (raw) {
        null -> 0
        is Int -> if (raw >= 0) raw else throw LegacyStateException()
        else -> throw LegacyStateException()
    }
}

private class LegacyStateException : IllegalStateException()

internal fun interface LegacyCommitter {
    fun commit(editor: SharedPreferences.Editor): Boolean

    companion object {
        val Durable = LegacyCommitter(SharedPreferences.Editor::commit)
    }
}

private fun com.jev.probe.settings.SettingsFailure.toSecretFailure(): SecretFailure = when (this) {
    com.jev.probe.settings.SettingsFailure.UNSUPPORTED_VERSION -> SecretFailure.UNSUPPORTED_VERSION
    com.jev.probe.settings.SettingsFailure.VERSION_OVERFLOW -> SecretFailure.VERSION_OVERFLOW
    com.jev.probe.settings.SettingsFailure.RECOVERY_REQUIRED -> SecretFailure.RECOVERY_REQUIRED
    com.jev.probe.settings.SettingsFailure.KEY_UNAVAILABLE -> SecretFailure.KEY_UNAVAILABLE
    com.jev.probe.settings.SettingsFailure.CORRUPT_CIPHERTEXT -> SecretFailure.CORRUPT_CIPHERTEXT
    com.jev.probe.settings.SettingsFailure.VERIFICATION_FAILED -> SecretFailure.VERIFICATION_FAILED
    com.jev.probe.settings.SettingsFailure.WIPE_IN_PROGRESS -> SecretFailure.RECOVERY_REQUIRED
    else -> SecretFailure.STORAGE_FAILURE
}

private fun Throwable.toSecretFailure(): SecretFailure = when (this) {
    is SecretCodecException -> reason
    is LegacyStateException -> SecretFailure.CORRUPT_LEGACY_STATE
    is com.jev.probe.settings.ModelSettingsException -> reason.toSecretFailure()
    else -> SecretFailure.STORAGE_FAILURE
}
