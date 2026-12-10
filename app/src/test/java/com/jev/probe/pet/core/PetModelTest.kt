package com.jev.probe.pet.core

import com.jev.probe.pet.memory.SafeEventRecord
import com.jev.probe.pet.memory.SafeReceiptRecord
import com.jev.probe.pet.runtime.ExecutionReceipt
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class PetModelTest {
    private val source = RuntimeContextKey("com.chat", 7, 12, "conversation", 4, "request-2")

    @Test fun `analysis identity preserves every Plan 02 field and requires request`() {
        val started = PetEvent.AnalysisStarted(EventId("event"), Instant.EPOCH, source)
        assertEquals("com.chat", started.source.windowPackage)
        assertEquals(7, started.source.windowId)
        assertEquals(12L, started.source.windowEpoch)
        assertEquals("conversation", started.source.conversationId)
        assertEquals(4L, started.source.generationId)
        assertEquals("request-2", started.source.requestId)
        assertThrows(IllegalArgumentException::class.java) {
            PetEvent.AnalysisStarted(EventId("bad"), Instant.EPOCH, source.copy(requestId = null))
        }
    }

    @Test fun `action request exposes only action and typed id`() {
        val request = ActionRequest(ActionRequestId("action"), PetAction.PlayAnimation(PetAnimation.IDLE))
        assertEquals("action", request.id.value)
        assertEquals(ActionType.ANIMATION, request.action.type)
        assertEquals(setOf("id", "action"), ActionRequest::class.java.declaredFields.map { it.name }.toSet())
        assertFalse(EventId("event").equals(request.id))
    }

    @Test fun `restored values and id windows are bounded and finite`() {
        val state = PetState(energy = Float.NaN, intimacy = -4, teasingAcceptance = Float.POSITIVE_INFINITY,
            proactiveBudget = -2, context = PetContext(dismissalStreak = -1, ignoredStreak = -1))
        val normalized = state.normalized()
        assertTrue(normalized.energy.isFinite())
        assertTrue(normalized.teasingAcceptance.isFinite())
        assertEquals(0, normalized.intimacy)
        assertEquals(0, normalized.proactiveBudget)
        assertEquals(0, normalized.context.dismissalStreak)
        val snapshot = RuntimeSnapshot(state, 8, (1..300).map { EventId("e$it") },
            (1..300).map { ActionRequestId("a$it") }, emptyMap()).normalized()
        assertEquals(256, snapshot.recentEventIds.size)
        assertEquals("e45", snapshot.recentEventIds.first().value)
        assertEquals(256, snapshot.recentActionIds.size)
    }

    @Test fun `candidate action keeps source and safe records omit private text`() {
        val secret = "PRIVATE_CHAT_KEY_123"
        val event = PetEvent.AnalysisCompleted(EventId("complete"), Instant.EPOCH, source,
            SceneSummary(summary = secret), listOf(secret))
        val action = PetAction.ShowReplyCandidates(listOf(secret), source)
        assertEquals(source, action.source)
        val eventRecord = SafeEventRecord.from(event)
        val receiptRecord = SafeReceiptRecord.from(ExecutionReceipt.Succeeded(ActionRequestId("action"),
            ActionType.REPLY_PANEL, mapOf("private" to secret)))
        assertFalse(eventRecord.toString().contains(secret))
        assertFalse(receiptRecord.toString().contains(secret))
        assertEquals(1, eventRecord.candidateCount)
    }

    @Test fun `model proposal cannot target a snapshot without analysis request`() {
        assertThrows(IllegalArgumentException::class.java) {
            ActionProposal(ActionRequest(ActionRequestId("action"), PetAction.PlayAnimation(PetAnimation.IDLE)),
                source.copy(requestId = null))
        }
    }

    @Test fun `corrupt restored budget and streak cannot bypass limits or overflow`() {
        val restored = PetState(proactiveBudget = Int.MAX_VALUE,
            context = PetContext(dismissalStreak = Int.MAX_VALUE, ignoredStreak = Int.MAX_VALUE))
            .normalized()
        assertEquals(3, restored.proactiveBudget)
        assertEquals(100, restored.context.dismissalStreak)
        assertEquals(100, restored.context.ignoredStreak)
    }
}
