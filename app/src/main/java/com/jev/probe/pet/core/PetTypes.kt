package com.jev.probe.pet.core

import java.time.Instant
import java.time.LocalDate

@JvmInline value class EventId(val value: String) { init { require(value.isNotBlank()) } }
@JvmInline value class ActionRequestId(val value: String) { init { require(value.isNotBlank()) } }

/** A lossless projection of Plan 02 window identity, epoch, and analysis token. */
data class RuntimeContextKey(
    val windowPackage: String,
    val windowId: Int?,
    val windowEpoch: Long,
    val conversationId: String,
    val generationId: Long,
    val requestId: String? = null
) {
    init {
        require(windowPackage.isNotBlank() && conversationId.isNotBlank())
        require(windowEpoch >= 0 && generationId >= 0)
        require(requestId == null || requestId.isNotBlank())
    }
}

enum class PresenceMode { LOW_DISTURBANCE, ACTIVE }
enum class PetMood { IDLE, CURIOUS, THINKING, MISCHIEVOUS, PROUD, CONCERNED, SLEEPING }
enum class PetActivity { IDLE, OBSERVING, ANALYZING, RESPONDING }
enum class PetAnimation { IDLE, CURIOUS, THINKING, MISCHIEVOUS, PROUD, CONCERNED, SLEEPING,
    WAVE, JUMP, LOOK_LEFT, LOOK_RIGHT,
    HAPPY, SURPRISED, CONFUSED, SHY, CHEER, PUZZLED, ANGRY, SAD, LOVE,
    THINKING_POSE, SLEEP_POSE }
enum class SceneSentiment { UNKNOWN, POSITIVE, NEUTRAL, LOW }
enum class SceneSensitivity { NORMAL, SENSITIVE }
enum class SceneRisk { LOW, MEDIUM, HIGH }
enum class BubbleStyle { NORMAL, GENTLE, POSITIVE, IDEA, WARNING, DANGER }
enum class ActionType { ANIMATION, PET_BUBBLE, OVERLAY, REPLY_PANEL, CONFIRMATION }
enum class AnalysisFailureReason { NETWORK, MODEL, TIMEOUT, CANCELLED, UNKNOWN }
enum class DismissReason { USER_CLOSED, TIMEOUT, REPLACED }
enum class BehaviorIntent { SILENT, ANIMATE, SPEAK }
enum class PetTone { NEUTRAL, PLAYFUL, TEASING, GENTLE }

data class SceneSummary(
    val sentiment: SceneSentiment = SceneSentiment.UNKNOWN,
    val sensitivity: SceneSensitivity = SceneSensitivity.NORMAL,
    val risk: SceneRisk = SceneRisk.LOW,
    val needsReply: Boolean = false,
    /** Ephemeral model context: never written into a SafeCommitBatch. */
    val summary: String? = null
)

data class RuntimeFailure(val reason: AnalysisFailureReason, val retryable: Boolean)
data class ProactiveReservation(val day: LocalDate, val actionType: ActionType, val budgetCost: Int) {
    init { require(budgetCost > 0) }
}

data class RuntimeSnapshot(
    val state: PetState,
    val version: Long,
    val recentEventIds: List<EventId>,
    val recentActionIds: List<ActionRequestId>,
    val pendingReservations: Map<ActionRequestId, ProactiveReservation>
) {
    fun normalized(): RuntimeSnapshot = copy(
        state = state.normalized(), version = version.coerceAtLeast(0),
        recentEventIds = recentEventIds.distinct().takeLast(256),
        recentActionIds = recentActionIds.distinct().takeLast(256)
    )
}

fun interface PetClock { fun now(): Instant }
fun interface PetRandom { fun nextFloat(): Float }
fun interface PetIdGenerator { fun next(): String }
