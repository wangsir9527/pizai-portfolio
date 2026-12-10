package com.jev.probe.pet.personality

import org.junit.Assert.assertEquals
import org.junit.Test

class RelationshipStateTest {
    @Test fun `relationship levels use fixed inclusive boundaries`() {
        assertEquals(RelationshipStage.NEW, RelationshipState.from(24).stage)
        assertEquals(RelationshipStage.FAMILIAR, RelationshipState.from(25).stage)
        assertEquals(RelationshipStage.FAMILIAR, RelationshipState.from(59).stage)
        assertEquals(RelationshipStage.CLOSE, RelationshipState.from(60).stage)
        assertEquals(RelationshipStage.CLOSE, RelationshipState.from(999).stage)
        assertEquals(0, RelationshipState.from(-8).intimacy)
    }
}
