package com.jev.probe.capture

import com.jev.probe.pet.integration.chat.MemorySummaryLoader
import com.jev.probe.pet.memory.PetMemoryRepository
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCaptureCompositionContractTest {
    @Test
    fun composition_requires_injected_pet_memory_and_memory_summary_loader() {
        val constructorTypes = ChatCaptureComposition::class.java.declaredConstructors
            .map { it.parameterTypes.toSet() }

        assertTrue(constructorTypes.any { types ->
            PetMemoryRepository::class.java in types && MemorySummaryLoader::class.java in types
        })
    }

    @Test
    fun composition_exposes_a_suspendable_shutdown_join() {
        val method = ChatCaptureComposition::class.java.declaredMethods.single {
            it.name == "stopAndJoin"
        }

        assertTrue(method.parameterTypes.last().name == "kotlin.coroutines.Continuation")
    }
}
