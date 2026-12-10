package com.jev.probe.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidKeystoreSecretCodecTest {
    private lateinit var alias: String
    private lateinit var codec: AndroidKeystoreSecretCodec

    @Before fun setUp() {
        alias = "pet_model_secrets_test_${UUID.randomUUID()}"
        codec = AndroidKeystoreSecretCodec(alias)
    }

    @After fun tearDown() { codec.deleteAliasForTest() }

    @Test fun roundTripAndSecretIdAadBinding() {
        val judge = codec.seal(SecretId.JUDGE_API_KEY, "judge-secret")
        assertEquals("judge-secret", codec.open(SecretId.JUDGE_API_KEY, judge))
        assertTrue(runCatching { codec.open(SecretId.REPLY_API_KEY, judge) }.exceptionOrNull()
            is SecretCodecException)
    }

    @Test fun providerGeneratedNonceKeepsV1RoundTripAndChangesOnEverySeal() {
        val first = codec.seal(SecretId.JUDGE_API_KEY, "diagnostic-secret")
        val second = codec.seal(SecretId.JUDGE_API_KEY, "diagnostic-secret")
        val firstParts = first.split(':')
        val secondParts = second.split(':')

        assertEquals("v1", firstParts[0])
        assertEquals(12, java.util.Base64.getUrlDecoder().decode(firstParts[2]).size)
        assertNotEquals(firstParts[2], secondParts[2])
        val rebuilt = AndroidKeystoreSecretCodec(alias)
        assertEquals("diagnostic-secret", rebuilt.open(SecretId.JUDGE_API_KEY, first))
        assertEquals("diagnostic-secret", rebuilt.open(SecretId.JUDGE_API_KEY, second))
    }

    @Test fun bitFlipAndMissingAliasFailClosed() {
        val blob = codec.seal(SecretId.VISION_API_KEY, "vision-secret")
        val parts = blob.split(':').toMutableList()
        val encrypted = java.util.Base64.getUrlDecoder().decode(parts[3])
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        parts[3] = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(encrypted)
        val flipped = parts.joinToString(":")
        assertTrue(runCatching { codec.open(SecretId.VISION_API_KEY, flipped) }.exceptionOrNull()
            is SecretCodecException)

        codec.deleteAliasForTest()
        val error = runCatching { codec.open(SecretId.VISION_API_KEY, blob) }.exceptionOrNull()
        assertEquals(SecretFailure.KEY_UNAVAILABLE, (error as SecretCodecException).reason)
    }

    @Test fun twoInstancesCreateAndUseOneAliasWithoutLosingAnySecret() {
        val second = AndroidKeystoreSecretCodec(alias)
        val executor = Executors.newFixedThreadPool(6)
        try {
            val calls = (0 until 24).map { index -> Callable {
                val id = SecretId.entries[index % SecretId.entries.size]
                val owner = if (index % 2 == 0) codec else second
                val plaintext = "secret-$index"
                owner.open(id, owner.seal(id, plaintext))
            } }
            assertEquals((0 until 24).map { "secret-$it" }, executor.invokeAll(calls).map { it.get() })
        } finally {
            executor.shutdownNow()
        }
    }
}
