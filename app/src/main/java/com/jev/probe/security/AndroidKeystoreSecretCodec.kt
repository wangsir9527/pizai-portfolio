package com.jev.probe.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidKeystoreSecretCodec(
    private val alias: String = PRODUCTION_ALIAS
) : SecretCodec {
    override fun seal(id: SecretId, plaintext: String): String {
        // Blank optional keys carry no secret material. Keeping them out of the
        // vendor Keystore also avoids zero-length AES/GCM failures seen on some
        // Android implementations during first-run migration.
        if (plaintext.isEmpty()) return "$EMPTY_FORMAT:${id.name}"
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // Android Keystore's randomized-encryption policy rejects caller IVs.
            // Let the provider generate the nonce; keep the existing v1 format.
            cipher.init(Cipher.ENCRYPT_MODE, keyForSeal())
            val iv = cipher.iv
            check(iv.size == IV_BYTES)
            cipher.updateAAD(aad(id))
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            return listOf(FORMAT, id.name, encode(iv), encode(ciphertext)).joinToString(":")
        } catch (error: SecretCodecException) {
            throw error
        } catch (error: Exception) {
            throw SecretCodecException(SecretFailure.KEY_UNAVAILABLE, error)
        }
    }

    override fun open(id: SecretId, blob: String): String {
        if (blob == "$EMPTY_FORMAT:${id.name}") return ""
        val parts = blob.split(':')
        if (parts.size != 4 || parts[0] != FORMAT || parts[1] != id.name)
            throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT)
        val iv = decode(parts[2])
        val ciphertext = decode(parts[3])
        if (iv.size != IV_BYTES || ciphertext.size < TAG_BITS / 8)
            throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT)
        val key = keyForOpen()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad(id))
            cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
        } catch (error: Exception) {
            throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT, error)
        }
    }

    /** Test aliases are unique; production code never exposes or calls this. */
    fun deleteAliasForTest() {
        require(alias != PRODUCTION_ALIAS)
        aliasLock().run {
            synchronized(this) {
                keyStore().let { if (it.containsAlias(alias)) it.deleteEntry(alias) }
            }
        }
    }

    fun deleteProductionAliasForWipe(): Boolean {
        check(alias == PRODUCTION_ALIAS)
        return deleteConfiguredAliasForWipe()
    }

    internal fun deleteConfiguredAliasForWipe(): Boolean {
        return synchronized(aliasLock()) {
            try {
                val store = keyStore()
                if (store.containsAlias(alias)) store.deleteEntry(alias)
                !store.containsAlias(alias)
            } catch (_: Exception) {
                false
            }
        }
    }

    fun productionAliasExists(): Boolean {
        check(alias == PRODUCTION_ALIAS)
        return configuredAliasExists()
    }

    internal fun configuredAliasExists(): Boolean {
        return synchronized(aliasLock()) {
            try {
                keyStore().containsAlias(alias)
            } catch (_: Exception) {
                true
            }
        }
    }

    private fun keyForOpen(): SecretKey = synchronized(aliasLock()) {
        try {
            (keyStore().getKey(alias, null) as? SecretKey)
                ?: throw SecretCodecException(SecretFailure.KEY_UNAVAILABLE)
        } catch (error: SecretCodecException) {
            throw error
        } catch (error: Exception) {
            throw SecretCodecException(SecretFailure.KEY_UNAVAILABLE, error)
        }
    }

    private fun keyForSeal(): SecretKey = synchronized(aliasLock()) {
        val store = keyStore()
        (store.getKey(alias, null) as? SecretKey) ?: try {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generator.generateKey()
        } catch (error: Exception) {
            // Another creator can win between our initial load and generation on
            // vendor providers. Re-read once; never overwrite a key that exists.
            (keyStore().getKey(alias, null) as? SecretKey)
                ?: throw SecretCodecException(SecretFailure.KEY_UNAVAILABLE, error)
        }
    }

    private fun aliasLock(): Any = aliasLocks.getOrPut(alias) { Any() }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun aad(id: SecretId) = "pet-model-settings|$FORMAT|${id.name}".toByteArray(Charsets.UTF_8)

    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun decode(text: String): ByteArray = try {
        Base64.getUrlDecoder().decode(text)
    } catch (error: IllegalArgumentException) {
        throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT, error)
    }

    companion object {
        const val PRODUCTION_ALIAS = "pet_model_secrets_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT = "v1"
        private const val EMPTY_FORMAT = "empty-v1"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private val aliasLocks = ConcurrentHashMap<String, Any>()
    }
}
