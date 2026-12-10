package com.jev.probe.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMutationGateTest {
    @Test fun `one mutation disables every writer until its matching ticket completes`() {
        val busyChanges = mutableListOf<Boolean>()
        val gate = SettingsMutationGate(busyChanges::add)

        val save = gate.begin()

        assertTrue(save != null)
        assertTrue(gate.isBusy)
        assertNull(gate.begin())
        assertFalse(gate.complete(checkNotNull(save) + 1) {})

        var feedback = 0
        assertTrue(gate.complete(checkNotNull(save)) { feedback++ })
        assertEquals(1, feedback)
        assertFalse(gate.isBusy)
        assertEquals(listOf(true, false), busyChanges)
    }

    @Test fun `a cancelled flow advances generation so its late callback cannot replace a newer result`() {
        val gate = SettingsMutationGate()
        val old = checkNotNull(gate.begin())
        assertTrue(gate.cancel(old))
        val current = checkNotNull(gate.begin())
        var shown = ""

        assertFalse(gate.complete(old) { shown = "late" })
        assertTrue(gate.complete(current) { shown = "current" })

        assertEquals("current", shown)
    }

    @Test fun `an async preview may continue only while its ticket is current`() {
        val gate = SettingsMutationGate()
        val ticket = checkNotNull(gate.begin())
        var dialogs = 0

        assertTrue(gate.ifCurrent(ticket) { dialogs++ })
        assertTrue(gate.cancel(ticket))
        assertFalse(gate.ifCurrent(ticket) { dialogs++ })

        assertEquals(1, dialogs)
    }

    @Test fun `destroy invalidates the active ticket and refuses future mutations`() {
        val busyChanges = mutableListOf<Boolean>()
        val gate = SettingsMutationGate(busyChanges::add)
        val ticket = checkNotNull(gate.begin())
        var feedback = 0

        gate.invalidate()

        assertFalse(gate.complete(ticket) { feedback++ })
        assertNull(gate.begin())
        assertEquals(0, feedback)
        assertFalse(gate.isBusy)
        assertEquals(listOf(true, false), busyChanges)
    }
}
