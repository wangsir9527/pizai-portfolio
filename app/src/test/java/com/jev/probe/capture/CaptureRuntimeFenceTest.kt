package com.jev.probe.capture

import com.jev.probe.pet.memory.CaptureRecovery
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureRuntimeFenceTest {
    private val registrations = IdentityHashMap<CaptureRuntimeFence<Session>, CaptureRegistration>()

    @Test
    fun old_startup_completion_cannot_ready_or_start_a_replacement_registration() = runTest {
        val starts = AtomicInteger()
        val fence = fence { session -> session.stopped.complete(Unit) }
        val oldRegistration = fence.register(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        val replacementRegistration = fence.register(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }

        assertNull(fence.completeStartupAndStart(oldRegistration))
        assertEquals(0, starts.get())
        assertNull(fence.startEnabledIfReady())
        assertEquals(1, fence.completeStartupAndStart(replacementRegistration)?.id)
    }

    @Test
    fun cancelled_startup_completion_cannot_ready_or_start_its_registration() = runTest {
        val starts = AtomicInteger()
        val fence = fence { session -> session.stopped.complete(Unit) }
        val registration = fence.register(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        val completionEntered = CompletableDeferred<Unit>()
        val releaseCompletion = CompletableDeferred<Unit>()
        val completion = async {
            withContext(NonCancellable) {
                completionEntered.complete(Unit)
                releaseCompletion.await()
            }
            fence.completeStartupAndStart(registration)
        }
        completionEntered.await()

        completion.cancel()
        releaseCompletion.complete(Unit)
        completion.join()

        assertEquals(0, starts.get())
        assertNull(fence.current)
        assertNull(fence.startEnabledIfReady())
    }

    @Test
    fun cancelled_start_cleans_up_a_non_cancellable_factory_result_before_installing_it() = runTest {
        val factoryEntered = CompletableDeferred<Unit>()
        val releaseFactory = CompletableDeferred<Unit>()
        val installed = AtomicInteger()
        val created = Session(1)
        val fence = fence { session ->
            session.stopCalls++
            session.stopped.complete(Unit)
        }
        fence.register(
            identity = Any(),
            enabled = { true },
            afterInstalled = { installed.incrementAndGet() }
        ) {
            withContext(NonCancellable) {
                factoryEntered.complete(Unit)
                releaseFactory.await()
            }
            created
        }
        val cancellation = CancellationException("cancel delayed factory")
        val starting = async { fence.completeStartupAndStart() }
        factoryEntered.await()

        starting.cancel(cancellation)
        releaseFactory.complete(Unit)
        val thrown = runCatching { starting.await() }.exceptionOrNull()

        assertTrue(generateSequence(thrown) { it.cause }.any { it === cancellation })
        assertEquals(1, created.stopCalls)
        assertTrue(created.stopped.isCompleted)
        assertEquals(0, installed.get())
        assertNull(fence.current)
    }

    @Test
    fun factory_failure_allows_the_same_registration_to_retry() = runTest {
        val attempts = AtomicInteger()
        val installed = mutableListOf<Int>()
        val fence = fence { session -> session.stopped.complete(Unit) }
        fence.register(
            identity = Any(),
            enabled = { true },
            afterInstalled = { installed += it.id }
        ) {
            val attempt = attempts.incrementAndGet()
            if (attempt == 1) error("factory failed")
            Session(attempt)
        }

        val first = runCatching { fence.completeStartupAndStart() }.exceptionOrNull()
        val second = fence.completeStartupAndStart()

        assertTrue(first is IllegalStateException)
        assertEquals(2, second?.id)
        assertSame(second, fence.current)
        assertEquals(listOf(2), installed)
    }

    @Test
    fun after_installed_failure_stops_and_clears_before_the_same_registration_retries() = runTest {
        val attempts = AtomicInteger()
        val installedAttempts = AtomicInteger()
        val created = mutableListOf<Session>()
        val fence = fence { session ->
            session.stopCalls++
            session.stopped.complete(Unit)
        }
        fence.register(
            identity = Any(),
            enabled = { true },
            afterInstalled = {
                if (installedAttempts.incrementAndGet() == 1) error("install callback failed")
            }
        ) {
            Session(attempts.incrementAndGet()).also(created::add)
        }

        val first = runCatching { fence.completeStartupAndStart() }.exceptionOrNull()
        assertTrue(first is IllegalStateException)
        assertNull(fence.current)
        assertEquals(1, created.single().stopCalls)
        assertTrue(created.single().stopped.isCompleted)

        val second = fence.completeStartupAndStart()

        assertEquals(2, second?.id)
        assertSame(second, fence.current)
        assertEquals(2, attempts.get())
        assertEquals(2, installedAttempts.get())
    }

    @Test
    fun same_registration_readiness_completed_during_knowledge_wipe_restarts_fresh_after_unblock() =
        runTest {
            val starts = AtomicInteger()
            val fence = fence { session -> session.stopped.complete(Unit) }
            val registration = fence.register(Any(), enabled = { true }) {
                Session(starts.incrementAndGet())
            }

            assertFalse(fence.stopForWipe())
            assertNull(fence.completeStartupAndStart(registration))
            assertEquals(0, starts.get())

            assertEquals(CaptureRecovery.RESTARTED, fence.completeKnowledgeWipe())
            assertEquals(1, fence.current?.id)
        }

    @Test
    fun wipe_waits_for_old_writer_and_blocked_start_cannot_install_a_session() = runTest {
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val factoryCalls = AtomicInteger()
        val fence = fence { session ->
            session.stopCalls++
            stopEntered.complete(Unit)
            releaseStop.await()
            session.stopped.complete(Unit)
        }
        val owner = Any()
        fence.register(owner, enabled = { true }) {
            Session(factoryCalls.incrementAndGet())
        }
        val old = fence.completeStartupAndStart()

        val stopping = async { fence.stopForWipe() }
        stopEntered.await()
        val blockedStart = async { fence.completeStartupAndStart() }
        yield()

        assertFalse(stopping.isCompleted)
        assertNull(blockedStart.await())
        assertNull(fence.current)
        assertEquals(1, factoryCalls.get())
        releaseStop.complete(Unit)
        assertTrue(stopping.await())
        assertEquals(1, old?.stopCalls)
    }

    @Test
    fun start_already_waiting_on_serial_lock_cannot_return_current_after_wipe_blocks() = runTest {
        val factoryEntered = CompletableDeferred<Unit>()
        val releaseFactory = CompletableDeferred<Unit>()
        val installedEntered = CompletableDeferred<Unit>()
        val releaseInstalled = CountDownLatch(1)
        val fence = fence { session -> session.stopped.complete(Unit) }
        fence.register(
            identity = Any(),
            enabled = { true },
            afterInstalled = {
                installedEntered.complete(Unit)
                releaseInstalled.await()
            }
        ) {
            factoryEntered.complete(Unit)
            releaseFactory.await()
            Session(1)
        }
        val firstStart = async(Dispatchers.Default) { fence.completeStartupAndStart() }
        factoryEntered.await()
        val waitingStart = async(start = CoroutineStart.UNDISPATCHED) {
            fence.completeStartupAndStart()
        }
        releaseFactory.complete(Unit)
        installedEntered.await()
        val wipe = async(start = CoroutineStart.UNDISPATCHED) { fence.stopForWipe() }

        releaseInstalled.countDown()

        assertEquals(1, firstStart.await()?.id)
        assertNull(waitingStart.await())
        assertTrue(wipe.await())
    }

    @Test
    fun cancellation_during_stop_awaits_the_same_join_then_abort_restarts_fresh_and_rethrows_same_instance() =
        runTest {
            val stopEntered = CompletableDeferred<Unit>()
            val releaseStop = CompletableDeferred<Unit>()
            val factoryCalls = AtomicInteger()
            val fence = fence { session ->
                session.stopCalls++
                stopEntered.complete(Unit)
                releaseStop.await()
                session.stopped.complete(Unit)
            }
            val owner = Any()
            fence.register(owner, enabled = { true }) {
                Session(factoryCalls.incrementAndGet())
            }
            val old = fence.completeStartupAndStart()
            val cancellation = CancellationException("caller cancelled")
            val stopping = async { fence.stopForWipe() }
            stopEntered.await()

            stopping.cancel(cancellation)
            yield()
            assertFalse(old!!.stopped.isCompleted)
            releaseStop.complete(Unit)
            val thrown = runCatching { stopping.await() }.exceptionOrNull()

            assertTrue(generateSequence(thrown) { it.cause }.any { it === cancellation })
            assertEquals(1, old.stopCalls)
            assertEquals(CaptureRecovery.RESTARTED, fence.abortBeforePending())
            assertEquals(2, factoryCalls.get())
            assertTrue(fence.current !== old)
        }

    @Test
    fun factory_finishing_after_owner_replacement_is_stopped_and_never_installed() = runTest {
        val factoryEntered = CompletableDeferred<Unit>()
        val releaseFactory = CompletableDeferred<Unit>()
        val stopped = mutableListOf<Int>()
        val installed = mutableListOf<Int>()
        val fence = fence { session ->
            session.stopCalls++
            stopped += session.id
            session.stopped.complete(Unit)
        }
        val oldOwner = Any()
        val newOwner = Any()
        fence.register(oldOwner, enabled = { true }, afterInstalled = { installed += it.id }) {
            factoryEntered.complete(Unit)
            releaseFactory.await()
            Session(1)
        }
        val oldStart = async { fence.completeStartupAndStart() }
        factoryEntered.await()

        val replace = async {
            fence.register(newOwner, enabled = { true }, afterInstalled = { installed += it.id }) {
                Session(2)
            }
        }
        releaseFactory.complete(Unit)
        replace.await()

        assertNull(oldStart.await())
        assertEquals(listOf(1), stopped)
        assertEquals(2, fence.completeStartupAndStart()?.id)
        assertEquals(listOf(2), installed)
    }

    @Test
    fun failed_stop_of_stale_factory_blocks_the_replacement_owner() = runTest {
        val factoryEntered = CompletableDeferred<Unit>()
        val releaseFactory = CompletableDeferred<Unit>()
        val fence = fence { error("stale writer stop failed") }
        val oldOwner = Any()
        fence.register(oldOwner, enabled = { true }) {
            factoryEntered.complete(Unit)
            releaseFactory.await()
            Session(1)
        }
        val oldStart = async(SupervisorJob()) { fence.completeStartupAndStart() }
        factoryEntered.await()

        val replace = async(SupervisorJob()) {
            fence.register(Any(), enabled = { true }) { Session(2) }
        }
        releaseFactory.complete(Unit)

        assertTrue(runCatching { oldStart.await() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { replace.await() }.exceptionOrNull() is IllegalStateException)
        assertNull(fence.completeStartupAndStart())
    }

    @Test
    fun unregister_while_factory_is_running_never_installs_or_calls_after_installed() = runTest {
        val factoryEntered = CompletableDeferred<Unit>()
        val releaseFactory = CompletableDeferred<Unit>()
        val stopped = mutableListOf<Int>()
        val installed = mutableListOf<Int>()
        val fence = fence { session ->
            stopped += session.id
            session.stopped.complete(Unit)
        }
        val owner = Any()
        fence.register(owner, enabled = { true }, afterInstalled = { installed += it.id }) {
            factoryEntered.complete(Unit)
            releaseFactory.await()
            Session(1)
        }
        val starting = async { fence.completeStartupAndStart() }
        factoryEntered.await()

        fence.unregisterService(owner)
        releaseFactory.complete(Unit)

        assertNull(starting.await())
        assertEquals(listOf(1), stopped)
        assertTrue(installed.isEmpty())
        assertNull(fence.current)
    }

    @Test
    fun queued_enable_cannot_cross_a_reconnect_that_resets_startup_readiness() = runTest {
        val firstFactoryEntered = CompletableDeferred<Unit>()
        val releaseFirstFactory = CompletableDeferred<Unit>()
        val stopped = mutableListOf<Int>()
        val newStarts = AtomicInteger()
        var enabled = false
        val fence = fence { session ->
            stopped += session.id
            session.stopped.complete(Unit)
        }
        val oldOwner = Any()
        fence.register(oldOwner, enabled = { enabled }) {
            firstFactoryEntered.complete(Unit)
            releaseFirstFactory.await()
            Session(1)
        }
        assertNull(fence.completeStartupAndStart())
        enabled = true
        val oldStart = async { fence.completeStartupAndStart() }
        firstFactoryEntered.await()
        val queuedEnable = async { fence.startEnabledIfReady() }
        yield()
        val reconnect = async {
            fence.register(Any(), enabled = { enabled }) {
                Session(2).also { newStarts.incrementAndGet() }
            }
        }
        yield()

        releaseFirstFactory.complete(Unit)

        assertNull(oldStart.await())
        assertNull(queuedEnable.await())
        reconnect.await()
        assertEquals(0, newStarts.get())
        assertEquals(listOf(1), stopped)
        assertEquals(2, fence.completeStartupAndStart()?.id)
    }

    @Test
    fun knowledge_completion_restarts_only_the_same_connected_owner_with_a_fresh_session() = runTest {
        val nextId = AtomicInteger()
        val installed = mutableListOf<Int>()
        val fence = fence { session ->
            session.stopCalls++
            session.stopped.complete(Unit)
        }
        val owner = Any()
        fence.register(owner, enabled = { true }, afterInstalled = { installed += it.id }) {
            Session(nextId.incrementAndGet())
        }
        val old = fence.completeStartupAndStart()
        assertTrue(fence.stopForWipe())

        assertEquals(CaptureRecovery.RESTARTED, fence.completeKnowledgeWipe())
        assertEquals(2, fence.current?.id)
        assertTrue(fence.current !== old)
        assertEquals(listOf(1, 2), installed)

        assertTrue(fence.stopForWipe())
        fence.unregisterService(owner)
        assertEquals(CaptureRecovery.NOT_RUNNING, fence.completeKnowledgeWipe())
        assertNull(fence.current)
    }

    @Test
    fun repeated_stop_preserves_the_original_running_proof_and_restarts_once() = runTest {
        val nextId = AtomicInteger()
        val fence = fence { session ->
            session.stopCalls++
            session.stopped.complete(Unit)
        }
        val owner = Any()
        fence.register(owner, enabled = { true }) { Session(nextId.incrementAndGet()) }
        fence.completeStartupAndStart()

        assertTrue(fence.stopForWipe())
        assertTrue(fence.stopForWipe())
        assertEquals(CaptureRecovery.RESTARTED, fence.completeKnowledgeWipe())
        assertEquals(2, nextId.get())
    }

    @Test
    fun cancelled_fresh_restart_keeps_recovery_proof_for_a_non_cancellable_retry() = runTest {
        val restartEntered = CompletableDeferred<Unit>()
        val nextId = AtomicInteger()
        val fence = fence { session -> session.stopped.complete(Unit) }
        val owner = Any()
        fence.register(owner, enabled = { true }) {
            val id = nextId.incrementAndGet()
            if (id == 2) {
                restartEntered.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
            Session(id)
        }
        fence.completeStartupAndStart()
        fence.stopForWipe()
        val cancellation = CancellationException("cancel fresh restart")
        val completing = async { fence.completeKnowledgeWipe() }
        restartEntered.await()

        completing.cancel(cancellation)
        val thrown = runCatching { completing.await() }.exceptionOrNull()

        assertTrue(generateSequence(thrown) { it.cause }.any { it === cancellation })
        assertEquals(CaptureRecovery.RESTARTED, fence.completeKnowledgeWipe())
        assertEquals(3, fence.current?.id)
    }

    @Test
    fun failed_fresh_restart_does_not_poison_later_normal_reconnect() = runTest {
        val fence = fence { session -> session.stopped.complete(Unit) }
        val firstOwner = Any()
        var attempts = 0
        fence.register(firstOwner, enabled = { true }) {
            if (++attempts == 2) error("restart failed")
            Session(attempts)
        }
        fence.completeStartupAndStart()
        assertTrue(fence.stopForWipe())

        assertEquals(CaptureRecovery.RESTART_FAILED, fence.completeKnowledgeWipe())
        assertNull(fence.current)

        val secondOwner = Any()
        fence.register(secondOwner, enabled = { true }) { Session(3) }
        assertEquals(3, fence.completeStartupAndStart()?.id)
    }

    @Test
    fun reconnect_stop_failure_blocks_new_owner_instead_of_losing_writer_proof() = runTest {
        var stopFails = false
        val fence = fence { session ->
            session.stopCalls++
            if (stopFails) error("stop failed")
            session.stopped.complete(Unit)
        }
        val firstOwner = Any()
        fence.register(firstOwner, enabled = { true }) { Session(1) }
        fence.completeStartupAndStart()
        stopFails = true

        val failure = runCatching {
            fence.register(Any(), enabled = { true }) { Session(2) }
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertNull(fence.completeStartupAndStart())
    }

    @Test
    fun reconnect_waits_for_writer_closing_after_old_service_unregisters() = runTest {
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val fence = fence { session ->
            session.stopCalls++
            stopEntered.complete(Unit)
            releaseStop.await()
            session.stopped.complete(Unit)
        }
        val oldOwner = Any()
        fence.register(oldOwner, enabled = { true }) { Session(1) }
        fence.completeStartupAndStart()
        fence.unregisterService(oldOwner)
        stopEntered.await()

        val reconnect = async {
            fence.register(Any(), enabled = { true }) { Session(2) }
        }
        yield()
        assertFalse(reconnect.isCompleted)

        releaseStop.complete(Unit)
        reconnect.await()
        assertEquals(2, fence.completeStartupAndStart()?.id)
    }

    @Test
    fun unregister_publishes_its_stop_before_a_concurrent_replacement_can_finish_registering() =
        runTest {
            val stopEntered = CompletableDeferred<Unit>()
            val releaseStop = CompletableDeferred<Unit>()
            val replacementRegistered = CompletableDeferred<Unit>()
            val oldOwner = Any()
            val newOwner = Any()
            lateinit var fence: CaptureRuntimeFence<Session>
            fence = fence { session ->
                if (session.id == 1) {
                    backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        fence.register(newOwner, enabled = { true }) { Session(2) }
                        replacementRegistered.complete(Unit)
                    }
                    stopEntered.complete(Unit)
                    releaseStop.await()
                }
            }
            fence.register(oldOwner, enabled = { true }) { Session(1) }
            fence.completeStartupAndStart()

            fence.unregisterService(oldOwner)
            stopEntered.await()

            assertFalse(replacementRegistered.isCompleted)
            releaseStop.complete(Unit)
            replacementRegistered.await()
            assertEquals(2, fence.completeStartupAndStart()?.id)
        }

    @Test
    fun failed_unregister_join_remains_visible_and_blocks_later_wipe() = runTest {
        val fence = fence { session ->
            session.stopCalls++
            error("writer stop failed")
        }
        val owner = Any()
        fence.register(owner, enabled = { true }) { Session(1) }
        fence.completeStartupAndStart()
        fence.unregisterService(owner)

        val failure = runCatching { fence.stopForWipe() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertNull(fence.completeStartupAndStart())
    }

    @Test
    fun failed_direct_stop_remains_tracked_and_every_later_drain_fails_closed() = runTest {
        val fence = fence { session ->
            session.stopCalls++
            error("writer stop failed")
        }
        val owner = Any()
        fence.register(owner, enabled = { true }) { Session(1) }
        val session = checkNotNull(fence.completeStartupAndStart())

        val first = runCatching { fence.stopForWipe() }.exceptionOrNull()
        val second = runCatching { fence.stopForWipe() }.exceptionOrNull()

        assertTrue(first is IllegalStateException)
        assertTrue(second is IllegalStateException)
        assertEquals(1, session.stopCalls)
        assertNull(fence.completeStartupAndStart())
    }

    @Test
    fun cancellation_from_stop_deferred_is_an_unproven_failure_not_caller_cancellation() = runTest {
        val fence = fence { session ->
            session.stopCalls++
            throw CancellationException("stop implementation cancelled")
        }
        val owner = Any()
        fence.register(owner, enabled = { true }) { Session(1) }
        val session = checkNotNull(fence.completeStartupAndStart())

        val first = runCatching { fence.stopForWipe() }.exceptionOrNull()
        val second = runCatching { fence.stopForWipe() }.exceptionOrNull()

        assertTrue(first is IllegalStateException)
        assertTrue(second is IllegalStateException)
        assertEquals(1, session.stopCalls)
        assertNull(fence.completeStartupAndStart())
    }

    @Test
    fun model_configuration_is_the_only_way_out_of_cleared_block() = runTest {
        val nextId = AtomicInteger()
        val fence = fence { session -> session.stopped.complete(Unit) }
        val owner = Any()
        fence.register(owner, enabled = { true }) { Session(nextId.incrementAndGet()) }
        fence.completeStartupAndStart()
        fence.stopForWipe()

        fence.keepBlocked(modelCleared = true)
        assertNull(fence.completeStartupAndStart())
        assertEquals(CaptureRecovery.RESTARTED, fence.onModelConfigured())
        assertEquals(2, fence.current?.id)
        assertSame(fence.current, fence.completeStartupAndStart())
    }

    @Test
    fun model_configuration_does_not_start_when_service_is_disabled_or_disconnected() = runTest {
        val disabledStarts = AtomicInteger()
        val disabled = fence { session -> session.stopped.complete(Unit) }
        disabled.register(Any(), enabled = { false }) {
            Session(disabledStarts.incrementAndGet())
        }
        disabled.keepBlocked(modelCleared = true)

        assertEquals(CaptureRecovery.NOT_RUNNING, disabled.onModelConfigured())
        assertEquals(0, disabledStarts.get())

        val disconnectedStarts = AtomicInteger()
        val disconnected = fence { session -> session.stopped.complete(Unit) }
        val owner = Any()
        disconnected.register(owner, enabled = { true }) {
            Session(disconnectedStarts.incrementAndGet())
        }
        disconnected.unregisterService(owner)
        disconnected.keepBlocked(modelCleared = true)

        assertEquals(CaptureRecovery.NOT_RUNNING, disconnected.onModelConfigured())
        assertEquals(0, disconnectedStarts.get())
    }

    @Test
    fun knowledge_wipe_completion_cannot_unlock_an_existing_cleared_model_block() = runTest {
        val nextId = AtomicInteger()
        val fence = fence { session -> session.stopped.complete(Unit) }
        val owner = Any()
        fence.register(owner, enabled = { true }) { Session(nextId.incrementAndGet()) }
        fence.keepBlocked(modelCleared = true)

        assertFalse(fence.stopForWipe())
        assertEquals(CaptureRecovery.LEFT_STOPPED, fence.completeKnowledgeWipe())
        assertNull(fence.completeStartupAndStart())
        assertEquals(0, nextId.get())
    }

    private fun TestScope.fence(stop: suspend (Session) -> Unit) = CaptureRuntimeFence(
        stopAndJoin = stop,
        processScope = CoroutineScope(
            backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job])
        )
    )

    private suspend fun CaptureRuntimeFence<Session>.register(
        identity: Any,
        enabled: () -> Boolean,
        afterInstalled: (Session) -> Unit = {},
        startFresh: suspend () -> Session
    ): CaptureRegistration = registerService(
        identity = identity,
        enabled = enabled,
        afterInstalled = afterInstalled,
        startFresh = startFresh
    ).also { registrations[this] = it }

    private suspend fun CaptureRuntimeFence<Session>.completeStartupAndStart(): Session? =
        completeStartupAndStart(checkNotNull(registrations[this]))

    private class Session(val id: Int) {
        var stopCalls = 0
        val stopped = CompletableDeferred<Unit>()
    }
}
