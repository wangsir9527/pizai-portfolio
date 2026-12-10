package com.jev.probe

import com.jev.probe.capture.CaptureRuntimeFence
import com.jev.probe.capture.CaptureStartupRetryResult
import com.jev.probe.capture.retryCaptureStartup
import com.jev.probe.capture.runCaptureStartup
import com.jev.probe.pet.memory.KnowledgeFailure
import com.jev.probe.pet.memory.MigrationResult
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretMigrationResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainReadinessRefreshTest {
    @Test
    fun unavailable_prerequisites_still_reads_the_real_judge_key_state() = runTest {
        var keyReads = 0
        val published = mutableListOf<MainReadinessSnapshot?>()

        executeCurrentReadinessRefresh(
            generation = 1L,
            currentGeneration = { 1L },
            retryStartup = {
                CaptureStartupRetryResult(
                    MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
                    runtimeStartFailed = false
                )
            },
            hasJudgeKey = {
                keyReads++
                true
            },
            publish = published::add
        )

        assertEquals(1, keyReads)
        assertEquals(
            listOf(null, MainReadinessSnapshot(prerequisitesReady = false, hasJudgeKey = true)),
            published
        )
    }

    @Test
    fun failed_initial_refresh_then_successful_settings_recovery_publishes_ready_on_resume() =
        runTest {
            var generation = 1L
            var prerequisitesReady = false
            var providerReady = false
            val published = mutableListOf<MainReadinessSnapshot?>()

            executeCurrentReadinessRefresh(
                generation = generation,
                currentGeneration = { generation },
                retryStartup = {
                    CaptureStartupRetryResult(
                        if (prerequisitesReady) MigrationResult.AlreadyRoom
                        else MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
                        runtimeStartFailed = false
                    )
                },
                hasJudgeKey = { providerReady },
                publish = published::add
            )

            prerequisitesReady = true
            providerReady = true
            generation++
            executeCurrentReadinessRefresh(
                generation = generation,
                currentGeneration = { generation },
                retryStartup = {
                    CaptureStartupRetryResult(
                        if (prerequisitesReady) MigrationResult.AlreadyRoom
                        else MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
                        runtimeStartFailed = false
                    )
                },
                hasJudgeKey = { providerReady },
                publish = published::add
            )

            assertEquals(
                listOf(
                    null,
                    MainReadinessSnapshot(prerequisitesReady = false, hasJudgeKey = false),
                    null,
                    MainReadinessSnapshot(prerequisitesReady = true, hasJudgeKey = true)
                ),
                published
            )
        }

    @Test
    fun older_non_cancellable_refresh_cannot_publish_after_a_new_resume_generation() = runTest {
        var generation = 1L
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val published = mutableListOf<MainReadinessSnapshot?>()
        val first = async {
            executeCurrentReadinessRefresh(
                generation = 1L,
                currentGeneration = { generation },
                retryStartup = {
                    withContext(NonCancellable) {
                        firstEntered.complete(Unit)
                        releaseFirst.await()
                    }
                    CaptureStartupRetryResult(
                        MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
                        runtimeStartFailed = false
                    )
                },
                hasJudgeKey = { true },
                publish = published::add
            )
        }
        firstEntered.await()

        generation = 2L
        executeCurrentReadinessRefresh(
            generation = 2L,
            currentGeneration = { generation },
            retryStartup = {
                CaptureStartupRetryResult(MigrationResult.AlreadyRoom, runtimeStartFailed = false)
            },
            hasJudgeKey = { true },
            publish = published::add
        )
        releaseFirst.complete(Unit)
        first.await()

        assertEquals(
            listOf(
                null,
                null,
                MainReadinessSnapshot(prerequisitesReady = true, hasJudgeKey = true)
            ),
            published
        )
    }

    @Test
    fun main_refresh_recovers_the_failed_service_registration_and_repeated_resume_starts_once() =
        runTest {
            val factoryCalls = AtomicInteger()
            val installedCalls = AtomicInteger()
            val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
            val registration = fence.registerService(
                identity = Any(),
                enabled = { true },
                afterInstalled = { installedCalls.incrementAndGet() },
                startFresh = { Session(factoryCalls.incrementAndGet()) }
            )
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
            var generation = 1L
            val published = mutableListOf<MainReadinessSnapshot?>()
            val recover: suspend (() -> Boolean) -> CaptureStartupRetryResult = { mayComplete ->
                retryCaptureStartup(
                    captureFence = fence,
                    resumePending = { WipeResult.NoPendingWipe },
                    prepareModel = { SecretMigrationResult.Ready(1) },
                    onModelCleared = { fence.keepBlocked(modelCleared = true) },
                    migrate = { MigrationResult.AlreadyRoom },
                    observeMigration = {},
                    mayCompleteStartup = mayComplete
                )
            }

            executeCurrentReadinessRefresh(
                generation = generation,
                currentGeneration = { generation },
                retryStartup = recover,
                hasJudgeKey = { true },
                publish = published::add
            )
            generation++
            executeCurrentReadinessRefresh(
                generation = generation,
                currentGeneration = { generation },
                retryStartup = recover,
                hasJudgeKey = { true },
                publish = published::add
            )

            assertEquals(1, fence.current?.id)
            assertEquals(1, factoryCalls.get())
            assertEquals(1, installedCalls.get())
            assertEquals(
                listOf(
                    null,
                    MainReadinessSnapshot(prerequisitesReady = true, hasJudgeKey = true),
                    null,
                    MainReadinessSnapshot(prerequisitesReady = true, hasJudgeKey = true)
                ),
                published
            )
        }

    @Test
    fun stale_main_refresh_cannot_complete_the_failed_service_registration() = runTest {
        val factoryCalls = AtomicInteger()
        val fence = CaptureRuntimeFence<Session>(stopAndJoin = {})
        val registration = fence.registerService(Any(), enabled = { true }) {
            Session(factoryCalls.incrementAndGet())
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
        var generation = 1L
        val migrationEntered = CompletableDeferred<Unit>()
        val releaseMigration = CompletableDeferred<Unit>()
        val published = mutableListOf<MainReadinessSnapshot?>()
        val stale = async {
            executeCurrentReadinessRefresh(
                generation = 1L,
                currentGeneration = { generation },
                retryStartup = { mayComplete ->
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
                        observeMigration = {},
                        mayCompleteStartup = mayComplete
                    )
                },
                hasJudgeKey = { true },
                publish = published::add
            )
        }
        migrationEntered.await()

        generation = 2L
        releaseMigration.complete(Unit)
        stale.await()

        assertNull(fence.current)
        assertEquals(0, factoryCalls.get())
        assertEquals(listOf(null), published)
    }

    @Test
    fun runtime_start_failure_preserves_migration_readiness_and_exits_loading() = runTest {
        val published = mutableListOf<MainReadinessSnapshot?>()

        executeCurrentReadinessRefresh(
            generation = 1L,
            currentGeneration = { 1L },
            retryStartup = {
                CaptureStartupRetryResult(
                    migration = MigrationResult.Migrated("manifest"),
                    runtimeStartFailed = true
                )
            },
            hasJudgeKey = { true },
            publish = published::add
        )

        assertEquals(
            listOf(
                null,
                MainReadinessSnapshot(
                    prerequisitesReady = true,
                    hasJudgeKey = true,
                    runtimeStartFailed = true
                )
            ),
            published
        )
    }

    @Test
    fun replacing_a_readiness_refresh_cancels_the_previous_job_before_starting_the_next() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val first = backgroundScope.launch {
            firstStarted.complete(Unit)
            releaseFirst.await()
        }
        firstStarted.await()
        val secondStarted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var firstActiveWhenSecondStarted: Boolean? = null

        val second = replaceReadinessRefresh(backgroundScope, first) {
            firstActiveWhenSecondStarted = first.isActive
            secondStarted.complete(Unit)
            releaseSecond.await()
        }
        secondStarted.await()

        assertEquals(false, firstActiveWhenSecondStarted)
        assertEquals(false, first.isActive)
        assertEquals(true, second.isActive)
        releaseFirst.complete(Unit)
        releaseSecond.complete(Unit)
    }

    private data class Session(val id: Int)
}
