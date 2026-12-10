package com.jev.probe.pet.memory

import com.jev.probe.pet.memory.db.entity.PetStateEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeStartupClassifierTest {
    @Test
    fun null_marker_is_unstarted_only_when_all_three_columns_are_null_and_wipe_none() {
        assertEquals(KnowledgeMarkerClassification.Unstarted,
            KnowledgeStartupClassifier.classify(null, actualSchemaVersion = 1))
        assertEquals(KnowledgeMarkerClassification.Unstarted,
            KnowledgeStartupClassifier.classify(PetStateEntity(runtimeVersion = 9), 1))
    }

    @Test
    fun exact_v1_hash_and_schema_is_completed() {
        val hash = "a".repeat(64)

        assertEquals(KnowledgeMarkerClassification.Completed(hash, 1),
            KnowledgeStartupClassifier.classify(PetStateEntity(
                knowledgeImportVersion = 1,
                knowledgeImportHash = hash,
                knowledgeImportSchemaVersion = 1
            ), 1))
    }

    @Test
    fun partial_blank_future_or_mismatched_marker_is_invalid() {
        val hash = "a".repeat(64)
        val invalid = listOf(
            PetStateEntity(knowledgeImportVersion = 1),
            PetStateEntity(knowledgeImportVersion = 1, knowledgeImportHash = "", knowledgeImportSchemaVersion = 1),
            PetStateEntity(knowledgeImportVersion = 2, knowledgeImportHash = hash, knowledgeImportSchemaVersion = 1),
            PetStateEntity(knowledgeImportVersion = 1, knowledgeImportHash = hash, knowledgeImportSchemaVersion = 2),
            PetStateEntity(knowledgeImportVersion = 1, knowledgeImportHash = "A".repeat(64), knowledgeImportSchemaVersion = 1),
            PetStateEntity(knowledgeImportVersion = 1, knowledgeImportHash = hash, knowledgeImportSchemaVersion = 1)
        )

        invalid.dropLast(1).forEach {
            assertEquals(KnowledgeMarkerClassification.Invalid,
                KnowledgeStartupClassifier.classify(it, actualSchemaVersion = 1))
        }
        assertEquals(KnowledgeMarkerClassification.Invalid,
            KnowledgeStartupClassifier.classify(invalid.last(), actualSchemaVersion = 2))
    }

    @Test
    fun any_non_none_wipe_phase_wins_and_is_pending() {
        listOf("PENDING", "SECRET_PENDING", "FUTURE_PHASE", "").forEach { phase ->
            assertEquals(KnowledgeMarkerClassification.WipePending,
                KnowledgeStartupClassifier.classify(PetStateEntity(
                    knowledgeImportVersion = 1,
                    knowledgeImportHash = "a".repeat(64),
                    knowledgeImportSchemaVersion = 1,
                    wipePhase = phase
                ), 1))
        }
    }
}
