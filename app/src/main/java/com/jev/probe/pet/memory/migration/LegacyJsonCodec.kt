package com.jev.probe.pet.memory.migration

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.json.StrictJsonArray
import com.jev.probe.json.StrictJsonException
import com.jev.probe.json.StrictJsonFailure
import com.jev.probe.json.StrictJsonObject
import com.jev.probe.json.StrictJsonReader
import com.jev.probe.json.StrictJsonString
import java.nio.charset.StandardCharsets
import java.util.Base64

/** One strict decoder shared by migration and the live legacy adapter. */
internal object LegacyJsonCodec {
    fun notes(bytes: ByteArray): List<Note> {
        val values = array(bytes).values
        val ids = HashSet<String>()
        return values.map { value ->
            val obj = value as? StrictJsonObject ?: fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
            requireExactKeys(obj, NOTE_KEYS)
            val id = requiredId(obj)
            if (!ids.add(id)) fail(LegacyMigrationFailureReason.DUPLICATE_ID)
            Note(
                id = id,
                title = obj.stringOrDefault("title", ""),
                content = obj.stringOrDefault("content", ""),
                tags = obj.stringListOrDefault("tags"),
                alwaysOn = obj.booleanOrDefault("alwaysOn", false),
                enabled = obj.booleanOrDefault("enabled", true),
                updatedAt = obj.longOrDefault("updatedAt", 0L)
            )
        }
    }

    fun contacts(bytes: ByteArray): List<Contact> {
        val values = array(bytes).values
        val ids = HashSet<String>()
        return values.map { value ->
            val obj = value as? StrictJsonObject ?: fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
            requireExactKeys(obj, CONTACT_KEYS)
            val id = requiredId(obj)
            if (!isLegalContactId(id)) fail(LegacyMigrationFailureReason.ILLEGAL_CONTACT_ID)
            if (!ids.add(id)) fail(LegacyMigrationFailureReason.DUPLICATE_ID)
            Contact(
                id = id,
                name = obj.stringOrDefault("name", ""),
                aliases = obj.stringListOrDefault("aliases"),
                apps = obj.stringListOrDefault("apps"),
                relationship = obj.stringOrDefault("relationship", ""),
                notes = obj.stringOrDefault("notes", ""),
                autoSummary = obj.stringOrDefault("autoSummary", ""),
                updatedAt = obj.longOrDefault("updatedAt", 0L)
            )
        }
    }

    fun log(contactId: String, bytes: ByteArray): List<LegacyLogRecord> {
        val values = array(bytes).values
        if (values.size > MAX_LOG) fail(LegacyMigrationFailureReason.LOG_LIMIT_EXCEEDED)
        val encodedId = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(contactId.toByteArray(StandardCharsets.UTF_8))
        return values.mapIndexed { index, value ->
            val obj = value as? StrictJsonObject ?: fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
            requireExactKeys(obj, LOG_KEYS)
            val text = obj.stringOrDefault("text", "")
            if (text.isBlank()) fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
            LegacyLogRecord(
                id = "legacy:$encodedId:$index",
                contactId = contactId,
                sequence = index,
                entry = LogEntry(
                    side = obj.stringOrDefault("side", "other"),
                    text = text,
                    ts = obj.longOrDefault("ts", 0L),
                    app = obj.stringOrDefault("app", "")
                )
            )
        }
    }

    fun screen(bytes: ByteArray): List<String> = array(bytes).values.map { value ->
        val string = (value as? StrictJsonString)?.value
            ?: fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
        if (string.isEmpty()) fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
        string
    }

    fun isLegalContactId(id: String): Boolean =
        id.isNotBlank() && id != "." && id != ".." &&
            '/' !in id && '\\' !in id && '\u0000' !in id && !id.endsWith(".screen")

    private fun array(bytes: ByteArray): StrictJsonArray {
        val parsed = try {
            StrictJsonReader.parse(bytes, bytes.size)
        } catch (failure: StrictJsonException) {
            fail(if (failure.reason == StrictJsonFailure.TYPE) {
                LegacyMigrationFailureReason.INVALID_FIELD_TYPE
            } else {
                LegacyMigrationFailureReason.MALFORMED_JSON
            })
        }
        return parsed as? StrictJsonArray ?: fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
    }

    private fun requiredId(obj: StrictJsonObject): String {
        if ("id" !in obj.keys()) fail(LegacyMigrationFailureReason.BLANK_ID)
        val id = typed { obj.string("id") }
        if (id.isBlank()) fail(LegacyMigrationFailureReason.BLANK_ID)
        return id
    }

    private fun requireExactKeys(obj: StrictJsonObject, allowed: Set<String>) {
        if (!allowed.containsAll(obj.keys())) fail(LegacyMigrationFailureReason.INVALID_JSON_SHAPE)
    }

    private fun StrictJsonObject.stringOrDefault(name: String, default: String): String =
        if (name in keys()) typed { string(name) } else default

    private fun StrictJsonObject.booleanOrDefault(name: String, default: Boolean): Boolean =
        if (name in keys()) typed { boolean(name) } else default

    private fun StrictJsonObject.longOrDefault(name: String, default: Long): Long =
        if (name in keys()) typed { long(name) } else default

    private fun StrictJsonObject.stringListOrDefault(name: String): List<String> {
        if (name !in keys()) return emptyList()
        val values = (value(name) as? StrictJsonArray
            ?: fail(LegacyMigrationFailureReason.INVALID_FIELD_TYPE)).values
        return values.mapNotNull { item ->
            val string = (item as? StrictJsonString)?.value
                ?: fail(LegacyMigrationFailureReason.INVALID_FIELD_TYPE)
            string.trim().takeIf { it.isNotEmpty() }
        }
    }

    private inline fun <T> typed(block: () -> T): T = try {
        block()
    } catch (_: StrictJsonException) {
        fail(LegacyMigrationFailureReason.INVALID_FIELD_TYPE)
    }

    private fun fail(reason: LegacyMigrationFailureReason): Nothing = throw LegacyJsonCodecException(reason)

    private const val MAX_LOG = 300
    private val NOTE_KEYS = setOf("id", "title", "content", "tags", "alwaysOn", "enabled", "updatedAt")
    private val CONTACT_KEYS = setOf(
        "id", "name", "aliases", "apps", "relationship", "notes", "autoSummary", "updatedAt"
    )
    private val LOG_KEYS = setOf("side", "text", "ts", "app")
}

internal class LegacyJsonCodecException(val reason: LegacyMigrationFailureReason) : RuntimeException(reason.name)
