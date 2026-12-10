package com.jev.probe.settings

import com.jev.probe.pet.sound.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import android.content.SharedPreferences

class PetSoundSessionTest {
    private val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
    private fun request(id: String) = PetSoundRequest(id, PetSoundId.GREETING, PetSoundTrigger.PREVIEW)
    private class Engine(val environment: () -> PetSoundEnvironment) : PetSoundEngine {
        var audible = false
        var plays = 0
        var closes = 0
        var onReady: () -> Unit = {}
        var beforeStop: () -> Unit = {}
        override fun ready(sound: PetSoundId): Boolean { onReady(); return environment().visible }
        override fun play(sound: PetSoundId, volume: Float): Boolean { audible = true; plays++; return true }
        override fun stop() { beforeStop(); synchronized(this) { audible = false } }
        override fun close() { audible = false; closes++ }
    }
    private class Monitor : PetSoundAudioMonitor {
        var externalMedia = false
        var closes = 0
        override fun snapshot(host: PetSoundEnvironment) = host.copy(externalMediaActive = host.externalMediaActive || externalMedia)
        override fun close() { closes++ }
    }
    private inner class Fixture {
        val prefs = MapSharedPreferences()
        val settings = AppSettings(prefs)
        val engines = mutableListOf<Engine>()
        val monitors = mutableListOf<Monitor>()
        val callbacks = mutableListOf<() -> Unit>()
        var now = 100_000L
        var onCreate: () -> Unit = {}
        val session = PetSoundSession(settings, { environment, changed ->
            val engine = Engine(environment); val monitor = Monitor()
            engines += engine; monitors += monitor; callbacks += changed
            changed() // Real factories may synchronously notify before publication.
            onCreate()
            PetSoundResources(engine, monitor)
        }, { now }, { "2026-10-10" })
    }

    @Test fun currentOwnerExclusivelyRequestsAndOldOwnerCannotStopUpdateOrReleaseIt() {
        val f = Fixture()
        val service = f.session.acquire(safe)
        assertEquals(PetSoundResult.STARTED, f.session.request(service, request("service")))
        val preview = f.session.acquire(safe)
        assertFalse(f.engines.single().audible)
        f.now += 5_000
        assertEquals(PetSoundResult.STARTED, f.session.request(preview, request("preview")))
        assertEquals(PetSoundResult.CLOSED, f.session.request(service, request("stale")))
        assertFalse(f.session.updateEnvironment(service, safe.copy(visible = false)))
        assertFalse(f.session.stop(service)); assertFalse(f.session.release(service))
        assertTrue(f.engines.single().audible)
        assertTrue(f.session.updateEnvironment(preview, safe.copy(visible = false)))
        assertFalse(f.engines.single().audible)
        assertTrue(f.session.release(preview))
        assertEquals(1, f.engines.single().closes); assertEquals(1, f.monitors.single().closes)
        assertEquals(PetSoundResult.CLOSED, f.session.request(preview, request("closed")))
    }

    @Test fun previewUsesVisibleActivityHostAndSystemSafetyIsSharedAcrossOwners() {
        val f = Fixture()
        val service = f.session.acquire(safe.copy(visible = false))
        assertEquals(PetSoundResult.SUPPRESSED, f.session.request(service, request("hidden-service")))
        val activity = f.session.acquire(safe)
        assertEquals(PetSoundResult.STARTED, f.session.request(activity, request("visible-activity")))
        f.monitors.single().externalMedia = true
        f.callbacks.single()()
        assertFalse(f.engines.single().audible)
        f.now += 5_000
        assertEquals(PetSoundResult.SUPPRESSED, f.session.request(activity, request("music")))
        f.session.release(activity)
    }

    @Test fun lastReleaseReacquiresFreshResourcesWithoutQueueOrBudgetResetAndIgnoresOldCallback() {
        val f = Fixture()
        val first = f.session.acquire(safe)
        assertEquals(PetSoundResult.STARTED, f.session.request(first, request("first")))
        f.session.release(first)
        val second = f.session.acquire(safe)
        assertEquals(2, f.engines.size)
        assertFalse(f.engines.last().audible)
        assertEquals(PetSoundResult.COOLDOWN, f.session.request(second, request("new")))
        f.now += 5_000
        assertEquals(PetSoundResult.STARTED, f.session.request(second, request("after-cooldown")))
        f.callbacks.first()()
        assertTrue(f.engines.last().audible)
        assertEquals(1, f.engines.last().plays)
        f.session.release(second)
    }

    @Test fun synchronousOwnerSwitchDuringAdmissionInvalidatesOuterRequest() {
        val f = Fixture()
        val old = f.session.acquire(safe)
        assertEquals("one application sound resource", 1, f.engines.size)
        var replacement: PetSoundSession.OwnerToken? = null
        f.engines.single().onReady = {
            f.engines.single().onReady = {}
            replacement = f.session.acquire(safe)
        }
        assertEquals(PetSoundResult.SUPPRESSED, f.session.request(old, request("outer")))
        assertEquals(0, f.engines.single().plays)
        assertEquals(PetSoundResult.STARTED, f.session.request(checkNotNull(replacement), request("replacement")))
        f.session.release(checkNotNull(replacement))
    }

    @Test fun ownerSwitchWhileReadingSettingsCannotAdmitRequestForStaleToken() {
        val backing = MapSharedPreferences()
        var onRead: () -> Unit = {}
        val prefs = object : SharedPreferences by backing {
            override fun getAll(): MutableMap<String, *> { onRead(); return backing.all }
        }
        val engines = mutableListOf<Engine>()
        val session = PetSoundSession(AppSettings(prefs), { env, _ ->
            val engine = Engine(env); engines += engine
            PetSoundResources(engine, Monitor())
        }, { 100_000 }, { "2026-10-10" })
        val old = session.acquire(safe)
        var replacement: PetSoundSession.OwnerToken? = null
        onRead = { onRead = {}; replacement = session.acquire(safe) }
        assertEquals(PetSoundResult.CLOSED, session.request(old, request("stale-read")))
        assertEquals(0, engines.single().plays)
        assertEquals(PetSoundResult.STARTED, session.request(checkNotNull(replacement), request("current")))
        session.release(checkNotNull(replacement))
    }

    @Test fun constructorReleaseAndReacquireRetiresOldResourcesWithoutOverwritingNewOwner() {
        val f = Fixture()
        var inner: PetSoundSession.OwnerToken? = null
        f.onCreate = {
            f.onCreate = {}
            val interim = f.session.acquire(safe)
            assertEquals(PetSoundResult.NOT_READY, f.session.request(interim, request("constructing")))
            assertTrue(f.session.release(interim))
            inner = f.session.acquire(safe)
        }
        val outer = f.session.acquire(safe)
        assertEquals(PetSoundResult.CLOSED, f.session.request(outer, request("outer")))
        assertEquals(2, f.engines.size)
        assertEquals(1, f.engines.first().closes); assertEquals(1, f.monitors.first().closes)
        assertEquals(PetSoundResult.STARTED, f.session.request(checkNotNull(inner), request("inner")))
        f.session.release(checkNotNull(inner))
    }

    @Test fun ownerSwitchDuringDurableCommitRetainsReservationWithoutPlayingForOldOwner() {
        val f = Fixture()
        val old = f.session.acquire(safe)
        var replacement: PetSoundSession.OwnerToken? = null
        f.prefs.onCommitPublished = {
            f.prefs.onCommitPublished = null
            replacement = f.session.acquire(safe)
        }
        assertEquals(PetSoundResult.SUPPRESSED, f.session.request(old, request("old-reservation")))
        assertEquals(0, f.engines.single().plays)
        assertEquals(PetSoundResult.COOLDOWN,
            f.session.request(checkNotNull(replacement), request("current-reservation")))
        f.now += 5_000
        assertEquals(PetSoundResult.STARTED, f.session.request(checkNotNull(replacement), request("current-later")))
        f.session.release(checkNotNull(replacement))
    }

    @Test fun engineEnvironmentQueryNeverWaitsOnSessionLockDuringOwnerSwitch() {
        val f = Fixture()
        val old = f.session.acquire(safe)
        assertEquals("one application sound resource", 1, f.engines.size)
        val engineLocked = CountDownLatch(1)
        val queryEnvironment = CountDownLatch(1)
        val queryDone = CountDownLatch(1)
        val switchDone = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        val engine = f.engines.single()
        engine.beforeStop = { stopEntered.countDown() }
        val monitorThread = thread(isDaemon = true) {
            synchronized(engine) {
                engineLocked.countDown()
                if (queryEnvironment.await(3, TimeUnit.SECONDS)) {
                    engine.environment(); queryDone.countDown()
                }
            }
        }
        assertTrue(engineLocked.await(3, TimeUnit.SECONDS))
        val switchThread = thread(isDaemon = true) {
            f.session.acquire(safe.copy(visible = false)); switchDone.countDown()
        }
        try {
            assertTrue(stopEntered.await(3, TimeUnit.SECONDS))
            queryEnvironment.countDown()
            assertTrue("engine -> session lock deadlock", queryDone.await(3, TimeUnit.SECONDS))
            assertTrue(switchDone.await(3, TimeUnit.SECONDS))
            assertEquals(PetSoundResult.CLOSED, f.session.request(old, request("old")))
        } finally { queryEnvironment.countDown(); monitorThread.join(3000); switchThread.join(3000) }
    }
}
