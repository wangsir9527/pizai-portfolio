package com.jev.probe.pet.personality

import com.jev.probe.pet.core.*

class PersonalityPolicy(private val minimumConfidence: Float = 0.55f) {
    fun sanitize(decision: BehaviorDecision, scene: SceneSummary, latestState: PetState): BehaviorDecision {
        if (!decision.confidence.isFinite() || decision.confidence < minimumConfidence)
            return decision.copy(intent = BehaviorIntent.SILENT, message = null, animation = null)
        val unsafe = scene.sensitivity == SceneSensitivity.SENSITIVE || scene.sentiment == SceneSentiment.LOW ||
            scene.risk == SceneRisk.HIGH || latestState.context.isSensitiveScene ||
            latestState.context.sceneRisk == SceneRisk.HIGH || latestState.mood == PetMood.CONCERNED
        if (unsafe) return decision.copy(intent = BehaviorIntent.ANIMATE, message = null,
            animation = PetAnimation.CONCERNED, tone = PetTone.GENTLE)
        val relationship = RelationshipState.from(latestState.intimacy)
        if (decision.tone == PetTone.TEASING &&
            (relationship.stage != RelationshipStage.CLOSE || latestState.teasingAcceptance < 0.7f))
            return decision.copy(intent = BehaviorIntent.ANIMATE, message = null,
                animation = decision.animation ?: PetAnimation.MISCHIEVOUS)
        if (decision.intent == BehaviorIntent.SPEAK && decision.message.isNullOrBlank())
            return decision.copy(intent = BehaviorIntent.SILENT, message = null)
        return decision
    }
}
