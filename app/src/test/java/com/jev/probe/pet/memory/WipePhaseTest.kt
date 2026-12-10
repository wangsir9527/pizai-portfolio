package com.jev.probe.pet.memory

import com.jev.probe.pet.memory.db.entity.PetStateEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WipePhaseTest {
    @Test
    fun exact_four_phases_round_trip_and_unknown_stays_unknown() {
        val phases = listOf(
            "NONE" to WipePhase.NONE,
            "KNOWLEDGE_PENDING" to WipePhase.KNOWLEDGE_PENDING,
            "ALL_KNOWLEDGE_PENDING" to WipePhase.ALL_KNOWLEDGE_PENDING,
            "SECRET_PENDING" to WipePhase.SECRET_PENDING
        )

        phases.forEach { (stored, phase) ->
            assertEquals(stored, phase.stored)
            assertEquals(phase, WipePhaseCodec.decode(stored))
        }
        listOf("", "PENDING", "knowledge_pending", "FUTURE_PHASE").forEach {
            assertNull(WipePhaseCodec.decode(it))
        }
    }

    @Test
    fun startup_treats_every_known_pending_and_future_unknown_as_wipe_pending() {
        val phases = WipePhase.entries.filterNot { it == WipePhase.NONE }.map { it.stored } +
            "FUTURE_PHASE"

        phases.forEach { phase ->
            assertEquals(
                KnowledgeMarkerClassification.WipePending,
                KnowledgeStartupClassifier.classify(PetStateEntity(wipePhase = phase), 1)
            )
        }
    }

    @Test
    fun knowledge_and_all_intents_never_collapse_to_same_pending_phase() {
        assertEquals(WipePhase.KNOWLEDGE_PENDING, WipeIntent.KNOWLEDGE_AND_HISTORY.pendingPhase)
        assertEquals(WipePhase.ALL_KNOWLEDGE_PENDING, WipeIntent.ALL_LOCAL_DATA.pendingPhase)
        assertNotEquals(
            WipeIntent.KNOWLEDGE_AND_HISTORY.pendingPhase,
            WipeIntent.ALL_LOCAL_DATA.pendingPhase
        )
    }
}
