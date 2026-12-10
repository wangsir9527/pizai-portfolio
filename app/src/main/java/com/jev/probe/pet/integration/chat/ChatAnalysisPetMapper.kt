package com.jev.probe.pet.integration.chat

import com.jev.probe.core.Analysis
import com.jev.probe.core.Choice
import com.jev.probe.core.RankedReply
import com.jev.probe.core.Score
import com.jev.probe.pet.core.*

data class MappedChatAnalysis(val scene: SceneSummary, val candidates: List<String>)

/** Maps only controlled judgment fields; captured messages and model errors are intentionally absent. */
class ChatAnalysisPetMapper {
    fun map(analysis: Analysis, replies: List<RankedReply>): MappedChatAnalysis {
        val risk = riskOf(analysis.dangerLevel)
        val intent = normalize(analysis.trueIntent, INTENTS)
        val need = normalize(analysis.sheNeeds, NEEDS)
        val action = normalize(analysis.bestAction, ACTIONS)
        val invalidChoice = intent == UNKNOWN || need == UNKNOWN || action == UNKNOWN
        val replyScore = analysis.shouldReplyNow
        val invalidReplyScore = replyScore != null && (!replyScore.isFinite() || replyScore !in 0.0..1.0)
        val needsReply = replyScore?.takeIf { it.isFinite() && it in 0.0..1.0 }?.let { it >= 0.5 } ?: false
        val sentiment = when {
            risk == SceneRisk.HIGH || intent == "VENT_ANGER" -> SceneSentiment.LOW
            intent in POSITIVE_INTENTS && analysis.tensionResolved?.let {
                it.isFinite() && it in 0.0..1.0 && it >= 0.7
            } == true -> SceneSentiment.POSITIVE
            invalidChoice -> SceneSentiment.UNKNOWN
            else -> SceneSentiment.NEUTRAL
        }
        val sensitive = risk == SceneRisk.HIGH || invalidChoice || invalidReplyScore
        val summary = "intent=$intent;need=$need;action=$action;reply=$needsReply"
        val candidates = SafeReplyCandidates.normalize(replies).map(SafeReplyCandidate::text)
        return MappedChatAnalysis(
            SceneSummary(
                sentiment = sentiment,
                sensitivity = if (sensitive) SceneSensitivity.SENSITIVE else SceneSensitivity.NORMAL,
                risk = risk,
                needsReply = needsReply,
                summary = summary
            ),
            candidates
        )
    }

    private fun riskOf(score: Score?): SceneRisk {
        if (score == null || !score.score.isFinite() || score.maxLevel <= 0 ||
            score.score < 0.0 || score.score > score.maxLevel.toDouble()) return SceneRisk.HIGH
        val normalized = score.score / score.maxLevel * 9.0
        return when {
            normalized <= 2.0 -> SceneRisk.LOW
            normalized <= 5.0 -> SceneRisk.MEDIUM
            else -> SceneRisk.HIGH
        }
    }

    private fun normalize(choice: Choice?, values: Map<String, String>): String {
        val raw = choice?.choice?.trim()?.lowercase() ?: return UNKNOWN
        return values[raw] ?: UNKNOWN
    }

    companion object {
        private const val UNKNOWN = "UNKNOWN"
        private val POSITIVE_INTENTS = setOf("CASUAL_CHAT", "CLOSE_TOPIC")
        private val INTENTS = mapOf(
            "confirm_you_care" to "CONFIRM_CARE",
            "vent_anger" to "VENT_ANGER",
            "request_action" to "REQUEST_ACTION",
            "seek_explanation" to "SEEK_EXPLANATION",
            "casual_chat" to "CASUAL_CHAT",
            "close_topic" to "CLOSE_TOPIC"
        )
        private val NEEDS = mapOf(
            "apology" to "APOLOGY",
            "action" to "ACTION",
            "explanation" to "EXPLANATION",
            "care" to "CARE",
            "nothing" to "NOTHING"
        )
        private val ACTIONS = mapOf(
            "check_history" to "CHECK_HISTORY",
            "apologize" to "APOLOGIZE",
            "give_commitment" to "GIVE_COMMITMENT",
            "explain" to "EXPLAIN",
            "acknowledge" to "ACKNOWLEDGE",
            "say_less" to "SAY_LESS",
            "make_plan" to "MAKE_PLAN"
        )
    }
}
