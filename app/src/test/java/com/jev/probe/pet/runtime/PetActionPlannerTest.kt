package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class PetActionPlannerTest {
    private val time = Instant.EPOCH
    private val source = RuntimeContextKey("com.chat", 3, 2, "conversation", 4, "request")
    private var sequence = 0
    private val ids = PetIdGenerator { "action-${++sequence}" }
    private val random = PetRandom { 0.1f }
    private val planner = LocalPetActionPlanner()

    @Test fun `completed analysis keeps full source with candidate action`() {
        val event = PetEvent.AnalysisCompleted(EventId("event"), time, source,
            SceneSummary(needsReply = true), listOf("reply"))
        val actions = planner.plan(event, PetState(), ids, random)
        val candidate = actions.single { it.action is PetAction.ShowReplyCandidates }
        assertEquals(source, (candidate.action as PetAction.ShowReplyCandidates).source)
        assertEquals(ActionRequestId("action-1"), candidate.id)
    }

    @Test fun `tap analysis start dismissal and mode change yield local UI actions`() {
        assertTrue(planner.plan(PetEvent.PetTapped(EventId("tap"), time), PetState(), ids, random)
            .any { it.action is PetAction.OpenReplyPanel })
        assertTrue(planner.plan(PetEvent.AnalysisStarted(EventId("start"), time, source), PetState(), ids, random)
            .any { it.action == PetAction.PlayAnimation(PetAnimation.THINKING) })
        assertTrue(planner.plan(PetEvent.BubbleDismissed(EventId("close"), time, DismissReason.USER_CLOSED),
            PetState(), ids, random).any { it.action == PetAction.HidePetBubble })
        assertTrue(planner.plan(PetEvent.ModeChanged(EventId("mode"), time, PresenceMode.ACTIVE),
            PetState(), ids, random).any { it.action is PetAction.SetOverlayPresence })
    }
}
