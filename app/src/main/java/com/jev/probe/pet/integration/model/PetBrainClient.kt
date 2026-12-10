package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.*
import com.jev.probe.pet.personality.PetPromptComposer
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.CancellationException

class PetBrainClient(
    private val gateway: BehaviorModelGateway,
    private val parser: BehaviorDecisionParser = BehaviorDecisionParser(),
    private val requestId: () -> String = { UUID.randomUUID().toString() }
) : PetBrain {
    override suspend fun decide(request: BrainRequest): BrainResult = try {
        when (val parsed = parser.parse(gateway.complete(requestId(), PetPromptComposer.compose(request)))) {
            is DecisionParseResult.Valid -> BrainResult.Decided(parsed.decision)
            is DecisionParseResult.Invalid -> BrainResult.Failed(AnalysisFailureReason.MODEL)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: BehaviorGatewayException) {
        BrainResult.Failed(error.reason)
    } catch (_: MissingModelConfiguration) {
        BrainResult.Failed(AnalysisFailureReason.MODEL)
    } catch (_: InvalidModelResponse) {
        BrainResult.Failed(AnalysisFailureReason.MODEL)
    } catch (_: SocketTimeoutException) {
        BrainResult.Failed(AnalysisFailureReason.TIMEOUT)
    } catch (_: IOException) {
        BrainResult.Failed(AnalysisFailureReason.NETWORK)
    } catch (_: Exception) {
        BrainResult.Failed(AnalysisFailureReason.MODEL)
    }
}
