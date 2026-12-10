package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.SceneSummary
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MemoryContextProviderTest {
    @Test fun `memory loader is never touched without independent authorization`() = runTest {
        var calls = 0
        val provider = AuthorizedMemoryContextProvider(
            authorization = authorization(memory = false),
            loader = MemorySummaryLoader { _, _ ->
                calls++
                listOf("SECRET-KEY", "RAW-CHAT")
            }
        )

        assertTrue(provider.relevantFor(SceneSummary(summary = "scene"), 5).isEmpty())
        assertEquals(0, calls)
    }

    @Test fun `authorized memory remains relevant count and length bounded`() = runTest {
        val requested = mutableListOf<Pair<SceneSummary, Int>>()
        val scene = SceneSummary(summary = "intent=CARE")
        val provider = AuthorizedMemoryContextProvider(
            authorization = authorization(memory = true),
            loader = MemorySummaryLoader { actualScene, limit ->
                requested += actualScene to limit
                listOf(" one ", "two\u0001line", "长".repeat(300), "four", "five", "SIXTH")
            }
        )

        val result = provider.relevantFor(scene, 99)

        assertEquals(listOf(scene to 5), requested)
        assertEquals(5, result.size)
        assertEquals("one", result[0])
        assertFalse(result[1].any(Char::isISOControl))
        assertTrue(result[2].codePointCount(0, result[2].length) <= 160)
        assertFalse(result.contains("SIXTH"))
    }

    @Test fun `authorized memory cleaning preserves emoji and removes spoofing unicode`() = runTest {
        val provider = AuthorizedMemoryContextProvider(
            authorization = authorization(memory = true),
            loader = MemorySummaryLoader { _, _ ->
                listOf("memory👩‍💻${'\u202E'}spoof${'\uD800'}end")
            }
        )

        val value = provider.relevantFor(SceneSummary(), 1).single()

        assertTrue(value.contains("👩‍💻"))
        assertTrue(com.jev.probe.pet.core.SafeTextBoundary.isSafe(value))
        assertFalse(value.contains('\u202E'))
        assertFalse(value.contains('\uD800'))
    }

    private fun authorization(memory: Boolean) = object : BehaviorPrivacyAuthorization {
        override fun mayUseCurrentScene() = true
        override fun mayUseMemory() = memory
    }
}
