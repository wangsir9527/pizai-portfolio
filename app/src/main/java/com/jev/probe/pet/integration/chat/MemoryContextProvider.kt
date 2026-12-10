package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.SceneSummary
import com.jev.probe.pet.core.SafeTextBoundary

interface BehaviorPrivacyAuthorization {
    fun mayUseCurrentScene(): Boolean
    fun mayUseMemory(): Boolean
}

fun interface MemoryContextProvider {
    suspend fun relevantFor(scene: SceneSummary, limit: Int): List<String>
}

/** The loader boundary accepts only already-structured memory summaries, never a raw database handle. */
fun interface MemorySummaryLoader {
    suspend fun load(scene: SceneSummary, limit: Int): List<String>
}

class AuthorizedMemoryContextProvider(
    private val authorization: BehaviorPrivacyAuthorization,
    private val loader: MemorySummaryLoader
) : MemoryContextProvider {
    override suspend fun relevantFor(scene: SceneSummary, limit: Int): List<String> {
        if (!authorization.mayUseMemory()) return emptyList()
        val boundedLimit = limit.coerceIn(0, MAX_ITEMS)
        if (boundedLimit == 0) return emptyList()
        return loader.load(scene, boundedLimit).asSequence()
            .map { SafeTextBoundary.sanitizeAndTruncate(it, MAX_ITEM_CODE_POINTS).trim() }
            .filter { it.isNotBlank() }
            .take(boundedLimit)
            .toList()
    }

    companion object {
        private const val MAX_ITEMS = 5
        private const val MAX_ITEM_CODE_POINTS = 160
    }
}
