package com.jev.probe.pet.sound

import org.junit.Assert.*
import org.junit.Test
import com.jev.probe.pet.overlay.FrameScheduler
import com.jev.probe.pet.overlay.ScheduledFrame
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PetSoundPlayerTest {
    private val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true, proactiveAllowed = true)
    private val enabled = PetSoundSettings(interaction = true, proactive = true)
    private fun request(id: String = "click", trigger: PetSoundTrigger = PetSoundTrigger.INTERACTION) =
        PetSoundRequest(id, PetSoundId.GREETING, trigger)

    private class Engine : PetSoundEngine {
        var loaded = true
        var accepts = true
        val volumes = mutableListOf<Float>()
        var stops = 0
        var closes = 0
        var onReady: () -> Unit = {}
        var onPlay: () -> Unit = {}
        override fun ready(sound: PetSoundId): Boolean { onReady(); return loaded }
        override fun play(sound: PetSoundId, volume: Float): Boolean { volumes += volume; onPlay(); return accepts }
        override fun stop() { stops++ }
        override fun close() { closes++ }
    }
    private class Store : PetSoundBudgetStore {
        var value = PetSoundBudget()
        var saves = 0
        var accepts = true
        var onLoad: () -> Unit = {}
        var onSave: () -> Unit = {}
        override fun load(): PetSoundBudget { onLoad(); return value }
        override fun save(value: PetSoundBudget): Boolean {
            onSave()
            if (accepts) { this.value = value; saves++ }
            return accepts
        }
    }
    private class Fixture(val engine: Engine = Engine(), val store: Store = Store()) {
        var time = 100_000L
        var env = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true, proactiveAllowed = true)
        var clockReads = 0
        var dayReads = 0
        val player = PetSoundPlayer(engine, store, { clockReads++; time }, { dayReads++; "2026-10-10" }, { env })
    }

    @Test fun loadingDoesNotQueueSurprisePlayback() {
        val f = Fixture(); f.engine.loaded = false
        assertEquals(PetSoundResult.NOT_READY, f.player.request(request(), enabled))
        f.engine.loaded = true; f.player.onEnvironmentChanged()
        assertTrue(f.engine.volumes.isEmpty()); assertEquals(PetSoundBudget(), f.store.value)
        f.player.close()
    }
    @Test fun reservationPrecedesPlayWithOneTimeSnapshot() {
        val f = Fixture()
        f.engine.onPlay = { assertEquals(100_000L, f.store.value.lastInteractionEpochMs) }
        assertEquals(PetSoundResult.STARTED, f.player.request(request(), enabled))
        assertEquals(listOf(0.2f), f.engine.volumes)
        assertEquals(1, f.clockReads); assertEquals(1, f.dayReads)
    }
    @Test fun duplicateIdsRemainRejectedAfterCooldown() {
        val f = Fixture()
        assertEquals(PetSoundResult.STARTED, f.player.request(request(), enabled))
        f.time += 5000
        assertEquals(PetSoundResult.DUPLICATE, f.player.request(request(), enabled))
        assertEquals(1, f.engine.volumes.size)
    }
    @Test fun rapidClicksCannotOverlap() {
        val f = Fixture()
        assertEquals(PetSoundResult.STARTED, f.player.request(request("a"), enabled))
        assertEquals(PetSoundResult.COOLDOWN, f.player.request(request("b"), enabled))
        assertEquals(1, f.engine.volumes.size)
    }
    @Test fun disabledAndUnsafeNeverLoadOrSaveOrPlay() {
        val f = Fixture(); f.engine.onReady = { fail("disabled resource query") }
        assertEquals(PetSoundResult.DISABLED, f.player.request(request(), PetSoundSettings()))
        f.env = safe.copy(externalMediaActive = true)
        assertEquals(PetSoundResult.SUPPRESSED, f.player.request(request("b"), enabled))
        assertTrue(f.engine.volumes.isEmpty())
    }
    @Test fun saveFailureIsSilent() {
        val f = Fixture(); f.store.accepts = false
        assertEquals(PetSoundResult.FAILED, f.player.request(request(), enabled))
        assertTrue(f.engine.volumes.isEmpty())
    }
    @Test fun saveExceptionIsSilent() {
        val f = Fixture(); f.store.onSave = { error("private failure") }
        assertEquals(PetSoundResult.FAILED, f.player.request(request(), enabled))
        assertTrue(f.engine.volumes.isEmpty())
    }
    @Test fun playFailureKeepsReservation() {
        val f = Fixture(); f.engine.accepts = false
        assertEquals(PetSoundResult.FAILED, f.player.request(request(), enabled))
        assertEquals(100_000L, f.store.value.lastInteractionEpochMs)
        assertEquals(PetSoundResult.COOLDOWN, f.player.request(request("b"), enabled))
    }
    @Test fun closeIsIdempotentAndRejectsRequests() {
        val f = Fixture(); f.player.close(); f.player.close()
        assertEquals(PetSoundResult.CLOSED, f.player.request(request(), enabled))
        assertEquals(1, f.engine.closes)
    }
    @Test fun stopReenteredFromSaveInvalidatesOldRequest() {
        val f = Fixture(); f.store.onSave = { f.player.stop() }
        assertEquals(PetSoundResult.SUPPRESSED, f.player.request(request(), enabled))
        assertTrue(f.engine.volumes.isEmpty())
    }
    @Test fun closeReenteredFromReadyCannotReserveOrPlay() {
        val f = Fixture(); f.engine.onReady = { f.player.close() }
        assertEquals(PetSoundResult.CLOSED, f.player.request(request(), enabled))
        assertEquals(PetSoundBudget(), f.store.value); assertTrue(f.engine.volumes.isEmpty())
    }
    @Test fun nestedRequestCannotRaceReservation() {
        val f = Fixture()
        f.store.onSave = { assertEquals(PetSoundResult.SUPPRESSED, f.player.request(request("nested"), enabled)) }
        assertEquals(PetSoundResult.STARTED, f.player.request(request(), enabled))
        assertEquals(1, f.engine.volumes.size)
    }
    @Test fun ownerEnvironmentChangeDuringSaveInvalidatesOldRequest() {
        val f = Fixture(); f.store.onSave = { f.env = safe.copy(visible = false); f.player.onEnvironmentChanged() }
        assertEquals(PetSoundResult.SUPPRESSED, f.player.request(request(), enabled))
        assertTrue(f.engine.volumes.isEmpty())
    }
    @Test fun unsafeProactiveEnvironmentStopsAndNeverResumes() {
        val f = Fixture()
        assertEquals(PetSoundResult.STARTED, f.player.request(request(trigger = PetSoundTrigger.PROACTIVE), enabled))
        f.env = safe.copy(home = false); f.player.onEnvironmentChanged()
        assertTrue(f.engine.stops > 0)
        f.env = safe; f.player.onEnvironmentChanged()
        assertEquals(1, f.engine.volumes.size)
    }
    private class RecordingPool : PetSoundPool {
        var listener: ((Int, Int) -> Unit)? = null
        var loads = 0
        var plays = 0
        override fun setOnLoadComplete(listener: ((Int, Int) -> Unit)?) { this.listener = listener }
        override fun load(rawRes: Int): Int = ++loads
        override fun play(sample: Int, volume: Float): Int { plays++; return 10 }
        override fun stop(stream: Int) = Unit
        override fun release() = Unit
    }
    private class RealEngineFixture {
        val pool = RecordingPool()
        val store = Store()
        var env = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true, proactiveAllowed = true)
        var epoch = 100_000L
        var day = "2026-10-10"
        var clockReads = 0
        var dayReads = 0
        var latestQuery: () -> Unit = {}
        val engine = AndroidPetSoundEngine(pool, FrameScheduler { _, _ -> ScheduledFrame {} },
            { 0L }, { env }, {})
        val player = PetSoundPlayer(engine, store, { clockReads++; epoch }, { dayReads++; day }, {
            if (store.saves > 0) latestQuery()
            env
        })
        init { (1..3).forEach { pool.listener?.invoke(it, 0) } }
    }
    @Test fun proactiveHomeLostDuringSaveWithoutNotificationCannotReachRealPool() {
        proactiveSceneLostDuringSave { it.copy(home = false) }
    }
    @Test fun proactiveActiveLostDuringSaveWithoutNotificationCannotReachRealPool() {
        proactiveSceneLostDuringSave { it.copy(activeMode = false) }
    }
    private fun proactiveSceneLostDuringSave(change: (PetSoundEnvironment) -> PetSoundEnvironment) {
        val f = RealEngineFixture()
        f.store.onSave = { f.env = change(f.env) }
        try {
            assertEquals(PetSoundResult.SUPPRESSED,
                f.player.request(request(trigger = PetSoundTrigger.PROACTIVE), enabled))
            assertEquals(0, f.pool.plays)
            assertEquals(PetSoundBudget("2026-10-10", 1, 100_000L, 0L), f.store.value)
            f.env = safe
            assertEquals(PetSoundResult.COOLDOWN,
                f.player.request(request("retry", PetSoundTrigger.PROACTIVE), enabled))
            assertEquals(0, f.pool.plays)
        } finally { f.player.close() }
    }
    @Test fun latestEnvironmentStopCannotReachRealPoolAndKeepsReservation() {
        latestEnvironmentInvalidation(closing = false)
    }
    @Test fun latestEnvironmentCloseCannotReachRealPoolAndKeepsReservation() {
        latestEnvironmentInvalidation(closing = true)
    }
    private fun latestEnvironmentInvalidation(closing: Boolean) {
        val f = RealEngineFixture()
        f.latestQuery = { if (closing) f.player.close() else f.player.stop() }
        try {
            assertEquals(if (closing) PetSoundResult.CLOSED else PetSoundResult.SUPPRESSED,
                f.player.request(request(trigger = PetSoundTrigger.PROACTIVE), enabled))
            assertEquals(0, f.pool.plays)
            assertEquals(PetSoundBudget("2026-10-10", 1, 100_000L, 0L), f.store.value)
        } finally { f.player.close() }
    }
    @Test fun latestEnvironmentRecheckUsesOriginalBudgetEpochAndDayWithRealEngine() {
        val f = RealEngineFixture()
        var latestReads = 0
        f.store.value = PetSoundBudget("2026-10-10", 2, 1L, 0L)
        f.epoch = 1_800_001L
        f.store.onSave = { f.epoch = 1L; f.day = "2026-10-09" }
        f.latestQuery = { latestReads++ }
        try {
            assertEquals(PetSoundResult.STARTED,
                f.player.request(request(trigger = PetSoundTrigger.PROACTIVE), enabled))
            assertEquals(1, latestReads)
            assertEquals(1, f.clockReads); assertEquals(1, f.dayReads)
            assertEquals(1, f.pool.plays)
            assertEquals(PetSoundBudget("2026-10-10", 3, 1_800_001L, 0L), f.store.value)
        } finally { f.player.close() }
    }
    @Test fun concurrentRequestsShareDurableBudget() {
        val f = Fixture(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        f.store.onSave = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        var first: PetSoundResult? = null; var second: PetSoundResult? = null
        val a = thread { first = f.player.request(request("a"), enabled) }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val b = thread { second = f.player.request(request("b"), enabled) }
            release.countDown(); a.join(5000); b.join(5000)
            assertEquals(PetSoundResult.STARTED, first); assertEquals(PetSoundResult.COOLDOWN, second)
            assertEquals(1, f.engine.volumes.size)
        } finally { release.countDown(); a.join(5000) }
    }
}
