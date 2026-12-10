package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.*
import java.util.concurrent.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PetBrainClientTest {
    private val request = BrainRequest(SceneSummary(summary = "intent=CASUAL_CHAT"), emptyList(), PetState())

    @Test fun `a later invalid response never reuses an earlier valid decision`() = runTest {
        val responses = ArrayDeque(listOf(validJson("first line"), "not-json"))
        val client = PetBrainClient(BehaviorModelGateway { _, _ -> responses.removeFirst() }) { "brain-request" }

        val first = client.decide(request)
        val second = client.decide(request)

        assertTrue(first is BrainResult.Decided)
        assertEquals(BrainResult.Failed(AnalysisFailureReason.MODEL), second)
        assertFalse(second.toString().contains("first line"))
    }

    @Test fun `cancellation propagates instead of becoming a network failure`() = runTest {
        val client = PetBrainClient(BehaviorModelGateway { _, _ -> throw CancellationException("cancel") }) { "r" }
        try {
            client.decide(request)
            fail("expected cancellation")
        } catch (_: CancellationException) {
            // Expected: callers own cancellation and no failure action is manufactured.
        }
    }

    @Test fun `gateway failures map to existing structured failure enum only`() = runTest {
        val cases = listOf(
            MissingModelConfiguration() to AnalysisFailureReason.MODEL,
            BehaviorGatewayException(AnalysisFailureReason.TIMEOUT) to AnalysisFailureReason.TIMEOUT,
            BehaviorGatewayException(AnalysisFailureReason.NETWORK) to AnalysisFailureReason.NETWORK,
            InvalidModelResponse() to AnalysisFailureReason.MODEL
        )
        cases.forEach { (error, expected) ->
            val client = PetBrainClient(BehaviorModelGateway { _, _ -> throw error }) { "r" }
            val result = client.decide(request)
            assertEquals(BrainResult.Failed(expected), result)
            assertFalse(result.toString().contains(error.message.orEmpty()))
        }
    }

    private fun validJson(message: String) =
        """{"mood":"MISCHIEVOUS","intent":"SPEAK","animation":"PROUD","message":"$message","tone":"TEASING","urgency":0.2,"confidence":0.9}"""
}
