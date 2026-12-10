package com.jev.probe.capture

import com.jev.probe.pet.memory.KnowledgeFailure
import com.jev.probe.pet.memory.MigrationResult
import com.jev.probe.pet.memory.CaptureRecovery
import com.jev.probe.pet.memory.WipeFailure
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretFailure
import com.jev.probe.security.SecretMigrationResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStartupOrderTest {
    @Test
    fun startup_completion_receives_the_registration_created_before_prerequisites() = runTest {
        val registration = Any()
        var completed: Any? = null

        runCaptureStartup(
            register = { registration },
            resumePending = { WipeResult.NoPendingWipe },
            prepareModel = { SecretMigrationResult.Ready(1) },
            onModelCleared = {},
            migrate = { MigrationResult.AlreadyRoom },
            observeMigration = {},
            start = { completed = it }
        )

        assertSame(registration, completed)
    }

    @Test
    fun successful_startup_opens_capture_only_after_resume_model_and_migration() = runTest {
        val events = mutableListOf<String>()

        runCaptureStartup(
            register = { events += "register" },
            resumePending = { events += "resume"; WipeResult.NoPendingWipe },
            prepareModel = { events += "prepare"; SecretMigrationResult.Ready(1) },
            onModelCleared = { events += "cleared" },
            migrate = { events += "migrate"; MigrationResult.AlreadyRoom },
            observeMigration = { events += "observed" },
            start = { events += "start" }
        )

        assertEquals(
            listOf("register", "resume", "prepare", "migrate", "observed", "start"),
            events
        )
    }

    @Test
    fun failed_migration_never_opens_the_capture_runtime_gate() = runTest {
        val events = mutableListOf("knowledge-get")

        runCaptureStartup(
            register = { events += "register" },
            resumePending = { events += "resume"; WipeResult.NoPendingWipe },
            prepareModel = { events += "prepare"; SecretMigrationResult.Ready(1) },
            onModelCleared = { events += "cleared" },
            migrate = {
                events += "migrate"
                MigrationResult.Failed(KnowledgeFailure.ImportFailed)
            },
            observeMigration = {
                events += if (it is MigrationResult.Failed) "failed" else "unexpected"
            },
            start = {
                events += "construct"
                events += "start"
            }
        )

        assertEquals(
            listOf("knowledge-get", "register", "resume", "prepare", "migrate", "failed"),
            events
        )
    }

    @Test
    fun pending_recovery_failure_calls_neither_model_prepare_migration_composition_nor_keep_alive() =
        runTest {
            val events = mutableListOf<String>()

            runCaptureStartup(
                register = { events += "register" },
                resumePending = {
                    events += "resume"
                    WipeResult.Incomplete(null, WipeFailure.UNKNOWN_PHASE)
                },
                prepareModel = { events += "prepare"; SecretMigrationResult.Ready(1) },
                onModelCleared = { events += "cleared" },
                migrate = { events += "migrate"; MigrationResult.AlreadyRoom },
                observeMigration = { events += "observe" },
                start = { events += "composition"; events += "keep-alive" }
            )

            assertEquals(listOf("register", "resume"), events)
        }

    @Test
    fun model_prepare_failure_stops_before_migration_and_capture() = runTest {
        val events = mutableListOf<String>()

        runCaptureStartup(
            register = { events += "register" },
            resumePending = { events += "resume"; WipeResult.NoPendingWipe },
            prepareModel = {
                events += "prepare"
                SecretMigrationResult.Failed(SecretFailure.STORAGE_FAILURE)
            },
            onModelCleared = { events += "cleared" },
            migrate = { events += "migrate"; MigrationResult.AlreadyRoom },
            observeMigration = { events += "observe" },
            start = { events += "composition" }
        )

        assertEquals(listOf("register", "resume", "prepare"), events)
    }

    @Test
    fun cleared_model_rebuild_blocks_capture_without_migration_or_keep_alive_start() = runTest {
        val events = mutableListOf<String>()

        runCaptureStartup(
            register = { events += "register" },
            resumePending = { events += "resume"; WipeResult.NoPendingWipe },
            prepareModel = { events += "prepare"; SecretMigrationResult.Cleared },
            onModelCleared = { events += "blocked-cleared" },
            migrate = { events += "migrate"; MigrationResult.AlreadyRoom },
            observeMigration = { events += "observe" },
            start = { events += "composition"; events += "keep-alive" }
        )

        assertEquals(listOf("register", "resume", "prepare", "blocked-cleared"), events)
    }

    @Test
    fun successful_settings_retry_starts_the_same_failed_registration_without_reconnect() = runTest {
        val starts = AtomicInteger()
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        val registration = fence.registerService(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        runCaptureStartup(
            register = { registration },
            resumePending = { WipeResult.NoPendingWipe },
            prepareModel = { SecretMigrationResult.Ready(1) },
            onModelCleared = { fence.keepBlocked(modelCleared = true) },
            migrate = { MigrationResult.Failed(KnowledgeFailure.ImportFailed) },
            observeMigration = {},
            start = { fence.completeStartupAndStart(it) }
        )
        assertNull(fence.current)

        val result = retryCaptureStartup(
            captureFence = fence,
            resumePending = { WipeResult.NoPendingWipe },
            prepareModel = { SecretMigrationResult.Ready(1) },
            onModelCleared = { fence.keepBlocked(modelCleared = true) },
            migrate = { MigrationResult.AlreadyRoom },
            observeMigration = {}
        )

        assertEquals(MigrationResult.AlreadyRoom, result.migration)
        assertFalse(result.runtimeStartFailed)
        assertEquals(1, starts.get())
        assertEquals(1, fence.current?.id)
    }

    @Test
    fun retry_completion_for_an_old_registration_cannot_unlock_a_reconnected_service() = runTest {
        val starts = AtomicInteger()
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        fence.registerService(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        val migrationEntered = CompletableDeferred<Unit>()
        val releaseMigration = CompletableDeferred<Unit>()
        val retry = async {
            retryCaptureStartup(
                captureFence = fence,
                resumePending = { WipeResult.NoPendingWipe },
                prepareModel = { SecretMigrationResult.Ready(1) },
                onModelCleared = { fence.keepBlocked(modelCleared = true) },
                migrate = {
                    migrationEntered.complete(Unit)
                    releaseMigration.await()
                    MigrationResult.AlreadyRoom
                },
                observeMigration = {}
            )
        }
        migrationEntered.await()
        val replacement = fence.registerService(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        releaseMigration.complete(Unit)

        assertEquals(MigrationResult.AlreadyRoom, retry.await().migration)
        assertNull(fence.current)
        assertEquals(0, starts.get())
        assertEquals(1, fence.completeStartupAndStart(replacement)?.id)
    }

    @Test
    fun cancelled_settings_retry_cannot_ready_or_start_the_same_registration() = runTest {
        val starts = AtomicInteger()
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        fence.registerService(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        val migrationEntered = CompletableDeferred<Unit>()
        val releaseMigration = CompletableDeferred<Unit>()
        val retry = async {
            retryCaptureStartup(
                captureFence = fence,
                resumePending = { WipeResult.NoPendingWipe },
                prepareModel = { SecretMigrationResult.Ready(1) },
                onModelCleared = { fence.keepBlocked(modelCleared = true) },
                migrate = {
                    withContext(NonCancellable) {
                        migrationEntered.complete(Unit)
                        releaseMigration.await()
                    }
                    MigrationResult.AlreadyRoom
                },
                observeMigration = {}
            )
        }
        migrationEntered.await()

        retry.cancel()
        releaseMigration.complete(Unit)
        retry.join()

        assertEquals(0, starts.get())
        assertNull(fence.current)
        assertNull(fence.startEnabledIfReady())
    }

    @Test
    fun cancelled_retry_completion_cannot_unlock_a_reconnected_registration() = runTest {
        val starts = AtomicInteger()
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        fence.registerService(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        val migrationEntered = CompletableDeferred<Unit>()
        val releaseMigration = CompletableDeferred<Unit>()
        val retry = async {
            retryCaptureStartup(
                captureFence = fence,
                resumePending = { WipeResult.NoPendingWipe },
                prepareModel = { SecretMigrationResult.Ready(1) },
                onModelCleared = { fence.keepBlocked(modelCleared = true) },
                migrate = {
                    withContext(NonCancellable) {
                        migrationEntered.complete(Unit)
                        releaseMigration.await()
                    }
                    MigrationResult.AlreadyRoom
                },
                observeMigration = {}
            )
        }
        migrationEntered.await()
        retry.cancel()
        val replacement = fence.registerService(Any(), enabled = { true }) {
            Session(starts.incrementAndGet())
        }
        releaseMigration.complete(Unit)
        retry.join()

        assertEquals(0, starts.get())
        assertNull(fence.startEnabledIfReady())
        assertEquals(1, fence.completeStartupAndStart(replacement)?.id)
    }

    @Test
    fun cancelled_old_readiness_cannot_reblock_a_model_reconfigured_while_prepare_returns_cleared() =
        runTest {
            val starts = AtomicInteger()
            val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
            fence.registerService(Any(), enabled = { true }) {
                Session(starts.incrementAndGet())
            }
            fence.keepBlocked(modelCleared = true)
            val prepareEntered = CompletableDeferred<Unit>()
            val releasePrepare = CompletableDeferred<Unit>()
            var clearedCallbacks = 0
            val oldReadiness = async {
                prepareCapturePrerequisites(
                    resumePending = { WipeResult.NoPendingWipe },
                    prepareModel = {
                        withContext(NonCancellable) {
                            prepareEntered.complete(Unit)
                            releasePrepare.await()
                        }
                        SecretMigrationResult.Cleared
                    },
                    onModelCleared = {
                        clearedCallbacks++
                        fence.keepBlocked(modelCleared = true)
                    },
                    migrate = { error("cleared model must stop before migration") },
                    observeMigration = {}
                )
            }
            prepareEntered.await()

            oldReadiness.cancel()
            assertEquals(CaptureRecovery.RESTARTED, fence.onModelConfigured())
            val running = fence.current
            releasePrepare.complete(Unit)
            oldReadiness.join()

            assertEquals(0, clearedCallbacks)
            assertSame(running, fence.startEnabledIfReady())
            assertEquals(1, starts.get())
        }

    @Test
    fun cancelled_resume_completion_does_not_continue_to_model_prepare() = runTest {
        val resumeEntered = CompletableDeferred<Unit>()
        val releaseResume = CompletableDeferred<Unit>()
        var prepareCalls = 0
        val readiness = async {
            prepareCapturePrerequisites(
                resumePending = {
                    withContext(NonCancellable) {
                        resumeEntered.complete(Unit)
                        releaseResume.await()
                    }
                    WipeResult.NoPendingWipe
                },
                prepareModel = {
                    prepareCalls++
                    SecretMigrationResult.Ready(1)
                },
                onModelCleared = {},
                migrate = { MigrationResult.AlreadyRoom },
                observeMigration = {}
            )
        }
        resumeEntered.await()

        readiness.cancel()
        releaseResume.complete(Unit)
        val failure = runCatching { readiness.await() }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(0, prepareCalls)
    }

    @Test
    fun cancelled_migration_completion_does_not_publish_observation() = runTest {
        val migrationEntered = CompletableDeferred<Unit>()
        val releaseMigration = CompletableDeferred<Unit>()
        var observed = 0
        val readiness = async {
            prepareCapturePrerequisites(
                resumePending = { WipeResult.NoPendingWipe },
                prepareModel = { SecretMigrationResult.Ready(1) },
                onModelCleared = {},
                migrate = {
                    withContext(NonCancellable) {
                        migrationEntered.complete(Unit)
                        releaseMigration.await()
                    }
                    MigrationResult.AlreadyRoom
                },
                observeMigration = { observed++ }
            )
        }
        migrationEntered.await()

        readiness.cancel()
        releaseMigration.complete(Unit)
        val failure = runCatching { readiness.await() }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(0, observed)
    }

    @Test
    fun retry_keeps_cleared_wipe_and_migration_failures_blocked() = runTest {
        suspend fun retry(
            resume: suspend () -> WipeResult = { WipeResult.NoPendingWipe },
            prepare: suspend () -> SecretMigrationResult = { SecretMigrationResult.Ready(1) },
            migrate: suspend () -> MigrationResult = { MigrationResult.AlreadyRoom }
        ): Pair<CaptureRuntimeFence<Session>, MigrationResult> {
            val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
            fence.registerService(Any(), enabled = { true }) { Session(1) }
            val result = retryCaptureStartup(
                captureFence = fence,
                resumePending = resume,
                prepareModel = prepare,
                onModelCleared = { fence.keepBlocked(modelCleared = true) },
                migrate = migrate,
                observeMigration = {}
            )
            return fence to result.migration
        }

        val (clearedFence, cleared) = retry(
            prepare = { SecretMigrationResult.Cleared }
        )
        assertEquals(MigrationResult.Failed(KnowledgeFailure.MigrationNotReady), cleared)
        assertNull(clearedFence.current)
        assertEquals(CaptureRecovery.RESTARTED, clearedFence.onModelConfigured())

        val (wipeFence, wipe) = retry(
            resume = { WipeResult.Incomplete(null, WipeFailure.UNKNOWN_PHASE) },
            prepare = { error("wipe failure must stop before model prepare") },
            migrate = { error("wipe failure must stop before migration") }
        )
        assertEquals(MigrationResult.Failed(KnowledgeFailure.MigrationNotReady), wipe)
        assertNull(wipeFence.current)

        val failure = MigrationResult.Failed(KnowledgeFailure.ImportFailed)
        val (failedFence, failed) = retry(migrate = { failure })
        assertEquals(failure, failed)
        assertNull(failedFence.current)
    }

    @Test
    fun retry_without_a_service_can_complete_migration_without_claiming_runtime_activity() = runTest {
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})

        val result = retryCaptureStartup(
            captureFence = fence,
            resumePending = { WipeResult.NoPendingWipe },
            prepareModel = { SecretMigrationResult.Ready(1) },
            onModelCleared = { fence.keepBlocked(modelCleared = true) },
            migrate = { MigrationResult.AlreadyRoom },
            observeMigration = {}
        )

        assertEquals(MigrationResult.AlreadyRoom, result.migration)
        assertFalse(result.runtimeStartFailed)
        assertNull(fence.current)
    }

    @Test
    fun retry_preserves_successful_migration_when_runtime_start_throws() = runTest {
        listOf(
            MigrationResult.AlreadyRoom,
            MigrationResult.Migrated("manifest")
        ).forEach { migration ->
            val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
            fence.registerService(Any(), enabled = { true }) {
                error("runtime start failed")
            }

            val result = retryCaptureStartup(
                captureFence = fence,
                resumePending = { WipeResult.NoPendingWipe },
                prepareModel = { SecretMigrationResult.Ready(1) },
                onModelCleared = { fence.keepBlocked(modelCleared = true) },
                migrate = { migration },
                observeMigration = {}
            )

            assertEquals(migration, result.migration)
            assertTrue(result.runtimeStartFailed)
            assertNull(fence.current)
        }
    }

    private data class Session(val id: Int)
}
