package com.jev.probe.pet.integration.model

data class BehaviorPrompt(val system: String, val user: String)

fun interface BehaviorModelGateway {
    suspend fun complete(requestId: String, prompt: BehaviorPrompt): String
}
