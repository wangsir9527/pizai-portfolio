package com.jev.probe.pet.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class PetReducerTest {
    private val time = Instant.parse("2026-09-24T04:00:00Z")
    private val snapshot = RuntimeContextKey("com.chat", 9, 2, "conversation", 3)
    private val analysis = snapshot.copy(requestId = "r1")

    @Test fun `same events produce same state with no ambient time or randomness`() {
        val events = listOf(
            PetEvent.ChatObserved(EventId("e1"), time, snapshot, true),
            PetEvent.AnalysisStarted(EventId("e2"), time, analysis),
            PetEvent.AnalysisCompleted(EventId("e3"), time, analysis,
                SceneSummary(SceneSentiment.LOW, SceneSensitivity.SENSITIVE, SceneRisk.HIGH), emptyList())
        )
        val first = events.fold(PetState(), PetReducer::reduce)
        val second = events.fold(PetState(), PetReducer::reduce)
        assertEquals(first, second)
        assertEquals(analysis, first.context.source)
        assertTrue(first.context.isSensitiveScene)
        assertEquals(SceneRisk.HIGH, first.context.sceneRisk)
        assertEquals(PetMood.CONCERNED, first.mood)
    }

    @Test fun `only explicit user close lowers teasing acceptance`() {
        val initial = PetState(teasingAcceptance = 0.8f)
        val timeout = PetReducer.reduce(initial, PetEvent.BubbleDismissed(EventId("t"), time, DismissReason.TIMEOUT))
        val replaced = PetReducer.reduce(initial, PetEvent.BubbleDismissed(EventId("r"), time, DismissReason.REPLACED))
        val closed = PetReducer.reduce(initial, PetEvent.BubbleDismissed(EventId("c"), time, DismissReason.USER_CLOSED))
        assertEquals(0.8f, timeout.teasingAcceptance)
        assertEquals(0.8f, replaced.teasingAcceptance)
        assertTrue(closed.teasingAcceptance < initial.teasingAcceptance)
        assertEquals(1, closed.context.dismissalStreak)
        val tapped = PetReducer.reduce(closed, PetEvent.PetTapped(EventId("tap"), time))
        assertEquals(0, tapped.context.dismissalStreak)
        assertEquals(time, tapped.lastInteractionAt)
        assertTrue(tapped.teasingAcceptance > closed.teasingAcceptance)
    }

    @Test fun `analysis failure stores only a structured reason`() {
        val started = PetReducer.reduce(PetState(), PetEvent.AnalysisStarted(EventId("start"), time, analysis))
        val failed = PetReducer.reduce(started,
            PetEvent.AnalysisFailed(EventId("fail"), time, analysis, AnalysisFailureReason.NETWORK, true))
        assertEquals(RuntimeFailure(AnalysisFailureReason.NETWORK, true), failed.context.lastFailure)
        assertEquals(PetActivity.IDLE, failed.activity)
    }

    @Test fun `dismissal streak saturates instead of wrapping on corrupt input`() {
        val state = PetState(context = PetContext(dismissalStreak = Int.MAX_VALUE))
        val result = PetReducer.reduce(state,
            PetEvent.BubbleDismissed(EventId("close"), time, DismissReason.USER_CLOSED))
        assertEquals(100, result.context.dismissalStreak)
    }

    @Test fun `shown bubble timeouts count ignored feedback without lowering acceptance`() {
        val initial = PetState(teasingAcceptance = 0.8f)
        val timedOut = (1..3).fold(initial) { state, n ->
            PetReducer.reduce(state, PetEvent.BubbleDismissed(EventId("timeout$n"), time,
                DismissReason.TIMEOUT))
        }
        assertEquals(3, timedOut.context.ignoredStreak)
        assertEquals(0.8f, timedOut.teasingAcceptance)
        val replaced = PetReducer.reduce(timedOut,
            PetEvent.BubbleDismissed(EventId("replaced"), time, DismissReason.REPLACED))
        assertEquals(3, replaced.context.ignoredStreak)
        val tapped = PetReducer.reduce(replaced, PetEvent.PetTapped(EventId("tap"), time))
        assertEquals(0, tapped.context.ignoredStreak)
    }
}
