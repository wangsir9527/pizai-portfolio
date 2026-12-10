package com.jev.probe.settings

import com.jev.probe.jev.HttpJson
import com.jev.probe.json.StrictJsonObject
import com.jev.probe.json.StrictJsonReader
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.integration.model.ModelRoute
import com.jev.probe.security.SecretCodec
import com.jev.probe.security.SecretCodecException
import com.jev.probe.security.SecretFailure
import com.jev.probe.security.SecretId
import com.jev.probe.security.MigrationCheckpoint
import com.jev.probe.security.MigrationStage
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class EndpointSettings(
    val provider: String,
    val baseUrl: String,
    val model: String
)

data class SettingsDraft(
    val version: Long = 0,
    val judge: EndpointSettings,
    val reply: EndpointSettings,
    val vision: EndpointSettings,
    val keys: Map<SecretId, String>
)

data class StoredModelSettings(
    val version: Long,
    val judge: EndpointSettings,
    val reply: EndpointSettings,
    val vision: EndpointSettings,
    val encryptedKeys: Map<SecretId, String>
)

enum class SettingsFailure {
    UNSUPPORTED_VERSION,
    VERSION_OVERFLOW,
    RECOVERY_REQUIRED,
    MIGRATION_REQUIRED,
    INVALID_PROVIDER,
    INVALID_URL,
    INVALID_MODEL,
    INVALID_KEYS,
    KEY_UNAVAILABLE,
    CORRUPT_CIPHERTEXT,
    STORAGE_FAILURE,
    VERIFICATION_FAILED,
    WIPE_IN_PROGRESS
}

sealed interface SettingsSaveResult {
    data class Saved(val version: Long) : SettingsSaveResult
    data class Failed(val reason: SettingsFailure) : SettingsSaveResult
}

class ModelSettingsException(
    val reason: SettingsFailure,
    cause: Throwable? = null
) : RuntimeException(reason.name, cause)

interface ModelSettingsStore {
    suspend fun replaceValidated(draft: SettingsDraft): SettingsSaveResult
}

interface ModelSettingsFile {
    fun exists(): Boolean
    fun read(): ByteArray?
    fun replace(content: ByteArray)
    /** Restore [previous], or delete the canonical file when it is null, and verify the result. */
    fun restore(previous: ByteArray?): Boolean
    fun clearToTombstone(): Boolean
    fun isExactTombstone(): Boolean
}

class ModelSettingsLock internal constructor(internal val delegate: ReentrantLock = ReentrantLock()) {
    @Volatile internal var wipeBlocked: Boolean = false
    private val captureEnabledEffective = AtomicReference<Boolean?>(null)

    internal fun initializeCaptureEnabled(effective: Boolean) {
        captureEnabledEffective.compareAndSet(null, effective)
    }

    internal fun captureEnabledSnapshot(): Boolean =
        checkNotNull(captureEnabledEffective.get())

    internal fun publishCaptureEnabled(effective: Boolean) {
        captureEnabledEffective.set(effective)
    }
}

internal enum class ModelWipeResult {
    CLEARED,
    MODEL_SNAPSHOT_FAILED,
    SETTINGS_FAILED,
    KEYSTORE_FAILED
}

class StoredModelEndpointProvider : ModelEndpointProvider {
    private val active = AtomicReference<SettingsDraft?>(null)

    override fun endpoint(route: ModelRoute): ModelEndpoint {
        val draft = active.get() ?: return ModelEndpoint("", "", "", emptyMap())
        val endpoint = when (route) {
            ModelRoute.JUDGE -> draft.judge
            ModelRoute.REPLY, ModelRoute.BEHAVIOR -> draft.reply
        }
        val key = when (route) {
            ModelRoute.JUDGE -> draft.keys.getValue(SecretId.JUDGE_API_KEY)
            ModelRoute.REPLY, ModelRoute.BEHAVIOR ->
                draft.keys.getValue(SecretId.REPLY_API_KEY)
                    .ifBlank { draft.keys.getValue(SecretId.JUDGE_API_KEY) }
        }
        val url = endpointUrl(route, endpoint)
        return ModelEndpoint(url, endpoint.model, key, HttpJson.headersFor(url))
    }

    fun currentDraft(): SettingsDraft? = active.get()?.let { draft ->
        draft.copy(keys = draft.keys.toMap())
    }

    fun hasJudgeKey(): Boolean = active.get()?.keys?.get(SecretId.JUDGE_API_KEY)?.isNotBlank() == true

    internal fun activate(draft: SettingsDraft) {
        active.set(draft.copy(keys = draft.keys.toMap()))
    }

    internal fun deactivate() {
        active.set(null)
    }
}

class DraftModelEndpointProvider(draft: SettingsDraft) : ModelEndpointProvider {
    private val delegate = StoredModelEndpointProvider().apply { activate(draft) }
    override fun endpoint(route: ModelRoute) = delegate.endpoint(route)
}

class AtomicModelSettingsStore(
    private val file: ModelSettingsFile,
    private val codec: SecretCodec,
    private val provider: StoredModelEndpointProvider,
    internal val lock: ModelSettingsLock,
    private val migrationComplete: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ModelSettingsStore {
    override suspend fun replaceValidated(draft: SettingsDraft): SettingsSaveResult = withContext(ioDispatcher) {
        lock.delegate.withLock {
            if (lock.wipeBlocked || file.isExactTombstone()) {
                lock.wipeBlocked = true
                provider.deactivate()
                return@withLock SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS)
            }
            if (!migrationComplete()) return@withLock SettingsSaveResult.Failed(SettingsFailure.MIGRATION_REQUIRED)
            val old = readValidatedLockedOrNull()
                ?: if (file.exists()) return@withLock SettingsSaveResult.Failed(lastFailure) else null
            val version = nextVersion(old?.first?.version ?: 0)
                ?: return@withLock SettingsSaveResult.Failed(SettingsFailure.VERSION_OVERFLOW)
            writeLocked(draft, version, activate = true,
                checkpoint = MigrationCheckpoint.None)
        }
    }

    internal suspend fun clearForWipe(
        legacy: LegacySecretPreferences,
        deleteAlias: () -> Boolean,
        aliasExists: () -> Boolean
    ): ModelWipeResult = withContext(ioDispatcher) {
        lock.delegate.withLock { clearForWipeLocked(legacy, deleteAlias, aliasExists) }
    }

    internal fun clearForWipeLocked(
        legacy: LegacySecretPreferences,
        deleteAlias: () -> Boolean,
        aliasExists: () -> Boolean
    ): ModelWipeResult {
        lock.wipeBlocked = true
        provider.deactivate()
        if (!file.isExactTombstone() &&
            (!file.clearToTombstone() || !file.isExactTombstone())) {
            return ModelWipeResult.MODEL_SNAPSHOT_FAILED
        }
        val prefsCleared = try {
            legacy.clearForWipe() && legacy.isClearedForWipe()
        } catch (_: Exception) {
            false
        }
        if (!prefsCleared) return ModelWipeResult.SETTINGS_FAILED
        val deleted = try { deleteAlias() } catch (_: Exception) { false }
        val stillExists = try { aliasExists() } catch (_: Exception) { true }
        if (!deleted || stillExists) return ModelWipeResult.KEYSTORE_FAILED
        if (provider.currentDraft() != null || !file.isExactTombstone()) {
            return ModelWipeResult.MODEL_SNAPSHOT_FAILED
        }
        if (!runCatching { legacy.isClearedForWipe() }.getOrDefault(false)) {
            return ModelWipeResult.SETTINGS_FAILED
        }
        return ModelWipeResult.CLEARED
    }

    internal suspend fun replaceClearedWithValidatedSettings(
        draft: SettingsDraft,
        appDraft: AppSettingsDraft,
        legacy: LegacySecretPreferences,
        cleanupAlias: () -> Boolean,
        aliasExists: () -> Boolean,
        afterConfigured: suspend () -> Unit
    ): SettingsSaveResult {
        currentCoroutineContext().ensureActive()
        val result = withContext(NonCancellable + ioDispatcher) {
            lock.delegate.withLock {
                val clearedPrefs = runCatching { legacy.isClearedForWipe() }.getOrDefault(false)
                if (!clearedPrefs || !file.isExactTombstone()) {
                    return@withLock SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS)
                }
                // The durable marker+tombstone pair is authoritative after a
                // process rebuild, before this shared in-memory lock is fenced.
                lock.wipeBlocked = true
                provider.deactivate()
                validate(draft)?.let { return@withLock SettingsSaveResult.Failed(it) }
                if (draft.keys.getValue(SecretId.JUDGE_API_KEY).isBlank()) {
                    return@withLock SettingsSaveResult.Failed(SettingsFailure.INVALID_KEYS)
                }
                val appSaved = try {
                    legacy.replaceAppSettingsForReconfigure(appDraft) &&
                        legacy.isConfiguredAfterWipe(appDraft)
                } catch (_: Exception) {
                    false
                }
                if (!appSaved) {
                    return@withLock if (restoreClearedAfterFailedReconfigure(
                            legacy, cleanupAlias, aliasExists)) {
                        SettingsSaveResult.Failed(SettingsFailure.STORAGE_FAILURE)
                    } else {
                        SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED)
                    }
                }
                val saved = writeLocked(
                    draft = draft,
                    version = 1L,
                    activate = false,
                    checkpoint = MigrationCheckpoint.None
                )
                if (saved !is SettingsSaveResult.Saved) {
                    return@withLock if (restoreClearedAfterFailedReconfigure(
                            legacy, cleanupAlias, aliasExists)) {
                        saved
                    } else {
                        SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED)
                    }
                }
                val prepared = readValidatedLockedOrNull()
                val appVerified = try {
                    legacy.isConfiguredAfterWipe(appDraft)
                } catch (_: Exception) {
                    false
                }
                if (prepared == null || !appVerified) {
                    return@withLock if (restoreClearedAfterFailedReconfigure(
                            legacy, cleanupAlias, aliasExists)) {
                        SettingsSaveResult.Failed(SettingsFailure.VERIFICATION_FAILED)
                    } else {
                        SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED)
                    }
                }
                provider.activate(prepared.second)
                lock.wipeBlocked = false
                saved
            }
        }
        if (result is SettingsSaveResult.Saved) {
            try {
                withContext(NonCancellable) { afterConfigured() }
            } catch (_: Exception) {
                // Both durable layers are already committed. A one-shot fence
                // notification failure cannot truthfully turn Saved into unsaved.
            }
        }
        return result
    }

    @Volatile private var lastFailure = SettingsFailure.STORAGE_FAILURE

    internal fun stageMigrationLocked(
        draft: SettingsDraft,
        checkpoint: MigrationCheckpoint
    ): SettingsSaveResult {
        val old = readValidatedLockedOrNull()
        if (file.exists() && old == null) return SettingsSaveResult.Failed(lastFailure)
        if (old?.second?.sameConfiguration(draft) == true) return SettingsSaveResult.Saved(old.first.version)
        val version = nextVersion(old?.first?.version ?: 0)
            ?: return SettingsSaveResult.Failed(SettingsFailure.VERSION_OVERFLOW)
        return writeLocked(draft, version, activate = false, checkpoint)
    }

    internal fun loadAndActivateLocked(): StoredModelSettings {
        if (lock.wipeBlocked) {
            provider.deactivate()
            throw ModelSettingsException(SettingsFailure.WIPE_IN_PROGRESS)
        }
        val pair = readValidatedLockedOrNull() ?: run {
            provider.deactivate()
            throw ModelSettingsException(lastFailure)
        }
        provider.activate(pair.second)
        return pair.first
    }

    internal fun isExactTombstoneLocked(): Boolean = file.isExactTombstone()

    internal fun blockForWipeLocked() {
        lock.wipeBlocked = true
        provider.deactivate()
    }

    private fun writeLocked(
        draft: SettingsDraft,
        version: Long,
        activate: Boolean,
        checkpoint: MigrationCheckpoint
    ): SettingsSaveResult {
        validate(draft)?.let { return SettingsSaveResult.Failed(it) }
        val oldBytes = runCatching { file.read() }.getOrElse {
            return SettingsSaveResult.Failed(SettingsFailure.STORAGE_FAILURE)
        }
        var writeAttempted = false
        return try {
            val encrypted = linkedMapOf<SecretId, String>()
            SecretId.entries.forEach { id ->
                encrypted[id] = codec.seal(id, draft.keys.getValue(id))
                checkpoint.reached(when (id) {
                    SecretId.JUDGE_API_KEY -> MigrationStage.SEALED_JUDGE
                    SecretId.REPLY_API_KEY -> MigrationStage.SEALED_REPLY
                    SecretId.VISION_API_KEY -> MigrationStage.SEALED_VISION
                })
            }
            // A codec that cannot immediately authenticate every independently
            // bound value must never get a chance to replace the old file.
            SecretId.entries.forEach { id ->
                if (codec.open(id, encrypted.getValue(id)) != draft.keys.getValue(id))
                    throw SecretCodecException(SecretFailure.VERIFICATION_FAILED)
            }
            val stored = StoredModelSettings(version, draft.judge, draft.reply, draft.vision, encrypted)
            val canonical = ModelSettingsJson.encode(stored)
            writeAttempted = true
            file.replace(canonical)
            checkpoint.reached(MigrationStage.SNAPSHOT_COMMITTED)
            val committed = try { file.read() } catch (error: Exception) {
                throw ModelSettingsException(SettingsFailure.VERIFICATION_FAILED, error)
            }
            if (committed == null || !committed.contentEquals(canonical))
                throw ModelSettingsException(SettingsFailure.VERIFICATION_FAILED)
            if (activate) provider.activate(draft.copy(version = version, keys = draft.keys.toMap()))
            SettingsSaveResult.Saved(version)
        } catch (error: Exception) {
            if (!writeAttempted) return SettingsSaveResult.Failed(error.toSettingsFailure())
            if (runCatching { file.restore(oldBytes) }.getOrDefault(false))
                SettingsSaveResult.Failed(error.toSettingsFailure())
            else {
                provider.deactivate()
                SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED)
            }
        }
    }

    private fun readValidatedLockedOrNull(): Pair<StoredModelSettings, SettingsDraft>? {
        lastFailure = SettingsFailure.STORAGE_FAILURE
        val bytes = try { file.read() ?: return null } catch (_: Exception) { return null }
        return try {
            val stored = ModelSettingsJson.decode(bytes)
            val draft = stored.decrypt(codec)
            validate(draft)?.let { throw ModelSettingsException(it) }
            stored to draft
        } catch (error: Exception) {
            lastFailure = error.toSettingsFailure()
            null
        }
    }

    private fun restoreClearedAfterFailedReconfigure(
        legacy: LegacySecretPreferences,
        cleanupAlias: () -> Boolean,
        aliasExists: () -> Boolean
    ): Boolean = clearForWipeLocked(legacy, cleanupAlias, aliasExists) == ModelWipeResult.CLEARED
}

internal sealed interface ModelSettingsDocument {
    data class Settings(val value: StoredModelSettings) : ModelSettingsDocument
    data object Cleared : ModelSettingsDocument
}

private const val CLEARED_JSON = "{\"schemaVersion\":1,\"state\":\"CLEARED\"}"
internal val CLEARED_BYTES: ByteArray
    get() = CLEARED_JSON.toByteArray(Charsets.UTF_8)

internal object ModelSettingsJson {
    fun encode(settings: StoredModelSettings): ByteArray = JSONObject()
        .put("schemaVersion", 1)
        .put("version", settings.version)
        .put("judge", endpoint(settings.judge))
        .put("reply", endpoint(settings.reply))
        .put("vision", endpoint(settings.vision))
        .put("encryptedKeys", JSONObject().apply {
            SecretId.entries.forEach { put(it.name, settings.encryptedKeys.getValue(it)) }
        })
        .toString().toByteArray(Charsets.UTF_8)
        .also {
            if (it.size > MAX_SNAPSHOT_BYTES)
                throw ModelSettingsException(SettingsFailure.STORAGE_FAILURE)
        }

    fun decode(bytes: ByteArray): StoredModelSettings =
        when (val document = decodeDocument(bytes)) {
            is ModelSettingsDocument.Settings -> document.value
            ModelSettingsDocument.Cleared -> throw ModelSettingsException(SettingsFailure.WIPE_IN_PROGRESS)
        }

    fun decodeDocument(bytes: ByteArray): ModelSettingsDocument {
        if (bytes.contentEquals(CLEARED_BYTES)) return ModelSettingsDocument.Cleared
        return ModelSettingsDocument.Settings(decodeSettings(bytes))
    }

    private fun decodeSettings(bytes: ByteArray): StoredModelSettings {
        try {
            val root = StrictJsonReader.parseObject(bytes, MAX_SNAPSHOT_BYTES)
            root.requireKeys(TOP_LEVEL_KEYS)
            if (root.int("schemaVersion") != 1)
                throw ModelSettingsException(SettingsFailure.UNSUPPORTED_VERSION)
            val version = root.long("version")
            if (version < 1) throw ModelSettingsException(SettingsFailure.STORAGE_FAILURE)
            val keys = root.objectValue("encryptedKeys")
            keys.requireKeys(SECRET_KEYS)
            return StoredModelSettings(
                version,
                endpoint(root.objectValue("judge")),
                endpoint(root.objectValue("reply")),
                endpoint(root.objectValue("vision")),
                SecretId.entries.associateWith { keys.string(it.name) }
            )
        } catch (error: ModelSettingsException) {
            throw error
        } catch (error: Exception) {
            throw ModelSettingsException(SettingsFailure.STORAGE_FAILURE, error)
        }
    }

    private fun endpoint(value: EndpointSettings) = JSONObject()
        .put("provider", value.provider)
        .put("baseUrl", value.baseUrl)
        .put("model", value.model)

    private fun endpoint(value: StrictJsonObject): EndpointSettings {
        value.requireKeys(ENDPOINT_KEYS)
        return EndpointSettings(
            value.string("provider"), value.string("baseUrl"), value.string("model"))
    }

    private fun StrictJsonObject.requireKeys(expected: Set<String>) {
        if (keys() != expected) throw ModelSettingsException(SettingsFailure.STORAGE_FAILURE)
    }

    private const val MAX_SNAPSHOT_BYTES = 64 * 1024
    private val TOP_LEVEL_KEYS = setOf(
        "schemaVersion", "version", "judge", "reply", "vision", "encryptedKeys")
    private val ENDPOINT_KEYS = setOf("provider", "baseUrl", "model")
    private val SECRET_KEYS = SecretId.entries.mapTo(linkedSetOf()) { it.name }
}

private fun StoredModelSettings.decrypt(codec: SecretCodec) = SettingsDraft(
    version, judge, reply, vision,
    SecretId.entries.associateWith { codec.open(it, encryptedKeys.getValue(it)) })

private fun SettingsDraft.sameConfiguration(other: SettingsDraft): Boolean =
    judge == other.judge && reply == other.reply && vision == other.vision && keys == other.keys

private fun validate(draft: SettingsDraft): SettingsFailure? {
    if (draft.keys.keys != SecretId.entries.toSet()) return SettingsFailure.INVALID_KEYS
    if (draft.judge.provider !in setOf("openrouter", "typesafe", "custom") ||
        draft.reply.provider != "openai" || draft.vision.provider != "openai")
        return SettingsFailure.INVALID_PROVIDER
    listOf(draft.judge, draft.reply, draft.vision).forEach { endpoint ->
        if (endpoint.model.isBlank()) return SettingsFailure.INVALID_MODEL
        val uri = runCatching { URI(endpoint.baseUrl.trim()) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank())
            return SettingsFailure.INVALID_URL
    }
    return null
}

private fun endpointUrl(route: ModelRoute, endpoint: EndpointSettings): String {
    val base = endpoint.baseUrl.trim().trimEnd('/')
    return when (route) {
        ModelRoute.JUDGE -> when (endpoint.provider) {
            "typesafe" -> "$base/v1/systemone"
            "custom" -> endpoint.baseUrl.trim()
            else -> "$base/alpha/decisions"
        }
        ModelRoute.REPLY, ModelRoute.BEHAVIOR -> "$base/chat/completions"
    }
}

private fun Throwable.toSettingsFailure(): SettingsFailure = when (this) {
    is ModelSettingsException -> reason
    is SecretCodecException -> when (reason) {
        SecretFailure.UNSUPPORTED_VERSION -> SettingsFailure.UNSUPPORTED_VERSION
        SecretFailure.CORRUPT_LEGACY_STATE -> SettingsFailure.STORAGE_FAILURE
        SecretFailure.VERSION_OVERFLOW -> SettingsFailure.VERSION_OVERFLOW
        SecretFailure.RECOVERY_REQUIRED -> SettingsFailure.RECOVERY_REQUIRED
        SecretFailure.KEY_UNAVAILABLE -> SettingsFailure.KEY_UNAVAILABLE
        SecretFailure.CORRUPT_CIPHERTEXT -> SettingsFailure.CORRUPT_CIPHERTEXT
        SecretFailure.STORAGE_FAILURE -> SettingsFailure.STORAGE_FAILURE
        SecretFailure.VERIFICATION_FAILED -> SettingsFailure.VERIFICATION_FAILED
    }
    else -> SettingsFailure.STORAGE_FAILURE
}

private fun nextVersion(current: Long): Long? = try {
    Math.addExact(current, 1L)
} catch (_: ArithmeticException) {
    null
}
