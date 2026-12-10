package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.RuntimeContextKey
import org.junit.Assert.*
import org.junit.Test

class ActiveConversationGateTest {
    private fun key(epoch: Long, generation: Long, request: String? = null) =
        RuntimeContextKey("com.chat", 8, epoch, "conversation", generation, request)

    @Test fun `older epoch and generation never revive a superseded conversation`() {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(key(2, 1))
        val newer = gate.advanceSnapshot(key(3, 2))
        assertEquals(newer, gate.advanceSnapshot(key(2, 1)))
        assertEquals(newer, gate.advanceSnapshot(key(3, 1)))
        assertEquals(key(3, 2), gate.snapshot().current)
    }

    @Test fun `new request supersedes old opaque id and duplicate snapshot preserves it`() {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(key(5, 3))
        gate.advanceAnalysis(key(5, 3, "z-last"))
        val r2 = gate.advanceAnalysis(key(5, 3, "a-next"))
        assertEquals("a-next", r2.current?.requestId)
        assertEquals(r2, gate.advanceSnapshot(key(5, 3)))
        assertEquals(r2.revision, gate.snapshot().revision)
    }

    @Test fun `invalidated epoch is a tombstone even for late analysis`() {
        val gate = MonotonicConversationGate()
        gate.advanceSnapshot(key(7, 4))
        val hidden = gate.invalidate(8)
        assertNull(hidden.current)
        assertEquals(hidden, gate.advanceAnalysis(key(7, 4, "late")))
        assertEquals(hidden, gate.advanceSnapshot(key(8, 4)))
        assertEquals(key(9, 5), gate.advanceSnapshot(key(9, 5)).current)
    }

    @Test fun `empty gate advances revision for a newer tombstone only`() {
        val gate = MonotonicConversationGate()
        val first = gate.invalidate(8)
        val second = gate.invalidate(9)
        assertTrue(second.revision > first.revision)
        assertEquals(second, gate.invalidate(9))
    }
}
