package com.jev.probe.pet.core

data class BrainRequest(val scene: SceneSummary, val memory: List<String>, val state: PetState)
data class BehaviorDecision(
    val intent: BehaviorIntent,
    val mood: PetMood,
    val animation: PetAnimation?,
    val message: String?,
    val tone: PetTone,
    val confidence: Float
)
sealed interface BrainResult {
    data class Decided(val decision: BehaviorDecision) : BrainResult
    data class Failed(val reason: AnalysisFailureReason) : BrainResult
}

/** Invoked by the integration layer outside the runtime actor. */
fun interface PetBrain { suspend fun decide(request: BrainRequest): BrainResult }
