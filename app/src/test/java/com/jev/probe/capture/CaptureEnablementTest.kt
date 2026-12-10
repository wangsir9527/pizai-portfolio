package com.jev.probe.capture

import com.jev.probe.pet.memory.CaptureRecovery
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.CaptureEnabledWriteResult
import com.jev.probe.settings.MapSharedPreferences
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureEnablementTest {
    @Test
    fun preference_io_does_not_move_runtime_or_keepalive_off_the_main_caller() = runBlocking {
        val main = Executors.newSingleThreadExecutor { Thread(it, "capture-main") }
            .asCoroutineDispatcher()
        val io = Executors.newSingleThreadExecutor { Thread(it, "capture-io") }
            .asCoroutineDispatcher()
        val processScope = CoroutineScope(SupervisorJob() + main)
        val events = mutableListOf<String>()
        try {
            withContext(main) {
                var enabled = false
                val fence = CaptureRuntimeFence(
                    stopAndJoin = { _: Session ->
                        events += "stop:${currentThreadName()}"
                    },
                    processScope = processScope
                )
                val registration = fence.registerService(Any(), enabled = { enabled }) {
                    events += "start:${currentThreadName()}"
                    Session(1)
                }
                fence.completeStartupAndStart(registration)
                val controller = CaptureEnablement(
                    persistEnabled = { value ->
                        events += "persist:$value:${currentThreadName()}"
                        enabled = value
                        CaptureEnabledWriteResult.Saved
                    },
                    captureFence = fence,
                    stopKeepAlive = {
                        events += "keepalive:${currentThreadName()}"
                    },
                    ioDispatcher = io
                )

                assertEquals(CaptureEnablementResult.Applied(true, true), controller.setEnabled(true))
                assertEquals(CaptureEnablementResult.Applied(false, false), controller.setEnabled(false))
            }

            assertEquals(
                listOf(
                    "persist:true:capture-io",
                    "start:capture-main",
                    "persist:false:capture-io",
                    "stop:capture-main",
                    "keepalive:capture-main"
                ),
                events
            )
        } finally {
            processScope.cancel()
            main.close()
            io.close()
        }
    }

    @Test
    fun disabled_service_starts_fresh_without_reconnect_after_the_user_enables_it() = runTest {
        val h = harness(initiallyEnabled = false)
        h.registerService(h.owner, enabled = { h.enabled }) { Session(1) }

        assertNull(h.completeStartupAndStart())
        assertEquals(CaptureEnablementResult.Applied(enabled = true, runtimeActive = true),
            h.controller.setEnabled(true))

        assertEquals(1, h.fence.current?.id)
        assertEquals(listOf(true), h.writes)
    }

    @Test
    fun enabling_before_service_startup_finishes_cannot_bypass_the_startup_gate() = runTest {
        val starts = AtomicInteger()
        val h = harness(initiallyEnabled = false)
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(starts.incrementAndGet())
        }

        assertEquals(CaptureEnablementResult.Applied(enabled = true, runtimeActive = false),
            h.controller.setEnabled(true))
        assertEquals(0, starts.get())

        assertEquals(1, h.completeStartupAndStart()?.id)
        assertEquals(1, starts.get())
    }

    @Test
    fun enabling_without_a_connected_service_saves_intent_without_claiming_runtime_active() =
        runTest {
            val h = harness(initiallyEnabled = false)

            assertEquals(
                CaptureEnablementResult.Applied(enabled = true, runtimeActive = false),
                h.controller.setEnabled(true)
            )

            assertTrue(h.enabled)
            assertNull(h.fence.current)
        }

    @Test
    fun a_reconnected_service_must_complete_its_own_startup_before_enable_can_start_it() = runTest {
        val starts = AtomicInteger()
        val h = harness(initiallyEnabled = true)
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(starts.incrementAndGet())
        }
        h.completeStartupAndStart()
        h.controller.setEnabled(false)
        h.fence.unregisterService(h.owner)
        val replacement = Any()
        h.registerService(replacement, enabled = { h.enabled }) {
            Session(starts.incrementAndGet())
        }

        assertEquals(CaptureEnablementResult.Applied(true, false), h.controller.setEnabled(true))
        assertEquals(1, starts.get())

        assertEquals(2, h.completeStartupAndStart()?.id)
    }

    @Test
    fun disabling_persists_first_then_joins_the_session_and_stops_keepalive() = runTest {
        val h = harness(initiallyEnabled = true)
        h.registerService(h.owner, enabled = { h.enabled }) { Session(1) }
        h.completeStartupAndStart()

        assertEquals(CaptureEnablementResult.Applied(enabled = false, runtimeActive = false),
            h.controller.setEnabled(false))

        assertFalse(h.enabled)
        assertEquals(listOf(false), h.writes)
        assertEquals(listOf(1), h.stopped)
        assertEquals(1, h.keepAliveStops)
        assertNull(h.fence.current)
    }

    @Test
    fun repeated_disable_and_reenable_are_idempotent_and_do_not_create_a_wipe_block() = runTest {
        val nextId = AtomicInteger()
        val h = harness(initiallyEnabled = true)
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(nextId.incrementAndGet())
        }
        h.completeStartupAndStart()

        assertTrue(h.controller.setEnabled(false) is CaptureEnablementResult.Applied)
        assertTrue(h.controller.setEnabled(false) is CaptureEnablementResult.Applied)
        assertEquals(CaptureEnablementResult.Applied(enabled = true, runtimeActive = true),
            h.controller.setEnabled(true))
        assertEquals(CaptureEnablementResult.Applied(enabled = true, runtimeActive = true),
            h.controller.setEnabled(true))

        assertEquals(2, nextId.get())
        assertEquals(listOf(1), h.stopped)
        assertEquals(2, h.keepAliveStops)
        assertEquals(2, h.fence.current?.id)
    }

    @Test
    fun disable_waits_for_an_in_progress_start_then_joins_the_created_session() = runTest {
        val factoryEntered = CompletableDeferred<Unit>()
        val releaseFactory = CompletableDeferred<Unit>()
        val h = harness(initiallyEnabled = false)
        h.registerService(h.owner, enabled = { h.enabled }) {
            factoryEntered.complete(Unit)
            releaseFactory.await()
            Session(1)
        }
        h.completeStartupAndStart()

        val enabling = async { h.controller.setEnabled(true) }
        factoryEntered.await()
        val disabling = async { h.controller.setEnabled(false) }
        yield()
        assertFalse(disabling.isCompleted)

        releaseFactory.complete(Unit)

        assertEquals(CaptureEnablementResult.Applied(true, true), enabling.await())
        assertEquals(CaptureEnablementResult.Applied(false, false), disabling.await())
        assertEquals(listOf(1), h.stopped)
        assertNull(h.fence.current)
    }

    @Test
    fun disable_retries_a_failed_stop_of_a_session_created_by_service_startup_without_wipe_block() =
        runTest {
            val factoryEntered = CompletableDeferred<Unit>()
            val releaseFactory = CompletableDeferred<Unit>()
            var stopAttempts = 0
            val nextId = AtomicInteger()
            val h = harness(initiallyEnabled = true, stop = { session, stopped ->
                stopAttempts++
                if (stopAttempts == 1) error("transient stop failure")
                stopped += session.id
            })
            h.registerService(h.owner, enabled = { h.enabled }) {
                factoryEntered.complete(Unit)
                releaseFactory.await()
                Session(nextId.incrementAndGet())
            }

            val serviceStartup = async(SupervisorJob()) { h.completeStartupAndStart() }
            factoryEntered.await()
            val disabling = async { h.controller.setEnabled(false) }
            yield()
            releaseFactory.complete(Unit)

            assertTrue(runCatching { serviceStartup.await() }.isFailure)
            assertEquals(CaptureEnablementResult.Applied(false, false), disabling.await())
            assertEquals(2, stopAttempts)
            assertEquals(listOf(1), h.stopped)
            assertEquals(CaptureEnablementResult.Applied(true, true), h.controller.setEnabled(true))
            assertEquals(2, h.fence.current?.id)
        }

    @Test
    fun blocked_preference_write_does_not_start_or_stop_any_runtime() = runTest {
        val starts = AtomicInteger()
        val h = harness(
            initiallyEnabled = false,
            writeResult = CaptureEnabledWriteResult.Blocked
        )
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(starts.incrementAndGet())
        }
        h.completeStartupAndStart()

        assertEquals(CaptureEnablementResult.Blocked, h.controller.setEnabled(true))

        assertFalse(h.enabled)
        assertEquals(0, starts.get())
        assertEquals(0, h.keepAliveStops)
    }

    @Test
    fun failed_preference_write_is_not_reported_as_a_saved_enable_intent() = runTest {
        val h = harness(
            initiallyEnabled = false,
            writeResult = CaptureEnabledWriteResult.Failed
        )

        assertEquals(CaptureEnablementResult.SaveFailed, h.controller.setEnabled(true))

        assertFalse(h.enabled)
        assertNull(h.fence.current)
        assertEquals(0, h.keepAliveStops)
    }

    @Test
    fun failed_enable_commit_that_publishes_in_memory_cannot_start_capture() = runTest {
        val prefs = MapSharedPreferences(commitResult = false).apply { seed("enabled", false) }
        val settings = AppSettings(prefs)
        val starts = AtomicInteger()
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        val registration = fence.registerService(Any(), enabled = { settings.enabled }) {
            Session(starts.incrementAndGet())
        }
        fence.completeStartupAndStart(registration)
        val controller = CaptureEnablement(
            persistEnabled = settings::writeCaptureEnabled,
            captureFence = fence,
            stopKeepAlive = { error("failed enable must not touch keepalive") },
            ioDispatcher = Dispatchers.Unconfined
        )

        assertEquals(CaptureEnablementResult.SaveFailed, controller.setEnabled(true))

        assertEquals(false, prefs.all["enabled"])
        assertFalse(settings.enabled)
        assertEquals(0, starts.get())
        assertNull(fence.current)
    }

    @Test
    fun failed_disable_commit_keeps_capture_effectively_enabled_and_running() = runTest {
        val prefs = MapSharedPreferences().apply { seed("enabled", true) }
        val settings = AppSettings(prefs)
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        val registration = fence.registerService(Any(), enabled = { settings.enabled }) {
            Session(1)
        }
        fence.completeStartupAndStart(registration)
        prefs.commitResult = false
        val controller = CaptureEnablement(
            persistEnabled = settings::writeCaptureEnabled,
            captureFence = fence,
            stopKeepAlive = { error("failed disable must not touch keepalive") },
            ioDispatcher = Dispatchers.Unconfined
        )

        assertEquals(CaptureEnablementResult.SaveFailed, controller.setEnabled(false))

        assertEquals(true, prefs.all["enabled"])
        assertTrue(settings.enabled)
        assertEquals(1, fence.current?.id)
    }

    @Test
    fun throwing_preference_writer_returns_save_failed_without_touching_runtime() = runTest {
        var starts = 0
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        val registration = fence.registerService(Any(), enabled = { true }) { Session(++starts) }
        fence.completeStartupAndStart(registration)
        val controller = CaptureEnablement(
            persistEnabled = { throw IllegalStateException("prefs unavailable") },
            captureFence = fence,
            stopKeepAlive = { error("must not stop keepalive") },
            ioDispatcher = Dispatchers.Unconfined
        )

        assertEquals(CaptureEnablementResult.SaveFailed, controller.setEnabled(false))

        assertEquals(1, starts)
        assertEquals(1, fence.current?.id)
    }

    @Test
    fun wipe_or_cleared_fence_never_starts_even_when_enable_intent_is_saved() = runTest {
        val starts = AtomicInteger()
        val h = harness(initiallyEnabled = false)
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(starts.incrementAndGet())
        }
        h.fence.keepBlocked(modelCleared = true)

        assertEquals(CaptureEnablementResult.Applied(true, false), h.controller.setEnabled(true))

        assertEquals(0, starts.get())
        assertNull(h.fence.current)
    }

    @Test
    fun enable_requested_during_a_knowledge_wipe_restarts_after_the_wipe_completes() = runTest {
        val nextId = AtomicInteger()
        val h = harness(initiallyEnabled = false)
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(nextId.incrementAndGet())
        }
        h.completeStartupAndStart()
        assertFalse(h.fence.stopForWipe())

        assertEquals(CaptureEnablementResult.Applied(true, false), h.controller.setEnabled(true))
        assertEquals(CaptureRecovery.RESTARTED, h.fence.completeKnowledgeWipe())

        assertEquals(1, h.fence.current?.id)
    }

    @Test
    fun cancellation_after_disable_begins_still_persists_joins_and_stops_keepalive() = runTest {
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val h = harness(initiallyEnabled = true, stop = { session, stopped ->
            stopEntered.complete(Unit)
            releaseStop.await()
            stopped.add(session.id)
        })
        h.registerService(h.owner, enabled = { h.enabled }) { Session(1) }
        h.completeStartupAndStart()
        val command = launch { h.controller.setEnabled(false) }
        stopEntered.await()

        command.cancel()
        releaseStop.complete(Unit)
        command.join()

        assertFalse(h.enabled)
        assertEquals(listOf(1), h.stopped)
        assertEquals(1, h.keepAliveStops)
        assertNull(h.fence.current)
    }

    @Test
    fun a_failed_disable_join_is_retried_before_reenable_without_becoming_a_wipe_block() = runTest {
        var stopAttempts = 0
        val nextId = AtomicInteger()
        val h = harness(initiallyEnabled = true, stop = { session, stopped ->
            stopAttempts++
            if (stopAttempts == 1) error("transient stop failure")
            stopped += session.id
        })
        h.registerService(h.owner, enabled = { h.enabled }) {
            Session(nextId.incrementAndGet())
        }
        h.completeStartupAndStart()

        assertEquals(CaptureEnablementResult.RuntimeFailed(false), h.controller.setEnabled(false))
        assertEquals(CaptureEnablementResult.Applied(true, true), h.controller.setEnabled(true))

        assertEquals(2, stopAttempts)
        assertEquals(listOf(1), h.stopped)
        assertEquals(2, h.fence.current?.id)
    }

    private fun TestScope.harness(
        initiallyEnabled: Boolean,
        writeResult: CaptureEnabledWriteResult = CaptureEnabledWriteResult.Saved,
        stop: (suspend (Session, MutableList<Int>) -> Unit)? = null
    ): Harness {
        lateinit var harness: Harness
        val stopped = mutableListOf<Int>()
        val fence = CaptureRuntimeFence<Session>(
            stopAndJoin = { session: Session ->
                if (stop == null) stopped += session.id else stop(session, stopped)
            },
            processScope = CoroutineScope(
                backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job])
            )
        )
        harness = Harness(initiallyEnabled, fence, stopped)
        harness.controller = CaptureEnablement(
            persistEnabled = { value ->
                harness.writes += value
                if (writeResult == CaptureEnabledWriteResult.Saved) harness.enabled = value
                writeResult
            },
            captureFence = fence,
            stopKeepAlive = { harness.keepAliveStops++ },
            ioDispatcher = Dispatchers.Unconfined
        )
        return harness
    }

    private class Harness(
        var enabled: Boolean,
        val fence: CaptureRuntimeFence<Session>,
        val stopped: MutableList<Int>
    ) {
        val owner = Any()
        val writes = mutableListOf<Boolean>()
        var keepAliveStops = 0
        lateinit var controller: CaptureEnablement<Session>
        private lateinit var registration: CaptureRegistration

        suspend fun registerService(
            identity: Any,
            enabled: () -> Boolean,
            startFresh: suspend () -> Session
        ) {
            registration = fence.registerService(identity, enabled, startFresh = startFresh)
        }

        suspend fun completeStartupAndStart(): Session? =
            fence.completeStartupAndStart(registration)
    }

    private class Session(val id: Int)

    private fun currentThreadName(): String = Thread.currentThread().name.substringBefore(" @")
}
