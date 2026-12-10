package com.jev.probe.pet.memory.support

import com.jev.probe.pet.core.RuntimeSnapshot
import com.jev.probe.pet.memory.PersistResult
import com.jev.probe.pet.memory.PetMemoryRepository
import com.jev.probe.pet.memory.SafeCommitBatch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class InMemoryPetMemoryRepository : PetMemoryRepository {
    private val lock = Mutex()
    private var saved: RuntimeSnapshot? = null

    override suspend fun load(): RuntimeSnapshot? = lock.withLock { saved?.detached() }

    override suspend fun commit(batch: SafeCommitBatch): PersistResult = lock.withLock {
        saved = batch.snapshot.normalized().detached()
        PersistResult.COMMITTED
    }

    private fun RuntimeSnapshot.detached(): RuntimeSnapshot = copy(
        recentEventIds = recentEventIds.toList(),
        recentActionIds = recentActionIds.toList(),
        pendingReservations = pendingReservations.toMap()
    )
}
