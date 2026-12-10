package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KnowledgeTextNormalizer
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.core.kb.ScreenBatchMerger
import com.jev.probe.pet.memory.db.KnowledgeFieldCodec
import com.jev.probe.pet.memory.db.KnowledgeFieldCodecException
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.migration.LegacyJsonCodec

internal data class ContactMergePlan(val row: ContactEntity?, val message: String)

internal sealed interface RoomLogWrite {
    data object NoChange : RoomLogWrite
    data object Invalid : RoomLogWrite
    data class Mutation(
        val rows: List<ChatLogEntity>,
        val nextLastScreenKeysJson: String?
    ) : RoomLogWrite
}

/** Pure policy used by the Room adapter and executable JVM parity tests. */
internal object RoomKnowledgePolicy {
    fun noteWrite(
        existing: KnowledgeNoteEntity?,
        maxOrdinal: Int,
        note: Note,
        now: Long
    ): KnowledgeNoteEntity? {
        existing?.let(::note)
        if (note.id.isBlank()) return null
        val ordinal = existing?.sortOrdinal ?: nextOrdinal(maxOrdinal) ?: return null
        return KnowledgeNoteEntity(
            id = note.id,
            title = note.title,
            content = note.content,
            tagsJson = KnowledgeFieldCodec.encodeStringList(normalize(note.tags)),
            alwaysOn = note.alwaysOn,
            enabled = note.enabled,
            updatedAt = now,
            sortOrdinal = ordinal
        )
    }

    fun contactWrite(
        existing: ContactEntity?,
        maxOrdinal: Int,
        contact: Contact,
        now: Long
    ): ContactEntity? {
        existing?.let(::contact)
        if (!LegacyJsonCodec.isLegalContactId(contact.id)) return null
        val ordinal = existing?.sortOrdinal ?: nextOrdinal(maxOrdinal) ?: return null
        return ContactEntity(
            id = contact.id,
            name = contact.name,
            aliasesJson = KnowledgeFieldCodec.encodeStringList(normalize(contact.aliases)),
            appsJson = KnowledgeFieldCodec.encodeStringList(normalize(contact.apps)),
            relationship = contact.relationship,
            notes = contact.notes,
            autoSummary = contact.autoSummary,
            lastScreenKeysJson = existing?.lastScreenKeysJson ?: "[]",
            updatedAt = now,
            sortOrdinal = ordinal
        )
    }

    fun note(row: KnowledgeNoteEntity): Note {
        invariant(row.id.isNotBlank() && row.sortOrdinal >= 0)
        return Note(row.id, row.title, row.content,
            KnowledgeFieldCodec.decodeStringList(row.tagsJson), row.alwaysOn, row.enabled, row.updatedAt)
    }

    fun contact(row: ContactEntity): Contact {
        invariant(LegacyJsonCodec.isLegalContactId(row.id) && row.sortOrdinal >= 0)
        invariant(KnowledgeFieldCodec.decodeStringList(row.lastScreenKeysJson).all(String::isNotEmpty))
        return Contact(row.id, row.name,
            KnowledgeFieldCodec.decodeStringList(row.aliasesJson),
            KnowledgeFieldCodec.decodeStringList(row.appsJson),
            row.relationship, row.notes, row.autoSummary, row.updatedAt)
    }

    fun findContact(contacts: List<Contact>, title: String, app: String): Contact? {
        val wanted = KnowledgeTextNormalizer.normalizeName(title)
        if (wanted.isEmpty()) return null
        val hits = contacts.filter { contact ->
            KnowledgeTextNormalizer.normalizeName(contact.name) == wanted ||
                contact.aliases.any { KnowledgeTextNormalizer.normalizeName(it) == wanted }
        }
        return hits.firstOrNull { app.isNotBlank() && app in it.apps } ?: hits.firstOrNull()
    }

    fun contactMerge(
        contacts: List<ContactEntity>,
        title: String,
        app: String,
        newId: String,
        maxOrdinal: Int,
        now: Long
    ): ContactMergePlan {
        val display = KnowledgeTextNormalizer.displayName(title)
        if (display.isEmpty()) return ContactMergePlan(null, "当前会话没有标题，存不了")
        val domains = contacts.map(::contact)
        val existingDomain = findContact(domains, title, app)
        if (existingDomain == null) {
            val raw = title.trim()
            val row = contactWrite(
                null,
                maxOrdinal,
                Contact(
                    id = newId,
                    name = display,
                    aliases = if (display != raw) listOf(raw) else emptyList(),
                    apps = app.takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
                ),
                now
            )
            return ContactMergePlan(row, "已存为联系人「$display」")
        }
        val existing = contacts.first { it.id == existingDomain.id }
        val apps = if (app.isBlank() || app in existingDomain.apps) existingDomain.apps
            else existingDomain.apps + app
        val raw = title.trim()
        val known = (listOf(existingDomain.name) + existingDomain.aliases)
            .map(KnowledgeTextNormalizer::normalizeName)
        val aliases = if (raw.isNotEmpty() && KnowledgeTextNormalizer.normalizeName(raw) !in known) {
            existingDomain.aliases + raw
        } else existingDomain.aliases
        if (apps == existingDomain.apps && aliases == existingDomain.aliases) {
            return ContactMergePlan(null, "联系人「${existingDomain.name}」已存在")
        }
        val row = contactWrite(existing, maxOrdinal,
            existingDomain.copy(apps = apps, aliases = aliases), now)
        return ContactMergePlan(row, "已并入联系人「${existingDomain.name}」")
    }

    suspend fun logWrite(
        contactId: String,
        currentRows: List<ChatLogEntity>,
        lastScreenKeysJson: String,
        incoming: List<LogEntry>,
        screenBatch: Boolean,
        idExists: suspend (String) -> Boolean = { false },
        nextOpaqueId: suspend () -> String
    ): RoomLogWrite {
        val current = decodeLogs(currentRows, contactId)
        val lastKeys = KnowledgeFieldCodec.decodeStringList(lastScreenKeysJson)
        val merge = ScreenBatchMerger.plan(current, lastKeys, incoming, screenBatch)
        if (merge.skippedScrollBack || merge.append.isEmpty() && merge.nextLastScreenKeys == null) {
            return RoomLogWrite.NoChange
        }
        val nextLastScreenKeysJson = try {
            merge.nextLastScreenKeys?.let(KnowledgeFieldCodec::encodeStringList)
        } catch (_: KnowledgeFieldCodecException) {
            return RoomLogWrite.Invalid
        }
        val used = currentRows.mapTo(HashSet()) { it.id }
        val appended = ArrayList<ChatLogEntity>(merge.append.size)
        merge.append.forEach { entry ->
            val id = boundedLiveId(used, idExists, nextOpaqueId) ?: return RoomLogWrite.Invalid
            used += id
            appended += ChatLogEntity(
                id = id,
                contactId = contactId,
                sequence = 0,
                side = entry.side,
                text = entry.text,
                ts = entry.ts,
                app = entry.app
            )
        }
        val kept = (currentRows + appended).drop(merge.trimHeadCount)
        if (kept.size > ScreenBatchMerger.MAX_LOG) return RoomLogWrite.Invalid
        val rows = kept.mapIndexed { index, row -> row.copy(contactId = contactId, sequence = index) }
        return RoomLogWrite.Mutation(rows, nextLastScreenKeysJson)
    }

    fun decodeLogs(rows: List<ChatLogEntity>, expectedContactId: String? = null): List<LogEntry> {
        invariant(rows.size <= ScreenBatchMerger.MAX_LOG)
        val contactId = expectedContactId ?: rows.firstOrNull()?.contactId
        val ids = HashSet<String>()
        return rows.mapIndexed { index, row ->
            invariant(row.id.isNotBlank() && ids.add(row.id))
            invariant(row.sequence == index && row.sequence >= 0)
            invariant(contactId == null || row.contactId == contactId)
            invariant(row.text.isNotBlank())
            LogEntry(row.side, row.text, row.ts, row.app)
        }
    }

    private fun nextOrdinal(max: Int): Int? = if (max == Int.MAX_VALUE) null else max + 1

    private suspend fun boundedLiveId(
        used: Set<String>,
        idExists: suspend (String) -> Boolean,
        source: suspend () -> String
    ): String? {
        repeat(MAX_ID_ATTEMPTS) {
            val opaque = source()
            if (opaque.isNotBlank() && opaque.length <= MAX_OPAQUE_ID_CHARS && '\u0000' !in opaque) {
                val id = "live:$opaque"
                if (id !in used && !idExists(id)) return id
            }
        }
        return null
    }

    private fun normalize(values: List<String>): List<String> = values.map(String::trim).filter(String::isNotEmpty)

    private fun invariant(condition: Boolean) {
        if (!condition) throw IllegalStateException("Invalid Room knowledge row")
    }

    private const val MAX_ID_ATTEMPTS = 8
    private const val MAX_OPAQUE_ID_CHARS = 256
}
