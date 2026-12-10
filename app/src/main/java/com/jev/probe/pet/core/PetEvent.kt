package com.jev.probe.pet.core

import java.time.Instant

sealed interface PetEvent {
    val eventId: EventId
    val occurredAt: Instant
    val source: RuntimeContextKey?

    data class ChatObserved(override val eventId: EventId, override val occurredAt: Instant,
        override val source: RuntimeContextKey, val latestFromUser: Boolean) : PetEvent {
        init { require(source.requestId == null) }
    }
    data class AnalysisStarted(override val eventId: EventId, override val occurredAt: Instant,
        override val source: RuntimeContextKey) : PetEvent {
        init { require(source.requestId != null) }
    }
    data class AnalysisCompleted(override val eventId: EventId, override val occurredAt: Instant,
        override val source: RuntimeContextKey, val scene: SceneSummary, val candidates: List<String>) : PetEvent {
        init { require(source.requestId != null) }
    }
    data class AnalysisFailed(override val eventId: EventId, override val occurredAt: Instant,
        override val source: RuntimeContextKey, val reason: AnalysisFailureReason,
        val retryable: Boolean) : PetEvent {
        init { require(source.requestId != null) }
    }
    data class PetTapped(override val eventId: EventId, override val occurredAt: Instant) : PetEvent {
        override val source: RuntimeContextKey? = null
    }
    /** Emitted only for a bubble whose UI dispatcher confirmed it was shown. */
    data class BubbleDismissed(override val eventId: EventId, override val occurredAt: Instant,
        val reason: DismissReason) : PetEvent { override val source: RuntimeContextKey? = null }
    data class ModeChanged(override val eventId: EventId, override val occurredAt: Instant,
        val mode: PresenceMode) : PetEvent { override val source: RuntimeContextKey? = null }
}
