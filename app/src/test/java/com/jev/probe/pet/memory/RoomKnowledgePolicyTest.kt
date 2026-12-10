package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.db.KnowledgeFieldCodec
import com.jev.probe.pet.memory.db.KnowledgeFieldCodecException
import com.jev.probe.pet.memory.db.entity.ChatLogEntity
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomKnowledgePolicyTest {
    @Test
    fun note_and_contact_updates_preserve_ordinal_and_contact_screen_keys() {
        val note = KnowledgeNoteEntity("n", "old", "old", "[]", false, true, 1, 7)
        val contact = ContactEntity("c", "old", "[]", "[]", "", "", "", "[\"screen\"]", 1, 9)

        val notePlan = RoomKnowledgePolicy.noteWrite(note, 99,
            Note("n", "new", "body", listOf(" tag ", "", "tag")), 42)
        val contactPlan = RoomKnowledgePolicy.contactWrite(contact, 99,
            Contact("c", "new", listOf(" alias ", ""), listOf(" app ", "")), 43)

        assertEquals(7, notePlan?.sortOrdinal)
        assertEquals(listOf("tag", "tag"), KnowledgeFieldCodec.decodeStringList(notePlan!!.tagsJson))
        assertEquals(9, contactPlan?.sortOrdinal)
        assertEquals("[\"screen\"]", contactPlan?.lastScreenKeysJson)
        assertEquals(listOf("alias"), KnowledgeFieldCodec.decodeStringList(contactPlan!!.aliasesJson))
        assertEquals(listOf("app"), KnowledgeFieldCodec.decodeStringList(contactPlan.appsJson))
    }

    @Test
    fun new_rows_use_max_plus_one_and_refuse_int_overflow() {
        assertEquals(4, RoomKnowledgePolicy.noteWrite(null, 3, Note("n", "t", "c"), 1)?.sortOrdinal)
        assertNull(RoomKnowledgePolicy.noteWrite(null, Int.MAX_VALUE, Note("n", "t", "c"), 1))
        assertEquals(6, RoomKnowledgePolicy.contactWrite(null, 5, Contact("c", "name"), 1)?.sortOrdinal)
        assertNull(RoomKnowledgePolicy.contactWrite(null, Int.MAX_VALUE, Contact("c", "name"), 1))
    }

    @Test
    fun find_contact_prefers_matching_app_then_stable_first_match() {
        val first = Contact("1", "小王", aliases = listOf("王总"), apps = listOf("qq"))
        val second = Contact("2", "王总", apps = listOf("wx"))

        assertEquals(second, RoomKnowledgePolicy.findContact(listOf(first, second), "王总（3）", "wx"))
        assertEquals(first, RoomKnowledgePolicy.findContact(listOf(first, second), "王总（3）", "unknown"))
    }

    @Test
    fun save_or_merge_preserves_exact_legacy_messages_alias_and_app_rules() {
        val none = RoomKnowledgePolicy.contactMerge(emptyList(), "  ", "wx", "id", 0, 10)
        val created = RoomKnowledgePolicy.contactMerge(emptyList(), "小王（2）", "wx", "id", 0, 10)
        val existing = ContactEntity("id", "小王", "[\"王总\"]", "[\"wx\"]", "r", "n", "s",
            "[\"keep\"]", 5, 0)
        val same = RoomKnowledgePolicy.contactMerge(listOf(existing), "小王", "wx", "unused", 1, 11)
        val merged = RoomKnowledgePolicy.contactMerge(listOf(existing), "小王（2）", "qq", "unused", 1, 12)

        assertEquals("当前会话没有标题，存不了", none.message)
        assertEquals("已存为联系人「小王」", created.message)
        assertEquals(listOf("小王（2）"), KnowledgeFieldCodec.decodeStringList(created.row!!.aliasesJson))
        assertEquals("联系人「小王」已存在", same.message)
        assertNull(same.row)
        assertEquals("已并入联系人「小王」", merged.message)
        assertEquals("[\"keep\"]", merged.row?.lastScreenKeysJson)
        assertEquals(listOf("wx", "qq"), KnowledgeFieldCodec.decodeStringList(merged.row!!.appsJson))
        assertEquals(listOf("王总"), KnowledgeFieldCodec.decodeStringList(merged.row.aliasesJson))
    }

    @Test
    fun invalid_note_or_contact_id_is_rejected_before_any_db_plan() {
        assertNull(RoomKnowledgePolicy.noteWrite(null, -1, Note(" ", "t", "c"), 1))
        assertNull(RoomKnowledgePolicy.contactWrite(null, -1, Contact("../escape", "name"), 1))
        assertNull(RoomKnowledgePolicy.contactWrite(null, -1, Contact("x.screen", "name"), 1))
    }

    @Test
    fun screen_equal_overlap_scroll_back_manual_and_trim_match_ScreenBatchMerger() = runTest {
        val existing = (0 until 299).map { row(it, "m$it") }
        val equal = listOf(LogEntry("other", "m298", 1, "wx"))
        val overlap = listOf(LogEntry("other", "m298", 1, "wx"), LogEntry("other", "new", 2, "wx"))
        val scrollBack = listOf(LogEntry("other", "old-page", 1, "wx"))

        assertTrue(RoomKnowledgePolicy.logWrite("c", existing, "[\"other\\u0000m298\"]", equal, true) { "id" }
            is RoomLogWrite.NoChange)
        val appended = RoomKnowledgePolicy.logWrite("c", existing, "[\"other\\u0000m298\"]", overlap, true) { "new" }
            as RoomLogWrite.Mutation
        assertEquals(300, appended.rows.size)
        assertEquals("live:new", appended.rows.last().id)
        assertTrue(RoomKnowledgePolicy.logWrite("c", existing, "[\"other\\u0000m298\"]", scrollBack, true) { "id" }
            is RoomLogWrite.NoChange)
        val manual = RoomKnowledgePolicy.logWrite("c", existing, "[]", scrollBack, false) { "manual" }
            as RoomLogWrite.Mutation
        assertEquals(300, manual.rows.size)
        assertEquals("live:manual", manual.rows.last().id)
    }

    @Test
    fun trimmed_logs_are_renumbered_zero_to_n_minus_one_without_changing_retained_ids() = runTest {
        val existing = (0 until 300).map { row(it, "m$it") }

        val plan = RoomKnowledgePolicy.logWrite("c", existing, "[]",
            listOf(LogEntry("other", "new", 1, "wx")), false) { "fresh" } as RoomLogWrite.Mutation

        assertEquals((0 until 300).toList(), plan.rows.map { it.sequence })
        assertEquals(existing.drop(1).map { it.id }, plan.rows.dropLast(1).map { it.id })
        assertEquals("live:fresh", plan.rows.last().id)
    }

    @Test
    fun live_log_id_collision_fails_bounded_without_using_message_text() = runTest {
        var calls = 0
        val existing = listOf(row(0, "m0").copy(id = "live:same"))

        val plan = RoomKnowledgePolicy.logWrite("c", existing, "[]",
            listOf(LogEntry("other", "PRIVATE CHAT", 1, "wx")), false) {
            calls++
            "same"
        }

        assertTrue(plan is RoomLogWrite.Invalid)
        assertEquals(8, calls)
        assertFalse(plan.toString().contains("PRIVATE CHAT"))
    }

    @Test
    fun live_log_ids_skip_other_contact_collisions_and_exhaust_after_eight_attempts() = runTest {
        val candidates = ArrayDeque(listOf("shared", "fresh"))
        val appended = RoomKnowledgePolicy.logWrite(
            contactId = "c",
            currentRows = emptyList(),
            lastScreenKeysJson = "[]",
            incoming = listOf(LogEntry("other", "new", 1, "wx")),
            screenBatch = false,
            idExists = { it == "live:shared" },
            nextOpaqueId = candidates::removeFirst
        ) as RoomLogWrite.Mutation

        assertEquals("live:fresh", appended.rows.single().id)
        var calls = 0
        val exhausted = RoomKnowledgePolicy.logWrite(
            contactId = "c",
            currentRows = emptyList(),
            lastScreenKeysJson = "[]",
            incoming = listOf(LogEntry("other", "new", 1, "wx")),
            screenBatch = false,
            idExists = { it == "live:shared" },
            nextOpaqueId = { calls++; "shared" }
        )
        assertTrue(exhausted is RoomLogWrite.Invalid)
        assertEquals(8, calls)
    }

    @Test
    fun blank_log_text_and_blank_screen_key_are_integrity_failures_but_blank_side_and_app_remain_legacy_compatible() {
        val blankText = row(0, "   ")
        assertThrows(IllegalStateException::class.java) {
            RoomKnowledgePolicy.decodeLogs(listOf(blankText), "c")
        }
        assertThrows(IllegalStateException::class.java) {
            RoomKnowledgePolicy.contact(
                ContactEntity("c", "name", "[]", "[]", "", "", "", "[\"\"]", 1, 0)
            )
        }

        assertEquals(
            listOf(LogEntry("", "valid", 0, "")),
            RoomKnowledgePolicy.decodeLogs(listOf(row(0, "valid").copy(side = "", app = "")), "c")
        )
    }

    @Test
    fun corrupt_existing_note_or_contact_is_rejected_before_update_can_hide_it() {
        val corruptNote = KnowledgeNoteEntity("n", "title", "body", "{}", false, true, 1, 0)
        val corruptContact = ContactEntity(
            "c", "name", "[]", "[]", "", "", "", "{}", 1, 0
        )

        assertThrows(KnowledgeFieldCodecException::class.java) {
            RoomKnowledgePolicy.noteWrite(corruptNote, 0, Note("n", "new", "new"), 2)
        }
        assertThrows(KnowledgeFieldCodecException::class.java) {
            RoomKnowledgePolicy.contactWrite(corruptContact, 0, Contact("c", "new"), 2)
        }
    }

    @Test
    fun oversized_incoming_screen_is_invalid_without_generating_ids() = runTest {
        var idCalls = 0
        val result = RoomKnowledgePolicy.logWrite(
            contactId = "c",
            currentRows = emptyList(),
            lastScreenKeysJson = "[]",
            incoming = List(10_001) { LogEntry("other", "message-$it", it.toLong(), "wx") },
            screenBatch = true,
            nextOpaqueId = { idCalls++; "id-$idCalls" }
        )

        assertTrue(result is RoomLogWrite.Invalid)
        assertEquals(0, idCalls)
    }

    private fun row(sequence: Int, text: String) = ChatLogEntity(
        id = if (sequence == 0 && text == "m0") "same" else "old-$sequence",
        contactId = "c",
        sequence = sequence,
        side = "other",
        text = text,
        ts = sequence.toLong(),
        app = "wx"
    )
}
