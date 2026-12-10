package com.jev.probe.pet.memory.migration

import com.jev.probe.json.StrictJsonArray
import com.jev.probe.json.StrictJsonException
import com.jev.probe.json.StrictJsonObject
import com.jev.probe.json.StrictJsonReader

/** Strict decoder for the non-self-referential completion record. */
internal object LegacyCompleteManifestCodec {
    fun decode(bytes: ByteArray, maxBytes: Int): LegacyBackupManifest? {
        return try {
            val root = StrictJsonReader.parseObject(
                bytes = bytes,
                maxBytes = maxBytes,
                maxItems = MAX_ENTRIES
            )
            if (root.keys() != ROOT_KEYS) return null
            val version = root.int("formatVersion")
            if (version != CanonicalManifest.FORMAT_VERSION) return null
            val hash = root.string("manifestHash")
            if (!HASH.matches(hash)) return null
            val array = root.value("entries") as? StrictJsonArray ?: return null
            val entries = ArrayList<LegacyBackupEntry>(array.values.size)
            val paths = HashSet<String>()
            array.values.forEach { value ->
                val item = value as? StrictJsonObject ?: return null
                if (item.keys() != ENTRY_KEYS) return null
                val relativePath = item.string("relativePath")
                val size = item.long("size")
                val sha = item.string("sha256")
                if (!isSafeRelativePath(relativePath) || size < 0 || !HASH.matches(sha) || !paths.add(relativePath)) {
                    return null
                }
                entries += LegacyBackupEntry(relativePath, size, sha)
            }
            LegacyBackupManifest(version, entries, hash)
        } catch (_: StrictJsonException) {
            null
        }
    }

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || '\\' in path || path.startsWith('/') || path.endsWith('/')) return false
        if (path == COMPLETE_FILE) return false
        return path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    private const val COMPLETE_FILE = "complete.json"
    // notes/contacts plus at most one log and one screen file for each of 10,000 contacts.
    private const val MAX_ENTRIES = 20_002
    private val HASH = Regex("[0-9a-f]{64}")
    private val ROOT_KEYS = setOf("formatVersion", "manifestHash", "entries")
    private val ENTRY_KEYS = setOf("relativePath", "size", "sha256")
}
