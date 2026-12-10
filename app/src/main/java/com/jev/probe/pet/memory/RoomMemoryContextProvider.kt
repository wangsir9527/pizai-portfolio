package com.jev.probe.pet.memory

import com.jev.probe.pet.core.SceneSummary
import com.jev.probe.pet.integration.chat.MemorySummaryLoader
import com.jev.probe.pet.memory.db.AppDatabaseProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class RoomMemoryContextProvider(
    private val databases: AppDatabaseProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : MemorySummaryLoader {
    @Suppress("UNUSED_PARAMETER")
    override suspend fun load(scene: SceneSummary, limit: Int): List<String> =
        withContext(ioDispatcher) {
            val boundedLimit = limit.coerceIn(0, MAX_ITEMS)
            if (boundedLimit == 0) emptyList()
            else databases.get().knowledgeDao().recentMemorySummaries(boundedLimit)
        }

    private companion object { const val MAX_ITEMS = 5 }
}
