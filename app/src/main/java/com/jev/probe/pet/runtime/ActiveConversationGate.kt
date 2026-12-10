package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.RuntimeContextKey

data class GateSnapshot(val revision: Long, val current: RuntimeContextKey?)

/** Capture integration advances this before enqueueing; the actor only reads snapshot(). */
interface ActiveConversationGate {
    fun advanceSnapshot(key: RuntimeContextKey): GateSnapshot
    fun advanceAnalysis(key: RuntimeContextKey): GateSnapshot
    fun revokeAnalysis(key: RuntimeContextKey): GateSnapshot
    fun invalidate(windowEpoch: Long): GateSnapshot
    fun snapshot(): GateSnapshot
}

class MonotonicConversationGate : ActiveConversationGate {
    private var current = GateSnapshot(0, null)
    private var tombstoneEpoch = -1L
    private var highestEpoch = -1L

    @Synchronized override fun snapshot(): GateSnapshot = current

    @Synchronized override fun advanceSnapshot(key: RuntimeContextKey): GateSnapshot {
        require(key.requestId == null)
        if (key.windowEpoch <= tombstoneEpoch || key.windowEpoch < highestEpoch) return current
        val old = current.current
        if (old != null && key.windowEpoch == old.windowEpoch) {
            if (key.generationId < old.generationId) return current
            if (key.generationId == old.generationId) return current // Keep the active request ID.
        }
        highestEpoch = key.windowEpoch
        current = GateSnapshot(current.revision + 1, key)
        return current
    }

    @Synchronized override fun advanceAnalysis(key: RuntimeContextKey): GateSnapshot {
        require(key.requestId != null)
        val old = current.current ?: return current
        if (old.windowPackage != key.windowPackage || old.windowId != key.windowId ||
            old.windowEpoch != key.windowEpoch || old.conversationId != key.conversationId ||
            old.generationId != key.generationId || key.windowEpoch <= tombstoneEpoch) return current
        if (old.requestId == key.requestId) return current
        // Request IDs are opaque. The caller must have passed Plan 02's current-token check.
        current = GateSnapshot(current.revision + 1, key)
        return current
    }

    /** Revokes only one exact request while retaining its snapshot for a future explicit retry. */
    @Synchronized override fun revokeAnalysis(key: RuntimeContextKey): GateSnapshot {
        if (key.requestId == null || current.current != key) return current
        current = GateSnapshot(current.revision + 1, key.copy(requestId = null))
        return current
    }

    @Synchronized override fun invalidate(windowEpoch: Long): GateSnapshot {
        if (windowEpoch < highestEpoch || windowEpoch < tombstoneEpoch) return current
        val advanced = windowEpoch > tombstoneEpoch || current.current != null
        highestEpoch = maxOf(highestEpoch, windowEpoch)
        tombstoneEpoch = maxOf(tombstoneEpoch, windowEpoch)
        if (advanced) current = GateSnapshot(current.revision + 1, null)
        return current
    }
}
