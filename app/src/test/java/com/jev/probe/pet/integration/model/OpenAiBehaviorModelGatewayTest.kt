package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.AnalysisFailureReason
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OpenAiBehaviorModelGatewayTest {
    @Test fun `gateway sends exact system user request and reads only assistant string`() = runTest {
        val endpoint = ModelEndpoint(
            "https://example.invalid/v1/chat/completions",
            "pet-model",
            "SECRET-BEHAVIOR-KEY",
            mapOf("X-Test" to "safe")
        )
        var posted: JSONObject? = null
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gateway = OpenAiBehaviorModelGateway(
            ModelEndpointProvider { endpoint },
            JsonPost { actual, body ->
                assertSame(endpoint, actual)
                posted = body
                JSONObject().put("choices", org.json.JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", "{\"ok\":true}"))
                ))
            },
            dispatcher,
            logResult = { _, _, _, _ -> }
        )

        val result = async { gateway.complete("request-7", BehaviorPrompt("system-prompt", "user-prompt")) }
        advanceUntilIdle()

        assertEquals("{\"ok\":true}", result.await())
        assertNotNull(posted)
        val body = posted!!
        assertEquals("pet-model", body.getString("model"))
        assertEquals(0.65, body.getDouble("temperature"), 0.0)
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("system-prompt", messages.getJSONObject(0).getString("content"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("user-prompt", messages.getJSONObject(1).getString("content"))
    }

    @Test fun `endpoint diagnostics redact url key model and header values`() {
        val endpoint = ModelEndpoint(
            "https://private.example/secret-path",
            "private-model",
            "SECRET-BEHAVIOR-KEY",
            mapOf("Authorization-Shadow" to "SECRET-HEADER")
        )
        val text = endpoint.toString()
        assertFalse(text.contains("private.example"))
        assertFalse(text.contains("private-model"))
        assertFalse(text.contains("SECRET-BEHAVIOR-KEY"))
        assertFalse(text.contains("SECRET-HEADER"))
    }

    @Test fun `missing configuration and non string assistant content fail structurally`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val missing = OpenAiBehaviorModelGateway(
            ModelEndpointProvider { ModelEndpoint("", "", "", emptyMap()) },
            JsonPost { _, _ -> error("transport must not run") },
            dispatcher,
            logResult = { _, _, _, _ -> }
        )
        val missingCall = async { runCatching { missing.complete("r1", BehaviorPrompt("s", "u")) }.exceptionOrNull() }
        advanceUntilIdle()
        assertTrue(missingCall.await() is MissingModelConfiguration)

        val invalid = OpenAiBehaviorModelGateway(
            ModelEndpointProvider { ModelEndpoint("https://example.invalid", "m", "k", emptyMap()) },
            JsonPost { _, _ -> JSONObject("""{"choices":[{"message":{"content":7}}]}""") },
            dispatcher,
            logResult = { _, _, _, _ -> }
        )
        val invalidCall = async { runCatching { invalid.complete("r2", BehaviorPrompt("s", "u")) }.exceptionOrNull() }
        advanceUntilIdle()
        assertTrue(invalidCall.await() is InvalidModelResponse)
    }

    @Test fun `transport cancellation propagates without conversion`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gateway = OpenAiBehaviorModelGateway(
            ModelEndpointProvider { ModelEndpoint("https://example.invalid", "m", "k", emptyMap()) },
            JsonPost { _, _ -> awaitCancellation() },
            dispatcher,
            logResult = { _, _, _, _ -> fail("cancellation must not be logged as a result") }
        )
        val call = async { gateway.complete("r", BehaviorPrompt("s", "u")) }
        runCurrent()
        call.cancel(CancellationException("caller"))
        advanceUntilIdle()
        assertTrue(call.isCancelled)
    }

    @Test fun `empty and invalid api responses preserve network failure mapping`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        listOf(com.jev.probe.jev.ApiFailureReason.EMPTY_RESPONSE,
            com.jev.probe.jev.ApiFailureReason.INVALID_RESPONSE).forEach { reason ->
            val gateway = OpenAiBehaviorModelGateway(
                ModelEndpointProvider { ModelEndpoint("https://example.invalid", "m", "k", emptyMap()) },
                JsonPost { _, _ -> throw com.jev.probe.jev.ApiException(com.jev.probe.jev.Route.REPLY, 200, reason) },
                dispatcher,
                logResult = { _, _, _, _ -> }
            )
            val failure = async { runCatching { gateway.complete("r", BehaviorPrompt("s", "u")) }.exceptionOrNull() }
            advanceUntilIdle()
            assertEquals(AnalysisFailureReason.NETWORK,
                (failure.await() as BehaviorGatewayException).reason)
        }
    }
}
