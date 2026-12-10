package com.jev.probe.security

enum class SecretId {
    JUDGE_API_KEY,
    REPLY_API_KEY,
    VISION_API_KEY
}

enum class SecretFailure {
    UNSUPPORTED_VERSION,
    CORRUPT_LEGACY_STATE,
    VERSION_OVERFLOW,
    RECOVERY_REQUIRED,
    KEY_UNAVAILABLE,
    CORRUPT_CIPHERTEXT,
    STORAGE_FAILURE,
    VERIFICATION_FAILED
}

class SecretCodecException(
    val reason: SecretFailure,
    cause: Throwable? = null
) : RuntimeException(reason.name, cause)

interface SecretCodec {
    fun seal(id: SecretId, plaintext: String): String
    fun open(id: SecretId, blob: String): String
}

sealed interface SecretMigrationResult {
    data class Ready(val version: Long) : SecretMigrationResult
    data object Cleared : SecretMigrationResult
    data object WipeInProgress : SecretMigrationResult
    data class Failed(val reason: SecretFailure) : SecretMigrationResult
}
