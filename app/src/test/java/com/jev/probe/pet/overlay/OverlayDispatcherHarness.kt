package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.*
import com.jev.probe.pet.runtime.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/** Obtains real sealed approvals through PetRuntime's effect worker. */
internal class OverlayDispatcherHarness(private val scope: CoroutineScope,
    mainDispatcher: CoroutineDispatcher) {
    val gate = MonotonicConversationGate()
    val pet = FakePetWindowSurface()
    val motionClock = TimedOverlayScheduler()
    val content = FakeContentWindowSurface()
    val panel = ReplyPanelController(content, FakeBubbleScheduler())
    val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 0.9375f),
        AvailableBoundsProvider { AvailableBounds(0, 24, 1080, 2200) },
        object : PetPositionStore {
            override fun load(): PetAnchor? = null
            override fun save(anchor: PetAnchor) = Unit
        }, 64, motionClock, { motionClock.nowMs }, { error(it) })
    val dispatcher = PetOverlayActionDispatcher(host, panel, mainDispatcher, { _, _ -> })
    val approved = mutableListOf<ApprovedDispatch>()
    val receipts = mutableListOf<ExecutionReceipt>()
    val bridge = PetActionDispatcher { token ->
        approved += token
        dispatcher.dispatch(token).also(receipts::add)
    }
    val now = Instant.parse("2026-09-24T04:00:00Z")
    val base = RuntimeContextKey("com.chat", 3, 2, "conversation", 4)
    val source = base.copy(requestId = "request-1")

    init { host.attach(PresenceMode.ACTIVE) }

    fun runtime(planner: PetActionPlanner, nextId: () -> String = { "generated" }) = PetRuntime(
        scope, gate, Memory(), bridge, planner, PetActionPolicy(ZoneId.of("Asia/Shanghai")),
        PetClock { now }, PetIdGenerator(nextId), PetRandom { 0.5f },
        granted = setOf(PetPermission.CONFIRMATION_UI))

    private class Memory : PetMemoryRepository {
        private var saved: RuntimeSnapshot? = null
        override suspend fun load(): RuntimeSnapshot? = saved
        override suspend fun commit(batch: SafeCommitBatch): PersistResult {
            saved = batch.snapshot
            return PersistResult.COMMITTED
        }
    }
}
