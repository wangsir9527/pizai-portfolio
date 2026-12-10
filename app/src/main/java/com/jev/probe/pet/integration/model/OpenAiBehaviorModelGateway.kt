package com.jev.probe.pet.integration.model

import android.util.Log
import com.jev.probe.jev.ApiException
import com.jev.probe.jev.HttpJson
import com.jev.probe.jev.Route
import com.jev.probe.pet.core.AnalysisFailureReason
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OpenAiBehaviorModelGateway(
    private val endpoints: ModelEndpointProvider,
    private val post: JsonPost = JsonPost { endpoint, body ->
        HttpJson.post(endpoint.url, endpoint.key, body, Route.REPLY, endpoint.headers)
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4),
    private val elapsedNanos: () -> Long = System::nanoTime,
    private val logResult: (stage: String, requestId: String, durationMs: Long, result: String) -> Unit =
        { stage, requestId, durationMs, result ->
            Log.i("PET_BRAIN", "stage=$stage requestId=$requestId durationMs=$durationMs result=$result")
        }
) : BehaviorModelGateway {
    override suspend fun complete(requestId: String, prompt: BehaviorPrompt): String = withContext(ioDispatcher) {
        val started = elapsedNanos()
        try {
            val endpoint = endpoints.endpoint(ModelRoute.BEHAVIOR)
            if (endpoint.url.isBlank() || endpoint.model.isBlank() || endpoint.key.isBlank())
                throw MissingModelConfiguration()
            val body = JSONObject()
                .put("model", endpoint.model)
                .put("temperature", 0.65)
                .put("messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", prompt.system))
                    .put(JSONObject().put("role", "user").put("content", prompt.user)))
            val response = post.post(endpoint, body)
            currentCoroutineContext().ensureActive()
            val content = try {
                val value = response.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").get("content")
                value as? String ?: throw InvalidModelResponse()
            } catch (error: InvalidModelResponse) {
                throw error
            } catch (_: Exception) {
                throw InvalidModelResponse()
            }
            if (content.isBlank()) throw InvalidModelResponse()
            logResult("behavior_complete", requestId, durationMs(started), "success")
            content
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: MissingModelConfiguration) {
            logResult("behavior_complete", requestId, durationMs(started), "missing_configuration")
            throw error
        } catch (error: InvalidModelResponse) {
            logResult("behavior_complete", requestId, durationMs(started), "invalid_response")
            throw error
        } catch (error: BehaviorGatewayException) {
            logResult("behavior_complete", requestId, durationMs(started), error.reason.name)
            throw error
        } catch (error: SocketTimeoutException) {
            throw gatewayFailure(requestId, started, AnalysisFailureReason.TIMEOUT)
        } catch (error: ApiException) {
            val reason = if (error.reason == com.jev.probe.jev.ApiFailureReason.TIMEOUT)
                AnalysisFailureReason.TIMEOUT else AnalysisFailureReason.NETWORK
            throw gatewayFailure(requestId, started, reason)
        } catch (error: IOException) {
            throw gatewayFailure(requestId, started, AnalysisFailureReason.NETWORK)
        } catch (_: Exception) {
            throw gatewayFailure(requestId, started, AnalysisFailureReason.NETWORK)
        }
    }

    private fun gatewayFailure(requestId: String, started: Long,
        reason: AnalysisFailureReason): BehaviorGatewayException {
        logResult("behavior_complete", requestId, durationMs(started), reason.name)
        return BehaviorGatewayException(reason)
    }

    private fun durationMs(started: Long): Long = ((elapsedNanos() - started) / 1_000_000L).coerceAtLeast(0)
}
