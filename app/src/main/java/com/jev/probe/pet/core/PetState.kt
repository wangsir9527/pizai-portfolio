package com.jev.probe.pet.core

import java.time.Instant
import java.time.LocalDate

data class PetContext(
    val source: RuntimeContextKey? = null,
    val isSensitiveScene: Boolean = false,
    val sceneRisk: SceneRisk = SceneRisk.LOW,
    val dismissalStreak: Int = 0,
    val ignoredStreak: Int = 0,
    val lastFailure: RuntimeFailure? = null
)

data class PetState(
    val presenceMode: PresenceMode = PresenceMode.LOW_DISTURBANCE,
    val mood: PetMood = PetMood.IDLE,
    val energy: Float = 1f,
    val intimacy: Int = 0,
    val teasingAcceptance: Float = 0.5f,
    val activity: PetActivity = PetActivity.IDLE,
    val lastInteractionAt: Instant? = null,
    val proactiveBudget: Int = 3,
    val proactiveBudgetDay: LocalDate? = null,
    val cooldowns: Map<ActionType, Instant> = emptyMap(),
    val context: PetContext = PetContext()
) {
    fun normalized(): PetState = copy(
        energy = energy.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f,
        intimacy = intimacy.coerceIn(0, 100),
        teasingAcceptance = teasingAcceptance.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f,
        proactiveBudget = proactiveBudget.coerceIn(0, 3),
        context = context.copy(
            dismissalStreak = context.dismissalStreak.coerceIn(0, 100),
            ignoredStreak = context.ignoredStreak.coerceIn(0, 100)
        )
    )
}
