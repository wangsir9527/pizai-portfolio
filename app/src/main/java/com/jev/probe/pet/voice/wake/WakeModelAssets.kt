package com.jev.probe.pet.voice.wake

import android.content.res.AssetManager
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal fun verifyWakeArtifact(input: InputStream, bytes: Long, sha256: String): Boolean {
    if (bytes < 0 || !sha256.matches(Regex("[0-9a-f]{64}"))) return false
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    var count = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        count += read
        if (count > bytes) return false
        digest.update(buffer, 0, read)
    }
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    return count == bytes && actual == sha256
}

internal fun verifyWakeKeywords(tokens: String, keywords: String): Boolean {
    // This feature must not inherit the upstream demo's additional wake phrases.
    if (keywords != "p í z ǎi @皮崽\n") return false
    val vocabulary = mutableMapOf<String, Int>()
    val ids = mutableSetOf<Int>()
    for (line in tokens.lineSequence().filter { it.isNotBlank() }) {
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size != 2) return false
        val id = fields[1].toIntOrNull() ?: return false
        if (id < 0 || !ids.add(id) || vocabulary.put(fields[0], id) != null) return false
    }
    return vocabulary["<blk>"] == 0 && listOf("p", "í", "z", "ǎi").all { it in vocabulary }
}

internal object WakeModelAssets {
    const val DIRECTORY = "voice/kws"
    const val ENCODER = "$DIRECTORY/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER = "$DIRECTORY/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val JOINER = "$DIRECTORY/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val TOKENS = "$DIRECTORY/tokens.txt"
    const val KEYWORDS = "$DIRECTORY/keywords.txt"

    private data class Artifact(val path: String, val bytes: Long, val sha256: String)
    private val artifacts = listOf(
        Artifact(ENCODER, 4777666, "dd784973fc9d2fabb3b800d6dcd20fc3b0ca84f8e2415afe54b032878e447f4d"),
        Artifact(DECODER, 181069, "ed83454004d5bd16d831eaf00adcd181ed7734886aab6ef440f3ffa5aa3cfe3b"),
        Artifact(JOINER, 65242, "f79760052b87239e325f0567c752ad3130b30d92effb847d4307743c20c59a24"),
        Artifact(TOKENS, 1627, "72316508d9119696145abc6f1f8cdc46287535c34e5ce7e595f845cb1499cf2e"),
        Artifact(KEYWORDS, 19, "4c4dad9f5b938f356ecf2698fbddfbf818d646c174b3f4d614677c2224c274e1"),
    )

    fun verify(assets: AssetManager) {
        try {
            for (artifact in artifacts) {
                if (!assets.open(artifact.path).use { verifyWakeArtifact(it, artifact.bytes, artifact.sha256) }) {
                    throw WakeException(WakeProblem.MODEL)
                }
            }
            val tokens = assets.open(TOKENS).use { it.readBytes().toString(Charsets.UTF_8) }
            val keywords = assets.open(KEYWORDS).use { it.readBytes().toString(Charsets.UTF_8) }
            if (!verifyWakeKeywords(tokens, keywords)) throw WakeException(WakeProblem.MODEL)
        } catch (_: IOException) { throw WakeException(WakeProblem.MODEL) }
    }
}
