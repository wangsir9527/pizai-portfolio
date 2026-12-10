package com.jev.probe.settings

import com.jev.probe.security.SecretId
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSettingsJsonStrictTest {
    @Test fun `encoder refuses snapshots that the strict decoder cannot load later`() {
        val oversized = StoredModelSettings(
            version = 1,
            judge = EndpointSettings("openrouter", "https://judge.example/${"x".repeat(70_000)}", "judge"),
            reply = EndpointSettings("openai", "https://reply.example/v1", "reply"),
            vision = EndpointSettings("openai", "https://vision.example/v1", "vision"),
            encryptedKeys = SecretId.entries.associateWith { "sealed" })

        assertTrue(runCatching { ModelSettingsJson.encode(oversized) }.isFailure)
    }

    @Test fun `malformed UTF-8 is rejected instead of replacement-decoded`() {
        val bytes = validJson().toByteArray(Charsets.UTF_8)
        val marker = "judge-model".toByteArray(Charsets.UTF_8)
        val index = bytes.indexOfSequence(marker)
        bytes[index] = 0xC3.toByte()

        assertRejected(bytes)
    }

    @Test fun `schema and version require exact JSON integers`() {
        assertRejected(validJson().replace("\"schemaVersion\":1", "\"schemaVersion\":1.5"))
        assertRejected(validJson().replace("\"version\":1", "\"version\":\"1\""))
    }

    @Test fun `endpoint and ciphertext fields require real strings`() {
        assertRejected(validJson().replace("\"model\":\"judge-model\"", "\"model\":true"))
        assertRejected(validJson().replace(
            "\"JUDGE_API_KEY\":\"JUDGE_API_KEY:judge\"",
            "\"JUDGE_API_KEY\":7"))
    }

    @Test fun `escaped duplicate keys are rejected recursively`() {
        assertRejected(validJson().replace(
            "\"model\":\"judge-model\"",
            "\"model\":\"shadow\",\"\\u006dodel\":\"judge-model\""))
    }

    @Test fun `v1 rejects unknown keys at every object level`() {
        assertRejected(validJson().replaceFirst("{", "{\"future\":true,"))
        assertRejected(validJson().replace(
            "\"judge\":{", "\"judge\":{\"future\":true,"))
        assertRejected(validJson().replace(
            "\"encryptedKeys\":{", "\"encryptedKeys\":{\"FUTURE\":\"x\","))
    }

    @Test fun `v1 rejects missing keys instead of accepting a partial snapshot`() {
        assertRejected(validJson().replace(
            ",\"VISION_API_KEY\":\"VISION_API_KEY:vision\"", ""))
        assertRejected(validJson().replace(
            ",\"vision\":{\"provider\":\"openai\",\"baseUrl\":\"https://vision.example/v1\",\"model\":\"vision-model\"}",
            ""))
    }

    private fun assertRejected(json: String) = assertRejected(json.toByteArray(Charsets.UTF_8))

    private fun assertRejected(bytes: ByteArray) {
        assertTrue("Malformed snapshot was accepted", runCatching { ModelSettingsJson.decode(bytes) }.isFailure)
    }

    private fun validJson(): String =
        "{\"schemaVersion\":1,\"version\":1," +
            "\"judge\":{\"provider\":\"openrouter\",\"baseUrl\":\"https://judge.example\",\"model\":\"judge-model\"}," +
            "\"reply\":{\"provider\":\"openai\",\"baseUrl\":\"https://reply.example/v1\",\"model\":\"reply-model\"}," +
            "\"vision\":{\"provider\":\"openai\",\"baseUrl\":\"https://vision.example/v1\",\"model\":\"vision-model\"}," +
            "\"encryptedKeys\":{\"JUDGE_API_KEY\":\"JUDGE_API_KEY:judge\"," +
            "\"REPLY_API_KEY\":\"REPLY_API_KEY:reply\"," +
            "\"VISION_API_KEY\":\"VISION_API_KEY:vision\"}}"

    private fun ByteArray.indexOfSequence(sequence: ByteArray): Int {
        for (index in 0..size - sequence.size) {
            if (sequence.indices.all { this[index + it] == sequence[it] }) return index
        }
        error("sequence missing")
    }
}
