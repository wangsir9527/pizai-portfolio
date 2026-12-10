package com.jev.probe.pet.memory.migration

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LegacyImportMappingTest {

    @Test
    fun maps_every_note_contact_log_field_and_source_ordinal() {
        val snapshot = LegacyKbSnapshot(
            notes = listOf(
                Note("n1", "title", "content", listOf("one", "one"), true, false, 11),
                Note("n2", "", "body", emptyList(), false, true, 12)
            ),
            contacts = listOf(
                Contact("c1", "Ada", listOf("A", "阿达"), listOf("pkg.b", "pkg.a"), "friend", "memo", "sum", 21),
                Contact("c2", "Bob", emptyList(), listOf("pkg.c"), "work", "note", "auto", 22)
            ),
            histories = listOf(
                LegacyContactHistory(
                    contactId = "c1",
                    records = listOf(
                        LegacyLogRecord("legacy:YzE:0", "c1", 0, LogEntry("other", "hello", 31, "pkg.b")),
                        LegacyLogRecord("legacy:YzE:1", "c1", 1, LogEntry("me", "world", 32, "pkg.b"))
                    ),
                    lastScreenKeys = listOf("other\u0000hello", "me\u0000world")
                )
            )
        )

        val rows = LegacyImportMapping.map(snapshot)

        assertEquals(listOf("n1", "n2"), rows.notes.map { it.id })
        assertEquals(listOf(0, 1), rows.notes.map { it.sortOrdinal })
        assertEquals(listOf("title", ""), rows.notes.map { it.title })
        assertEquals(listOf("content", "body"), rows.notes.map { it.content })
        assertEquals(listOf(listOf("one", "one"), emptyList()), rows.notes.map { LegacyImportMapping.decodeStringArray(it.tagsJson) })
        assertEquals(listOf(true, false), rows.notes.map { it.alwaysOn })
        assertEquals(listOf(false, true), rows.notes.map { it.enabled })
        assertEquals(listOf(11L, 12L), rows.notes.map { it.updatedAt })

        assertEquals(listOf("c1", "c2"), rows.contacts.map { it.id })
        assertEquals(listOf(0, 1), rows.contacts.map { it.sortOrdinal })
        assertEquals(listOf("Ada", "Bob"), rows.contacts.map { it.name })
        assertEquals(listOf(listOf("A", "阿达"), emptyList()), rows.contacts.map { LegacyImportMapping.decodeStringArray(it.aliasesJson) })
        assertEquals(listOf(listOf("pkg.b", "pkg.a"), listOf("pkg.c")), rows.contacts.map { LegacyImportMapping.decodeStringArray(it.appsJson) })
        assertEquals(listOf("friend", "work"), rows.contacts.map { it.relationship })
        assertEquals(listOf("memo", "note"), rows.contacts.map { it.notes })
        assertEquals(listOf("sum", "auto"), rows.contacts.map { it.autoSummary })
        assertEquals(listOf(21L, 22L), rows.contacts.map { it.updatedAt })
        assertEquals(
            listOf(listOf("other\u0000hello", "me\u0000world"), emptyList()),
            rows.contacts.map { LegacyImportMapping.decodeStringArray(it.lastScreenKeysJson) }
        )

        assertEquals(
            listOf(
                ChatLogEntity("legacy:YzE:0", "c1", 0, "other", "hello", 31, "pkg.b"),
                ChatLogEntity("legacy:YzE:1", "c1", 1, "me", "world", 32, "pkg.b")
            ),
            rows.logs
        )
    }

    @Test
    fun string_arrays_round_trip_unicode_control_empty_and_duplicate_values_without_reordering() {
        val values = listOf("", " a ", "雪", "\u0000\n\t", "quote\"slash\\", "dup", "dup")

        val encoded = LegacyImportMapping.encodeStringArray(values)

        assertEquals(values, LegacyImportMapping.decodeStringArray(encoded))
    }

    @Test
    fun contact_without_history_maps_to_empty_last_screen_keys() {
        val rows = LegacyImportMapping.map(
            LegacyKbSnapshot(
                notes = emptyList(),
                contacts = listOf(Contact("c1", "Ada"), Contact("c2", "Bob")),
                histories = listOf(LegacyContactHistory("c2", emptyList(), listOf("seen")))
            )
        )

        assertEquals(emptyList<String>(), LegacyImportMapping.decodeStringArray(rows.contacts[0].lastScreenKeysJson))
        assertEquals(listOf("seen"), LegacyImportMapping.decodeStringArray(rows.contacts[1].lastScreenKeysJson))
    }

    @Test
    fun mapping_rejects_duplicate_history_unknown_contact_non_contiguous_sequence_and_wrong_log_id() {
        val base = snapshotWithTwoContacts()
        val c1 = base.histories[0]
        val cases = listOf(
            base.copy(histories = listOf(c1, c1.copy())) ,
            base.copy(histories = listOf(c1.copy(contactId = "unknown"))),
            base.copy(histories = listOf(c1.copy(records = listOf(c1.records.single().copy(sequence = 1))))),
            base.copy(histories = listOf(c1.copy(records = listOf(c1.records.single().copy(id = "legacy:wrong:0")))))
        )

        cases.forEach { snapshot ->
            assertThrows(LegacyImportInvariantException::class.java) { LegacyImportMapping.map(snapshot) }
        }
    }

    @Test
    fun mapping_rejects_duplicate_note_contact_and_log_ids() {
        val base = snapshotWithTwoContacts()
        val c1 = base.histories[0]
        val duplicateLog = LegacyContactHistory(
            contactId = "c2",
            records = listOf(c1.records.single().copy(contactId = "c2")),
            lastScreenKeys = emptyList()
        )
        val cases = listOf(
            base.copy(notes = listOf(Note("n", "a", ""), Note("n", "b", ""))),
            base.copy(contacts = listOf(Contact("c1", "a"), Contact("c1", "b"))),
            base.copy(histories = listOf(c1, duplicateLog))
        )

        cases.forEach { snapshot ->
            assertThrows(LegacyImportInvariantException::class.java) { LegacyImportMapping.map(snapshot) }
        }
    }

    @Test
    fun readback_rejects_same_counts_with_logs_swapped_between_contacts() {
        val snapshot = snapshotWithTwoHistories()
        val rows = LegacyImportMapping.map(snapshot)
        val swapped = rows.logs.map { row ->
            if (row.contactId == "c1") row.copy(contactId = "c2") else row.copy(contactId = "c1")
        }.sortedWith(compareBy(ChatLogEntity::contactId, ChatLogEntity::sequence))

        assertThrows(LegacyImportInvariantException::class.java) {
            LegacyImportMapping.verifyReadback(snapshot, rows.notes, rows.contacts, swapped)
        }
    }

    @Test
    fun readback_rejects_changed_scalar_missing_or_reordered_array_and_screen_key() {
        val snapshot = snapshotWithTwoHistories()
        val rows = LegacyImportMapping.map(snapshot)

        val changedScalar = rows.notes.mapIndexed { index, row -> if (index == 0) row.copy(content = "changed") else row }
        val missingContact = rows.contacts.dropLast(1)
        val reorderedAliases = rows.contacts.mapIndexed { index, row ->
            if (index == 0) row.copy(aliasesJson = LegacyImportMapping.encodeStringArray(listOf("second", "first"))) else row
        }
        val changedScreen = rows.contacts.mapIndexed { index, row ->
            if (index == 0) row.copy(lastScreenKeysJson = LegacyImportMapping.encodeStringArray(listOf("changed"))) else row
        }

        listOf(
            Triple(changedScalar, rows.contacts, rows.logs),
            Triple(rows.notes, missingContact, rows.logs),
            Triple(rows.notes, reorderedAliases, rows.logs),
            Triple(rows.notes, changedScreen, rows.logs)
        ).forEach { (notes, contacts, logs) ->
            assertThrows(LegacyImportInvariantException::class.java) {
                LegacyImportMapping.verifyReadback(snapshot, notes, contacts, logs)
            }
        }
    }

    @Test
    fun marker_all_null_is_unstarted_exact_triple_is_idempotent_every_other_combination_conflicts() {
        val empty = PetStateEntity()
        assertEquals(LegacyImportMarkerDecision.UNSTARTED, LegacyImportMapping.markerDecision(empty, "hash", 1))

        val exact = empty.copy(
            knowledgeImportVersion = 1,
            knowledgeImportHash = "hash",
            knowledgeImportSchemaVersion = 1
        )
        assertEquals(LegacyImportMarkerDecision.EXACT, LegacyImportMapping.markerDecision(exact, "hash", 1))

        val conflicts = listOf(
            empty.copy(knowledgeImportVersion = 1),
            exact.copy(knowledgeImportVersion = 2),
            exact.copy(knowledgeImportHash = "other"),
            exact.copy(knowledgeImportSchemaVersion = 2)
        )
        conflicts.forEach { state ->
            assertEquals(LegacyImportMarkerDecision.CONFLICT, LegacyImportMapping.markerDecision(state, "hash", 1))
        }
    }

    private fun snapshotWithTwoContacts(): LegacyKbSnapshot = LegacyKbSnapshot(
        notes = emptyList(),
        contacts = listOf(Contact("c1", "A"), Contact("c2", "B")),
        histories = listOf(
            LegacyContactHistory(
                "c1",
                listOf(LegacyLogRecord("legacy:YzE:0", "c1", 0, LogEntry("other", "a", 1, "pkg"))),
                emptyList()
            )
        )
    )

    private fun snapshotWithTwoHistories(): LegacyKbSnapshot = LegacyKbSnapshot(
        notes = listOf(Note("n1", "title", "content", listOf("first", "second"), false, true, 1)),
        contacts = listOf(
            Contact("c1", "A", aliases = listOf("first", "second")),
            Contact("c2", "B")
        ),
        histories = listOf(
            LegacyContactHistory(
                "c1",
                listOf(LegacyLogRecord("legacy:YzE:0", "c1", 0, LogEntry("other", "a", 1, "pkg"))),
                listOf("screen-a")
            ),
            LegacyContactHistory(
                "c2",
                listOf(LegacyLogRecord("legacy:YzI:0", "c2", 0, LogEntry("me", "b", 2, "pkg"))),
                listOf("screen-b")
            )
        )
    )
}
