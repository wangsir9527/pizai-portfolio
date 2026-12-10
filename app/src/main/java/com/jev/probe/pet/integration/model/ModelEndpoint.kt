package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.AnalysisFailureReason
import org.json.JSONObject

enum class ModelRoute { JUDGE, REPLY, BEHAVIOR }

class ModelEndpoint(
    val url: String,
    val model: String,
    val key: String,
    headers: Map<String, String>
) {
    val headers: Map<String, String> = headers.toMap()

    override fun toString(): String =
        "ModelEndpoint(configured=${url.isNotBlank() && model.isNotBlank() && key.isNotBlank()}, " +
            "headers=${headers.keys.sorted()})"
}

fun interface ModelEndpointProvider {
    fun endpoint(route: ModelRoute): ModelEndpoint
}

fun interface JsonPost {
    suspend fun post(endpoint: ModelEndpoint, body: JSONObject): JSONObject
}

class MissingModelConfiguration : RuntimeException("missing behavior model configuration")
class InvalidModelResponse : RuntimeException("invalid behavior model response")
class BehaviorGatewayException(val reason: AnalysisFailureReason) :
    RuntimeException("behavior gateway ${reason.name}")
