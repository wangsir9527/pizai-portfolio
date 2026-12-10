package com.jev.probe.pet.voice.wake

import org.junit.Assert.*
import org.junit.Test

class WakeSessionTest {
    private var now = 10_000L
    private val session = WakeSession { now }
    private fun start(): String = session.issueStart()!!.also { assertTrue(session.claimStart(it)) }
    private fun listening(): String = start().also { assertTrue(session.listening(it)) }

    @Test fun `new process is off and arbitrary intents cannot activate it`() {
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertFalse(session.claimStart("external"))
        assertFalse(session.consumeWake("external"))
        assertNull(session.hit("external"))
    }
    @Test fun `start permission is one use and active session cannot be replaced`() {
        val owner = session.issueStart()!!
        assertEquals(WakePhase.ARMED, session.state.value.phase)
        assertFalse(session.claimStart("wrong"))
        assertTrue(session.claimStart(owner))
        assertFalse(session.claimStart(owner))
        assertNull(session.issueStart())
        assertEquals(WakePhase.PREPARING, session.state.value.phase)
    }
    @Test fun `start permission expires after thirty seconds`() {
        val owner = session.issueStart()!!
        now += 30_000
        assertFalse(session.claimStart(owner))
        assertEquals(WakePhase.OFF, session.state.value.phase)
    }
    @Test fun `listening only begins from preparation by current owner`() {
        val owner = session.issueStart()!!
        assertFalse(session.listening(owner))
        assertNull(session.hit(owner))
        assertTrue(session.claimStart(owner))
        assertFalse(session.listening("wrong"))
        assertTrue(session.listening(owner))
        assertFalse(session.listening(owner))
    }
    @Test fun `ready ticket is single use and retains owner for service ack`() {
        val owner = listening()
        val ticket = session.hit(owner)!!
        assertNotEquals(owner, ticket)
        assertEquals(WakePhase.READY, session.state.value.phase)
        assertNull(session.hit(owner))
        assertFalse(session.consumeWake("wrong"))
        assertTrue(session.consumeWake(ticket))
        assertFalse(session.consumeWake(ticket))
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertEquals(owner, session.state.value.owner)
    }
    @Test fun `wake ticket expires after sixty seconds without recording again`() {
        val owner = listening()
        val ticket = session.hit(owner)!!
        now += 60_000
        assertFalse(session.consumeWake(ticket))
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(session.hit(owner))
    }
    @Test fun `stop invalidates both delayed preparation and wake intent`() {
        val owner = start()
        session.stop()
        assertFalse(session.listening(owner))
        assertNull(session.hit(owner))
        val another = listening()
        val ticket = session.hit(another)!!
        session.stop()
        assertFalse(session.consumeWake(ticket))
    }
    @Test fun `old service cannot end or fail new session`() {
        val old = start()
        session.stop()
        val fresh = listening()
        assertFalse(session.end(old))
        assertFalse(session.fail(old, "old failure"))
        assertFalse(session.expire(old))
        assertEquals(fresh, session.state.value.owner)
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
    }
    @Test fun `failure stays visible after destroy and explicit start can retry`() {
        val owner = start()
        assertTrue(session.fail(owner, "麦克风被占用"))
        assertFalse(session.end(owner))
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertEquals("麦克风被占用", session.state.value.message)
        assertNotEquals(owner, session.issueStart())
    }
    @Test fun `expire does not terminate healthy listening or accept other owner`() {
        val owner = listening()
        now += 70_000
        assertFalse(session.expire(owner))
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
        session.hit(owner)
        assertFalse(session.expire("wrong"))
        now += 60_000
        assertTrue(session.expire(owner))
        assertFalse(session.expire(owner))
    }
    @Test fun `explicit stop clears failure and makes reentry remain off`() {
        val owner = start()
        session.fail(owner, "失败")
        session.stop()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertEquals("待命已关闭", session.state.value.message)
        assertNull(session.state.value.owner)
    }

    @Test fun `interrupted wake page revokes its exact ticket without consuming or ending another owner`() {
        val owner = listening()
        val ticket = session.hit(owner)!!
        assertTrue(session.discardWake(ticket))
        assertFalse(session.consumeWake(ticket))
        assertEquals(WakePhase.OFF, session.state.value.phase)
        val fresh = listening()
        val freshTicket = session.hit(fresh)!!
        assertFalse(session.discardWake(ticket))
        assertEquals(WakePhase.READY, session.state.value.phase)
        assertEquals(fresh, session.state.value.owner)
        assertTrue(session.consumeWake(freshTicket))
    }
}
