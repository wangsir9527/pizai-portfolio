package com.jev.probe.pet.memory.migration

import com.jev.probe.pet.memory.db.KnowledgeFieldCodec
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import java.nio.charset.StandardCharsets
import java.util.Base64

internal data class LegacyImportRows(
    val notes: List<KnowledgeNoteEntity>,
    val contacts: List<ContactEntity>,
    val logs: List<ChatLogEntity>
)

internal enum class LegacyImportMarkerDecision { UNSTARTED, EXACT, CONFLICT }

internal class LegacyImportInvariantException : IllegalStateException()

internal object LegacyImportMapping {
    fun map(snapshot: LegacyKbSnapshot): LegacyImportRows {
        validateSnapshot(snapshot)
        val histories = snapshot.histories.associateBy { it.contactId }
        return LegacyImportRows(
            notes = snapshot.notes.mapIndexed { index, note ->
                KnowledgeNoteEntity(
                    id = note.id,
                    title = note.title,
                    content = note.content,
                    tagsJson = encodeStringArray(note.tags),
                    alwaysOn = note.alwaysOn,
                    enabled = note.enabled,
                    updatedAt = note.updatedAt,
                    sortOrdinal = index
                )
            },
            contacts = snapshot.contacts.mapIndexed { index, contact ->
                ContactEntity(
                    id = contact.id,
                    name = contact.name,
                    aliasesJson = encodeStringArray(contact.aliases),
                    appsJson = encodeStringArray(contact.apps),
                    relationship = contact.relationship,
                    notes = contact.notes,
                    autoSummary = contact.autoSummary,
                    lastScreenKeysJson = encodeStringArray(histories[contact.id]?.lastScreenKeys.orEmpty()),
                    updatedAt = contact.updatedAt,
                    sortOrdinal = index
                )
            },
            logs = snapshot.histories.flatMap { history ->
                history.records.map { record ->
                    ChatLogEntity(
                        id = record.id,
                        contactId = record.contactId,
                        sequence = record.sequence,
                        side = record.entry.side,
                        text = record.entry.text,
                        ts = record.entry.ts,
                        app = record.entry.app
                    )
                }
            }
        )
    }

    fun verifyReadback(
        snapshot: LegacyKbSnapshot,
        notes: List<KnowledgeNoteEntity>,
        contacts: List<ContactEntity>,
        logs: List<ChatLogEntity>
    ) {
        validateSnapshot(snapshot)
        invariant(notes.size == snapshot.notes.size)
        snapshot.notes.forEachIndexed { index, source ->
            val actual = notes[index]
            invariant(actual.sortOrdinal == index)
            invariant(actual.id == source.id)
            invariant(actual.title == source.title)
            invariant(actual.content == source.content)
            invariant(decodeStringArray(actual.tagsJson) == source.tags)
            invariant(actual.alwaysOn == source.alwaysOn)
            invariant(actual.enabled == source.enabled)
            invariant(actual.updatedAt == source.updatedAt)
        }

        val histories = snapshot.histories.associateBy { it.contactId }
        invariant(contacts.size == snapshot.contacts.size)
        snapshot.contacts.forEachIndexed { index, source ->
            val actual = contacts[index]
            invariant(actual.sortOrdinal == index)
            invariant(actual.id == source.id)
            invariant(actual.name == source.name)
            invariant(decodeStringArray(actual.aliasesJson) == source.aliases)
            invariant(decodeStringArray(actual.appsJson) == source.apps)
            invariant(actual.relationship == source.relationship)
            invariant(actual.notes == source.notes)
            invariant(actual.autoSummary == source.autoSummary)
            invariant(decodeStringArray(actual.lastScreenKeysJson) == histories[source.id]?.lastScreenKeys.orEmpty())
            invariant(actual.updatedAt == source.updatedAt)
        }

        val expectedHistories = snapshot.histories.filter { it.records.isNotEmpty() }
        val actualByContact = logs.groupBy { it.contactId }
        invariant(actualByContact.keys == expectedHistories.map { it.contactId }.toSet())
        invariant(logs.size == expectedHistories.sumOf { it.records.size })
        expectedHistories.forEach { history ->
            val actualRows = actualByContact.getValue(history.contactId)
            invariant(actualRows.size == history.records.size)
            history.records.forEachIndexed { index, source ->
                val actual = actualRows[index]
                invariant(actual.sequence == index)
                invariant(actual.id == source.id)
                invariant(actual.contactId == source.contactId)
                invariant(actual.sequence == source.sequence)
                invariant(actual.side == source.entry.side)
                invariant(actual.text == source.entry.text)
                invariant(actual.ts == source.entry.ts)
                invariant(actual.app == source.entry.app)
            }
        }
    }

    fun markerDecision(
        state: PetStateEntity,
        manifestHash: String,
        schemaVersion: Int
    ): LegacyImportMarkerDecision {
        val values = listOf(
            state.knowledgeImportVersion,
            state.knowledgeImportHash,
            state.knowledgeImportSchemaVersion
        )
        if (values.all { it == null }) return LegacyImportMarkerDecision.UNSTARTED
        return if (
            state.knowledgeImportVersion == KNOWLEDGE_IMPORT_VERSION &&
            state.knowledgeImportHash == manifestHash &&
            state.knowledgeImportSchemaVersion == schemaVersion
        ) {
            LegacyImportMarkerDecision.EXACT
        } else {
            LegacyImportMarkerDecision.CONFLICT
        }
    }

    fun verifyMarkerAndNonImportColumns(
        before: PetStateEntity,
        after: PetStateEntity,
        manifestHash: String,
        schemaVersion: Int
    ) {
        invariant(after.id == before.id)
        invariant(after.runtimeVersion == before.runtimeVersion)
        invariant(after.runtimeStateJson == before.runtimeStateJson)
        invariant(after.recentEventIdsJson == before.recentEventIdsJson)
        invariant(after.recentActionIdsJson == before.recentActionIdsJson)
        invariant(after.pendingReservationsJson == before.pendingReservationsJson)
        invariant(after.runtimeBatchHash == before.runtimeBatchHash)
        invariant(after.wipePhase == before.wipePhase)
        invariant(after.knowledgeImportVersion == KNOWLEDGE_IMPORT_VERSION)
        invariant(after.knowledgeImportHash == manifestHash)
        invariant(after.knowledgeImportSchemaVersion == schemaVersion)
    }

    fun encodeStringArray(values: List<String>): String = try {
        KnowledgeFieldCodec.encodeStringList(values)
    } catch (_: IllegalArgumentException) {
        throw LegacyImportInvariantException()
    }

    fun decodeStringArray(json: String): List<String> = try {
        KnowledgeFieldCodec.decodeStringList(json)
    } catch (_: IllegalArgumentException) {
        throw LegacyImportInvariantException()
    }

    private fun validateSnapshot(snapshot: LegacyKbSnapshot) {
        invariant(snapshot.notes.all { it.id.isNotBlank() })
        invariant(snapshot.notes.map { it.id }.toSet().size == snapshot.notes.size)
        invariant(snapshot.contacts.all { LegacyJsonCodec.isLegalContactId(it.id) })
        invariant(snapshot.contacts.map { it.id }.toSet().size == snapshot.contacts.size)

        val contactIds = snapshot.contacts.map { it.id }.toSet()
        invariant(snapshot.histories.map { it.contactId }.toSet().size == snapshot.histories.size)
        invariant(snapshot.histories.all { it.contactId in contactIds })
        val logIds = HashSet<String>()
        snapshot.histories.forEach { history ->
            invariant(history.records.size <= MAX_LOGS_PER_CONTACT)
            history.records.forEachIndexed { index, record ->
                invariant(record.contactId == history.contactId)
                invariant(record.sequence == index)
                invariant(record.id == legacyLogId(history.contactId, index))
                invariant(logIds.add(record.id))
            }
        }
    }

    private fun legacyLogId(contactId: String, sequence: Int): String {
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(contactId.toByteArray(StandardCharsets.UTF_8))
        return "legacy:$encoded:$sequence"
    }

    private fun invariant(condition: Boolean) {
        if (!condition) throw LegacyImportInvariantException()
    }

    internal const val KNOWLEDGE_IMPORT_VERSION = 1
    private const val MAX_LOGS_PER_CONTACT = 300
}
