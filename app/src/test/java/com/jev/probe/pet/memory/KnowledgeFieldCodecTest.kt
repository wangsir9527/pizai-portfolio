package com.jev.probe.pet.memory

import com.jev.probe.pet.memory.db.KnowledgeFieldCodec
import com.jev.probe.pet.memory.db.KnowledgeFieldCodecException
import com.jev.probe.pet.memory.migration.LegacyImportMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class KnowledgeFieldCodecTest {
    @Test
    fun string_arrays_round_trip_unicode_control_empty_and_duplicates_without_reordering() {
        val values = listOf("猫崽", "\u0000\n\t", "", "重复", "重复", "emoji-🐈")

        val encoded = KnowledgeFieldCodec.encodeStringList(values)

        assertEquals(values, KnowledgeFieldCodec.decodeStringList(encoded))
    }

    @Test
    fun malformed_non_array_non_string_and_oversized_json_are_rejected_not_emptied() {
        listOf("{}", "[1]", "[true]", "[null]", "[\"ok\",{}]", "[\"unterminated]").forEach { json ->
            assertThrows(KnowledgeFieldCodecException::class.java) {
                KnowledgeFieldCodec.decodeStringList(json)
            }
        }
        assertThrows(KnowledgeFieldCodecException::class.java) {
            KnowledgeFieldCodec.decodeStringList("[\"${"x".repeat(16 * 1024 * 1024)}\"]")
        }
    }

    @Test
    fun legacy_import_mapping_and_room_entity_mapping_share_the_same_codec() {
        val values = listOf(" a ", "", "\u0000", "a", "a")

        val shared = KnowledgeFieldCodec.encodeStringList(values)

        assertEquals(shared, LegacyImportMapping.encodeStringArray(values))
        assertEquals(values, LegacyImportMapping.decodeStringArray(shared))
    }
}
