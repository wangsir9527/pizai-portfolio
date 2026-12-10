package com.jev.probe.jev

import android.util.Log
import com.jev.probe.core.Analysis
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Choice
import com.jev.probe.core.RankedReply
import com.jev.probe.core.Score
import com.jev.probe.core.kb.ChatContext
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.integration.model.ModelRoute
import com.jev.probe.pet.integration.model.JsonPost
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * The Jev judgment route only: the 7 judgment questions in one call, and the
 * ranking question over already-drafted candidates. Endpoint material always
 * comes from the single committed model-settings snapshot.
 */
class JudgeClient(
    private val endpoints: ModelEndpointProvider,
    private val post: JsonPost = JsonPost { endpoint, body ->
        HttpJson.post(endpoint.url, endpoint.key, body, Route.JUDGE, endpoint.headers)
    },
    private val logFailure: (status: Int?, reason: ApiFailureReason) -> Unit = { status, reason ->
        Log.w(TAG, "route=JUDGE status=${status ?: "none"} reason=${reason.name}")
    }
) {

    /**
     * The 7 judgment questions (fast, ~1s). Errors are returned, not thrown.
     *
     * @param ctx D-stage knowledge context; null or empty means the request body
     *        is byte-for-byte what v1.2 sent.
     */
    suspend fun judge(snapshot: ChatSnapshot, relationship: String, ctx: ChatContext? = null): Analysis {
        val start = System.currentTimeMillis()
        return try {
            val answers = postDecisions(
                snapshot, relationship, ctx,
                JevQuestions.judge()
            )
            Analysis(
                trueIntent = parseChoice(answers.optJSONObject("true_intent")),
                dangerLevel = parseScore(answers.optJSONObject("danger_level")),
                sheNeeds = parseChoice(answers.optJSONObject("she_needs")),
                shouldReplyNow = answers.optJSONObject("should_reply_now")?.optDouble("noul"),
                bestAction = parseChoice(answers.optJSONObject("best_action")),
                tensionResolved = answers.optJSONObject("tension_resolved")?.optDouble("noul"),
                literalQuestion = answers.optJSONObject("literal_question")?.optDouble("noul"),
                rankedReplies = emptyList(),
                latencyMs = System.currentTimeMillis() - start
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: ApiException) {
            logFailure(e.status, e.reason)
            Analysis(null, null, null, null, null, null, null, emptyList(),
                System.currentTimeMillis() - start, error = MODEL_REQUEST_FAILED)
        } catch (_: Exception) {
            logFailure(null, ApiFailureReason.UNEXPECTED)
            Analysis(null, null, null, null, null, null, null, emptyList(),
                System.currentTimeMillis() - start, error = MODEL_REQUEST_FAILED)
        }
    }

    /** Ask Jev which of the candidate replies is best; throws on failure. */
    suspend fun rank(
        snapshot: ChatSnapshot,
        relationship: String,
        candidates: List<String>,
        ctx: ChatContext? = null
    ): List<RankedReply> {
        val boundedCandidates = candidates.map(ModelOutboundBoundary::candidate)
        val questions = JSONObject().put("best_reply",
            JevQuestions.rankQuestion(boundedCandidates).getJSONObject("best_reply"))
        val answers = postDecisions(snapshot, relationship, ctx, questions)
        return parseRanked(answers.optJSONObject("best_reply"), boundedCandidates)
    }

    /**
     * POST one decisions request, with the knowledge fields when there are any.
     *
     * Compatibility retry is limited to payload/schema rejection. Authentication,
     * timeout, rate-limit and transport failures cannot be repaired by removing
     * context and must never multiply requests.
     */
    private suspend fun postDecisions(
        snapshot: ChatSnapshot,
        relationship: String,
        ctx: ChatContext?,
        questions: JSONObject
    ): JSONObject {
        val outbound = ModelOutboundBoundary.context(relationship, ctx)
        val enriched = outbound.background.isNotBlank() || outbound.history.isNotEmpty()
        return try {
            send(JevQuestions.buildState(
                snapshot, outbound.relationship, outbound.background, outbound.history), questions)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: ApiException) {
            if (enriched && e.reason == ApiFailureReason.HTTP_STATUS &&
                e.status in PAYLOAD_REJECTION_STATUSES) {
                logFailure(e.status, e.reason)
                send(JevQuestions.buildState(snapshot, outbound.relationship), questions)
            } else throw e
        }
    }

    private suspend fun send(state: JSONObject, questions: JSONObject): JSONObject {
        val endpoint = endpoints.endpoint(ModelRoute.JUDGE)
        val body = JSONObject()
            .put("model", endpoint.model)
            .put("state", state)
            .put("questions", questions)
        val resp = post.post(endpoint, body)
        return resp.optJSONObject("answers") ?: JSONObject()
    }

    private fun parseChoice(o: JSONObject?): Choice? {
        o ?: return null
        val probs = HashMap<String, Double>()
        o.optJSONObject("probabilities")?.let { p ->
            p.keys().forEach { k -> probs[k] = p.optDouble(k) }
        }
        return Choice(o.optString("choice"), o.optDouble("confidence", 0.0), probs)
    }

    private fun parseScore(o: JSONObject?): Score? {
        o ?: return null
        val legend = o.optJSONObject("legend")
        val maxLevel = legend?.keys()?.asSequence()?.mapNotNull { it.toIntOrNull() }?.maxOrNull() ?: 9
        return Score(o.optDouble("score", 0.0), o.optDouble("confidence", 0.0), maxLevel)
    }

    private fun parseRanked(o: JSONObject?, candidates: List<String>): List<RankedReply> {
        val keys = listOf("reply_a", "reply_b", "reply_c")
        val probs = o?.optJSONObject("probabilities")
        val list = candidates.mapIndexed { i, text ->
            RankedReply(text, probs?.optDouble(keys.getOrElse(i) { "" }, 0.0) ?: 0.0)
        }
        return list.sortedByDescending { it.prob }
    }

    companion object {
        private const val TAG = "JEVASSIST"
        private const val MODEL_REQUEST_FAILED = "MODEL_REQUEST_FAILED"
        private val PAYLOAD_REJECTION_STATUSES = setOf(400, 413, 422)
    }
}
