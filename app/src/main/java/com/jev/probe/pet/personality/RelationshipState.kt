package com.jev.probe.pet.personality

enum class RelationshipStage { NEW, FAMILIAR, CLOSE }
data class RelationshipState(val intimacy: Int, val stage: RelationshipStage) {
    companion object {
        fun from(rawIntimacy: Int): RelationshipState {
            val intimacy = rawIntimacy.coerceIn(0, 100)
            val stage = when (intimacy) {
                in 0..24 -> RelationshipStage.NEW
                in 25..59 -> RelationshipStage.FAMILIAR
                else -> RelationshipStage.CLOSE
            }
            return RelationshipState(intimacy, stage)
        }
    }
}
