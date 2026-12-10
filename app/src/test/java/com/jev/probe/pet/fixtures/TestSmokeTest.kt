package com.jev.probe.pet.fixtures

import org.junit.Assert.assertEquals
import org.junit.Test

class TestSmokeTest {
    @Test fun fixture_has_incoming_tail() {
        assertEquals("other", ChatFixtures.incomingConversation().latestFrom)
    }
}
