package com.jev.probe.pet.memory

import com.jev.probe.capture.CaptureRuntimeFence
import com.jev.probe.capture.CaptureRegistration
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.security.SecretCodec
import com.jev.probe.security.SecretId
import com.jev.probe.security.SharedPreferencesLegacySecrets
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.settings.AtomicModelSettingsStore
import com.jev.probe.settings.CLEARED_BYTES
import com.jev.probe.settings.LegacySecretPreferences
import com.jev.probe.settings.MapSharedPreferences
import com.jev.probe.settings.ModelSettingsFile
import com.jev.probe.settings.ModelSettingsLock
import com.jev.probe.settings.ModelWipeResult
import com.jev.probe.settings.StoredModelEndpointProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDataWipeCoordinatorTest {
    @Test
    fun resume_none_is_read_only_and_never_stops_capture_or_enters_router() = runTest {
        val h = harness()
        h.startCapture()

        assertEquals(WipeResult.NoPendingWipe, h.coordinator.resumePending())
        assertEquals(0, h.sessions.single().stopCalls)
        assertEquals(0, h.exclusiveCalls)
        assertEquals(0, h.legacyDeletes)
        assertEquals(0, h.backupDeletes)
    }

    @Test
    fun preview_none_reads_counts_without_stopping_runtime_or_becoming_completion_evidence() = runTest {
        val h = harness()
        h.startCapture()

        assertEquals(WipePreview.Ready(COUNTS), h.coordinator.preview())
        assertEquals(0, h.sessions.single().stopCalls)
        assertEquals(1, h.exclusiveCalls)
        assertEquals(WipePhase.NONE, h.phase)
    }

    @Test
    fun preview_cancellation_is_rethrown_instead_of_becoming_unknown_counts() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val h = harness().apply {
            beforeExclusive = {
                entered.complete(Unit)
                release.await()
            }
        }
        val original = CancellationException("cancel preview")
        val request = async { h.coordinator.preview() }
        entered.await()

        request.cancel(original)
        release.complete(Unit)
        val outside = runCatching { request.await() }.exceptionOrNull()

        assertTrue(generateSequence(outside) { it.cause }.any { it === original })
    }

    @Test
    fun begin_failure_deletes_nothing_and_restarts_a_fresh_runtime() = runTest {
        val h = harness().apply { beginFailure = true }
        h.startCapture()

        assertEquals(
            WipeResult.Incomplete(WipeIntent.KNOWLEDGE_AND_HISTORY, WipeFailure.STORAGE_UNAVAILABLE),
            h.coordinator.clearKnowledgeAndHistory()
        )
        assertEquals(0, h.legacyDeletes)
        assertEquals(0, h.backupDeletes)
        assertEquals(2, h.sessions.size)
        assertEquals(WipePhase.NONE, h.phase)
    }

    @Test
    fun cancellation_while_waiting_router_after_join_unwinds_then_rethrows_original_cause() = runTest {
        val routerEntered = CompletableDeferred<Unit>()
        val releaseRouter = CompletableDeferred<Unit>()
        val h = harness().apply {
            beforeExclusive = {
                routerEntered.complete(Unit)
                releaseRouter.await()
            }
        }
        h.startCapture()
        val original = CancellationException("cancel before pending")
        val caughtInsideCaller = CompletableDeferred<CancellationException>()
        val request = async {
            try {
                h.coordinator.clearKnowledgeAndHistory()
            } catch (cancelled: CancellationException) {
                caughtInsideCaller.complete(cancelled)
                throw cancelled
            }
        }
        routerEntered.await()

        request.cancel(original)
        releaseRouter.complete(Unit)
        val outside = runCatching { request.await() }.exceptionOrNull()

        assertTrue(generateSequence(caughtInsideCaller.await() as Throwable?) { it.cause }
            .any { it === original })
        assertTrue(generateSequence(outside) { it.cause }.any { it === original })
        assertEquals(2, h.sessions.size)
        assertEquals(WipePhase.NONE, h.phase)
        assertEquals(0, h.legacyDeletes)
    }

    @Test
    fun cancellation_after_pending_commit_finishes_recovery_non_cancellable_then_rethrows() =
        runTest {
            val pendingCommitted = CompletableDeferred<Unit>()
            val holdAfterCommit = CompletableDeferred<Unit>()
            val h = harness().apply {
                afterBegin = {
                    pendingCommitted.complete(Unit)
                    holdAfterCommit.await()
                }
            }
            h.startCapture()
            val original = CancellationException("cancel after pending")
            val request = async { h.coordinator.clearKnowledgeAndHistory() }
            pendingCommitted.await()

            request.cancel(original)
            holdAfterCommit.complete(Unit)
            val outside = runCatching { request.await() }.exceptionOrNull()

            assertTrue(generateSequence(outside) { it.cause }.any { it === original })
            assertEquals(WipePhase.NONE, h.phase)
            assertEquals(1, h.legacyDeletes)
            assertEquals(1, h.backupDeletes)
            assertEquals(2, h.sessions.size)
        }

    @Test
    fun cancellation_during_stop_of_durable_pending_keeps_blocked_and_never_restarts() = runTest {
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val h = harness(WipePhase.KNOWLEDGE_PENDING).apply {
            beforeStopComplete = {
                stopEntered.complete(Unit)
                releaseStop.await()
            }
        }
        h.startCapture()
        val original = CancellationException("cancel durable stop")
        val request = async { h.coordinator.resumePending() }
        stopEntered.await()

        request.cancel(original)
        releaseStop.complete(Unit)
        val outside = runCatching { request.await() }.exceptionOrNull()

        assertTrue(generateSequence(outside) { it.cause }.any { it === original })
        assertEquals(WipePhase.KNOWLEDGE_PENDING, h.phase)
        assertEquals(1, h.sessions.size)
        assertNull(h.completeStartupAndStart())
    }

    @Test
    fun cancellation_during_unknown_phase_stop_keeps_business_blocked() = runTest {
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val h = harness().apply {
            rawPhase = "FUTURE_PHASE"
            beforeStopComplete = {
                stopEntered.complete(Unit)
                releaseStop.await()
            }
        }
        h.startCapture()
        val original = CancellationException("cancel unknown stop")
        val request = async { h.coordinator.resumePending() }
        stopEntered.await()

        request.cancel(original)
        releaseStop.complete(Unit)
        val outside = runCatching { request.await() }.exceptionOrNull()

        assertTrue(generateSequence(outside) { it.cause }.any { it === original })
        assertEquals(1, h.sessions.size)
        assertNull(h.completeStartupAndStart())
        assertEquals(0, h.exclusiveCalls)
    }

    @Test
    fun stop_failure_keeps_blocked_and_touches_no_storage() = runTest {
        val h = harness(stopFailure = true)
        h.startCapture()

        val expected = WipeResult.Incomplete(
            WipeIntent.KNOWLEDGE_AND_HISTORY,
            WipeFailure.RUNTIME_STOP_FAILED
        )
        assertEquals(expected, h.coordinator.clearKnowledgeAndHistory())
        assertEquals(expected, h.coordinator.clearKnowledgeAndHistory())
        assertEquals(0, h.exclusiveCalls)
        assertEquals(0, h.beginCalls)
        assertEquals(0, h.legacyDeletes)
        assertEquals(0, h.backupDeletes)
        assertEquals(1, h.sessions.single().stopCalls)
        assertNull(h.completeStartupAndStart())
    }

    @Test
    fun cancellation_from_stop_deferred_is_a_stable_runtime_failure_with_zero_storage_calls() =
        runTest {
            val h = harness(internalStopCancellation = true)
            h.startCapture()
            val expected = WipeResult.Incomplete(
                WipeIntent.KNOWLEDGE_AND_HISTORY,
                WipeFailure.RUNTIME_STOP_FAILED
            )

            val first = runCatching { h.coordinator.clearKnowledgeAndHistory() }
            val second = runCatching { h.coordinator.clearKnowledgeAndHistory() }

            assertEquals(expected, first.getOrNull())
            assertEquals(expected, second.getOrNull())
            assertEquals(0, h.exclusiveCalls)
            assertEquals(0, h.beginCalls)
            assertEquals(0, h.legacyDeletes)
            assertEquals(0, h.backupDeletes)
            assertEquals(1, h.sessions.single().stopCalls)
            assertNull(h.completeStartupAndStart())
        }

    @Test
    fun knowledge_wipe_orders_join_router_pending_files_finalize_then_fresh_restart() = runTest {
        val h = harness()
        h.startCapture()

        val result = h.coordinator.clearKnowledgeAndHistory()

        assertEquals(
            WipeResult.Completed(
                WipeIntent.KNOWLEDGE_AND_HISTORY,
                COUNTS,
                CaptureRecovery.RESTARTED
            ),
            result
        )
        assertEquals(
            listOf("stop", "router-enter", "begin-KNOWLEDGE_AND_HISTORY", "legacy",
                "backup", "validation", "finalize-KNOWLEDGE_PENDING", "router-exit", "factory-2"),
            h.events
        )
        assertEquals(WipePhase.NONE, h.phase)
        assertEquals(2, h.sessions.size)
    }

    @Test
    fun persistent_knowledge_resume_reports_unknown_counts_and_does_not_restart_absent_runtime() =
        runTest {
            val h = harness(WipePhase.KNOWLEDGE_PENDING)

            assertEquals(
                WipeResult.Completed(
                    WipeIntent.KNOWLEDGE_AND_HISTORY,
                    cleared = null,
                    capture = CaptureRecovery.NOT_RUNNING
                ),
                h.coordinator.resumePending()
            )
            assertEquals(0, h.beginCalls)
            assertEquals(WipePhase.NONE, h.phase)
            assertEquals(1, h.legacyDeletes)
            assertEquals(1, h.backupDeletes)
        }

    @Test
    fun legacy_or_backup_failure_keeps_durable_pending_and_never_claims_success() = runTest {
        val legacy = harness().apply { legacyResult = OwnedDataDeleteResult.FAILED }
        legacy.startCapture()
        val legacyResult = legacy.coordinator.clearKnowledgeAndHistory()
        assertEquals(
            WipeResult.Incomplete(WipeIntent.KNOWLEDGE_AND_HISTORY, WipeFailure.LEGACY_DELETE_FAILED),
            legacyResult
        )
        assertEquals(WipePhase.KNOWLEDGE_PENDING, legacy.phase)
        assertEquals(0, legacy.backupDeletes)
        assertNull(legacy.completeStartupAndStart())

        val backup = harness(WipePhase.KNOWLEDGE_PENDING).apply {
            backupResult = OwnedDataDeleteResult.FAILED
        }
        val backupResult = backup.coordinator.resumePending()
        assertEquals(
            WipeResult.Incomplete(WipeIntent.KNOWLEDGE_AND_HISTORY, WipeFailure.BACKUP_DELETE_FAILED),
            backupResult
        )
        assertEquals(WipePhase.KNOWLEDGE_PENDING, backup.phase)
    }

    @Test
    fun validation_delete_failure_keeps_knowledge_pending_and_retry_finishes_idempotently() =
        runTest {
            val h = harness().apply { validationResult = OwnedDataDeleteResult.FAILED }

            assertEquals(
                WipeResult.Incomplete(
                    WipeIntent.KNOWLEDGE_AND_HISTORY,
                    WipeFailure.DATABASE_VALIDATION_DELETE_FAILED
                ),
                h.coordinator.clearKnowledgeAndHistory()
            )
            assertEquals(WipePhase.KNOWLEDGE_PENDING, h.phase)
            assertEquals(1, h.validationDeletes)
            assertEquals(0, h.knowledgeFinalizes)

            h.validationResult = OwnedDataDeleteResult.DELETED

            assertEquals(
                WipeResult.Completed(
                    WipeIntent.KNOWLEDGE_AND_HISTORY,
                    cleared = null,
                    capture = CaptureRecovery.NOT_RUNNING
                ),
                h.coordinator.resumePending()
            )
            assertEquals(WipePhase.NONE, h.phase)
            assertEquals(2, h.validationDeletes)
            assertEquals(1, h.knowledgeFinalizes)
        }

    @Test
    fun validation_delete_failure_keeps_full_wipe_pending_before_model_layer() = runTest {
        val h = harness().apply { validationResult = OwnedDataDeleteResult.FAILED }

        assertEquals(
            WipeResult.Incomplete(
                WipeIntent.ALL_LOCAL_DATA,
                WipeFailure.DATABASE_VALIDATION_DELETE_FAILED
            ),
            h.coordinator.clearAllLocalData()
        )

        assertEquals(WipePhase.ALL_KNOWLEDGE_PENDING, h.phase)
        assertEquals(1, h.validationDeletes)
        assertEquals(0, h.knowledgeFinalizes)
        assertEquals(0, h.modelWipes)

        h.validationResult = OwnedDataDeleteResult.DELETED

        assertEquals(
            WipeResult.Completed(
                WipeIntent.ALL_LOCAL_DATA,
                cleared = null,
                capture = CaptureRecovery.LEFT_STOPPED
            ),
            h.coordinator.resumePending()
        )
        assertEquals(WipePhase.NONE, h.phase)
        assertEquals(2, h.validationDeletes)
        assertEquals(1, h.knowledgeFinalizes)
        assertEquals(1, h.modelWipes)
    }

    @Test
    fun repaired_durable_knowledge_failure_restarts_the_original_connected_owner_fresh() = runTest {
        val h = harness().apply { legacyResult = OwnedDataDeleteResult.FAILED }
        h.startCapture()

        assertEquals(
            WipeResult.Incomplete(WipeIntent.KNOWLEDGE_AND_HISTORY, WipeFailure.LEGACY_DELETE_FAILED),
            h.coordinator.clearKnowledgeAndHistory()
        )
        h.legacyResult = OwnedDataDeleteResult.DELETED

        assertEquals(
            WipeResult.Completed(
                WipeIntent.KNOWLEDGE_AND_HISTORY,
                cleared = null,
                capture = CaptureRecovery.RESTARTED
            ),
            h.coordinator.resumePending()
        )
        assertEquals(2, h.sessions.size)
        assertEquals(2, h.fence.current?.id)
    }

    @Test
    fun all_pending_finishes_knowledge_and_secret_layers_without_restarting_capture() =
        runTest {
            val h = harness(WipePhase.ALL_KNOWLEDGE_PENDING)

            assertEquals(
                WipeResult.Completed(
                    WipeIntent.ALL_LOCAL_DATA,
                    cleared = null,
                    capture = CaptureRecovery.LEFT_STOPPED
                ),
                h.coordinator.resumePending()
            )
            assertEquals(WipePhase.NONE, h.phase)
            assertEquals(1, h.legacyDeletes)
            assertEquals(1, h.backupDeletes)
            assertEquals(1, h.keepAliveStops)
            assertEquals(1, h.modelWipes)
            assertEquals(1, h.secretCompletes)
            assertNull(h.fence.startEnabledIfReady())
        }

    @Test
    fun new_full_clear_stops_keep_alive_only_after_durable_phase_and_completes_all_layers() = runTest {
        val h = harness()
        h.startCapture()

        assertEquals(
            WipeResult.Completed(WipeIntent.ALL_LOCAL_DATA, COUNTS, CaptureRecovery.LEFT_STOPPED),
            h.coordinator.clearAllLocalData()
        )

        assertEquals(
            listOf("stop", "router-enter", "begin-ALL_LOCAL_DATA", "keep-alive-stop",
                "legacy", "backup", "validation", "finalize-ALL_KNOWLEDGE_PENDING", "model-wipe",
                "complete-secret", "router-exit"),
            h.events
        )
        assertEquals(WipePhase.NONE, h.phase)
        assertEquals(1, h.keepAliveStops)
        assertEquals(1, h.modelWipes)
        assertEquals(1, h.secretCompletes)
        assertEquals(1, h.sessions.size)
        assertNull(h.completeStartupAndStart())
    }

    @Test
    fun secret_pending_restart_repeats_keep_alive_and_model_idempotently_with_unknown_counts() =
        runTest {
            val h = harness(WipePhase.SECRET_PENDING)

            assertEquals(
                WipeResult.Completed(
                    WipeIntent.ALL_LOCAL_DATA,
                    cleared = null,
                    capture = CaptureRecovery.LEFT_STOPPED
                ),
                h.coordinator.resumePending()
            )

            assertEquals(1, h.keepAliveStops)
            assertEquals(1, h.modelWipes)
            assertEquals(1, h.secretCompletes)
            assertEquals(0, h.legacyDeletes)
            assertEquals(0, h.backupDeletes)
            assertEquals(WipePhase.NONE, h.phase)
        }

    @Test
    fun model_checkpoint_failures_keep_secret_pending_and_map_stable_reason() = runTest {
        val cases = listOf(
            ModelWipeResult.MODEL_SNAPSHOT_FAILED to WipeFailure.MODEL_SNAPSHOT_FAILED,
            ModelWipeResult.SETTINGS_FAILED to WipeFailure.SETTINGS_FAILED,
            ModelWipeResult.KEYSTORE_FAILED to WipeFailure.KEYSTORE_FAILED
        )
        cases.forEach { (modelResult, expectedFailure) ->
            val h = harness(WipePhase.SECRET_PENDING).apply { this.modelResult = modelResult }

            assertEquals(
                WipeResult.Incomplete(WipeIntent.ALL_LOCAL_DATA, expectedFailure),
                h.coordinator.resumePending()
            )
            assertEquals(WipePhase.SECRET_PENDING, h.phase)
            assertEquals(1, h.keepAliveStops)
            assertEquals(0, h.secretCompletes)
        }
    }

    @Test
    fun full_wipe_checkpoint_failures_preserve_the_exact_durable_phase() = runTest {
        val keepAlive = harness(WipePhase.ALL_KNOWLEDGE_PENDING).apply {
            keepAliveFailure = true
        }
        assertEquals(
            WipeResult.Incomplete(WipeIntent.ALL_LOCAL_DATA, WipeFailure.RUNTIME_STOP_FAILED),
            keepAlive.coordinator.resumePending()
        )
        assertEquals(WipePhase.ALL_KNOWLEDGE_PENDING, keepAlive.phase)
        assertEquals(0, keepAlive.legacyDeletes)

        val knowledge = harness(WipePhase.ALL_KNOWLEDGE_PENDING).apply {
            knowledgeCompleteSucceeds = false
        }
        assertEquals(
            WipeResult.Incomplete(WipeIntent.ALL_LOCAL_DATA, WipeFailure.STORAGE_UNAVAILABLE),
            knowledge.coordinator.resumePending()
        )
        assertEquals(WipePhase.ALL_KNOWLEDGE_PENDING, knowledge.phase)
        assertEquals(0, knowledge.modelWipes)

        val secret = harness(WipePhase.SECRET_PENDING).apply {
            secretCompleteSucceeds = false
        }
        assertEquals(
            WipeResult.Incomplete(WipeIntent.ALL_LOCAL_DATA, WipeFailure.STORAGE_UNAVAILABLE),
            secret.coordinator.resumePending()
        )
        assertEquals(WipePhase.SECRET_PENDING, secret.phase)
        assertEquals(1, secret.modelWipes)
    }

    @Test
    fun knowledge_only_never_stops_keep_alive_or_touches_model_settings() = runTest {
        val h = harness()

        assertTrue(h.coordinator.clearKnowledgeAndHistory() is WipeResult.Completed)

        assertEquals(0, h.keepAliveStops)
        assertEquals(0, h.modelWipes)
        assertEquals(0, h.secretCompletes)
    }

    @Test
    fun ordinary_writers_racing_after_final_model_verification_cannot_contaminate_completed_full_wipe() =
        runTest {
            val prefs = MapSharedPreferences().apply {
                seed("enabled", true)
                seed("relationship", "must-clear")
            }
            val lock = ModelSettingsLock()
            val settings = AppSettings(prefs, lock)
            val durableLegacy = SharedPreferencesLegacySecrets(prefs, lock)
            val finalVerificationEntered = CountDownLatch(1)
            val releaseFinalVerification = CountDownLatch(1)
            var clearVerifications = 0
            val observedLegacy = object : LegacySecretPreferences by durableLegacy {
                override fun isClearedForWipe(): Boolean {
                    val result = durableLegacy.isClearedForWipe()
                    clearVerifications++
                    if (clearVerifications == 2) {
                        finalVerificationEntered.countDown()
                        check(releaseFinalVerification.await(5, TimeUnit.SECONDS))
                    }
                    return result
                }
            }
            val file = object : ModelSettingsFile {
                var bytes: ByteArray? = "old-ciphertext".toByteArray()
                override fun exists() = bytes != null
                override fun read() = bytes?.clone()
                override fun replace(content: ByteArray) { bytes = content.clone() }
                override fun restore(previous: ByteArray?): Boolean {
                    bytes = previous?.clone()
                    return true
                }
                override fun clearToTombstone(): Boolean {
                    bytes = CLEARED_BYTES.clone()
                    return true
                }
                override fun isExactTombstone() = bytes?.contentEquals(CLEARED_BYTES) == true
            }
            val store = AtomicModelSettingsStore(
                file,
                object : SecretCodec {
                    override fun seal(id: SecretId, plaintext: String) = plaintext
                    override fun open(id: SecretId, blob: String) = blob
                },
                StoredModelEndpointProvider(),
                lock,
                migrationComplete = { true },
                ioDispatcher = Dispatchers.Default
            )
            val h = harness(WipePhase.SECRET_PENDING).apply {
                modelWipeAction = {
                    store.clearForWipe(observedLegacy, deleteAlias = { true }, aliasExists = { false })
                }
            }
            val wipe = async(Dispatchers.Default) { h.coordinator.resumePending() }
            withContext(Dispatchers.IO) {
                check(finalVerificationEntered.await(5, TimeUnit.SECONDS))
            }
            val writersEntered = CountDownLatch(3)
            val enabled = async(Dispatchers.Default) {
                writersEntered.countDown()
                settings.writeCaptureEnabled(false)
            }
            val replacement = async(Dispatchers.Default) {
                writersEntered.countDown()
                settings.replace(AppSettingsDraft.Default)
            }
            val anchor = async(Dispatchers.Default) {
                writersEntered.countDown()
                settings.savePetAnchor(12, 34)
            }
            withContext(Dispatchers.IO) { check(writersEntered.await(5, TimeUnit.SECONDS)) }

            releaseFinalVerification.countDown()

            assertEquals(
                WipeResult.Completed(WipeIntent.ALL_LOCAL_DATA, null, CaptureRecovery.LEFT_STOPPED),
                wipe.await()
            )
            enabled.await()
            assertEquals(AppSettingsSaveResult.Failed, replacement.await())
            anchor.await()
            assertEquals(mapOf("secret_migration_version" to 1), prefs.all)
        }

    @Test
    fun cancellation_before_full_phase_commit_never_stops_keep_alive_or_touches_model() =
        runTest {
            val routerEntered = CompletableDeferred<Unit>()
            val releaseRouter = CompletableDeferred<Unit>()
            val h = harness().apply {
                beforeExclusive = {
                    routerEntered.complete(Unit)
                    releaseRouter.await()
                }
            }
            h.startCapture()
            val original = CancellationException("cancel full before pending")
            val request = async { h.coordinator.clearAllLocalData() }
            routerEntered.await()

            request.cancel(original)
            releaseRouter.complete(Unit)
            val outside = runCatching { request.await() }.exceptionOrNull()

            assertTrue(generateSequence(outside) { it.cause }.any { it === original })
            assertEquals(0, h.keepAliveStops)
            assertEquals(0, h.modelWipes)
            assertEquals(WipePhase.NONE, h.phase)
            assertEquals(2, h.sessions.size)
        }

    @Test
    fun all_request_first_recovers_old_knowledge_intent_then_starts_a_new_full_intent() = runTest {
        val h = harness(WipePhase.KNOWLEDGE_PENDING)

        assertEquals(
            WipeResult.Completed(WipeIntent.ALL_LOCAL_DATA, COUNTS, CaptureRecovery.LEFT_STOPPED),
            h.coordinator.clearAllLocalData()
        )

        assertEquals(2, h.legacyDeletes)
        assertEquals(2, h.backupDeletes)
        assertEquals(1, h.beginCalls)
        assertEquals(1, h.keepAliveStops)
        assertEquals(1, h.modelWipes)
        assertEquals(WipePhase.NONE, h.phase)
    }

    @Test
    fun cancellation_after_model_tombstone_recovers_non_cancellable_then_rethrows() = runTest {
        val completeEntered = CompletableDeferred<Unit>()
        val releaseComplete = CompletableDeferred<Unit>()
        val h = harness(WipePhase.SECRET_PENDING).apply {
            beforeSecretComplete = {
                if (secretCompletes == 1) {
                    completeEntered.complete(Unit)
                    releaseComplete.await()
                }
            }
        }
        val original = CancellationException("cancel after tombstone")
        val request = async { h.coordinator.resumePending() }
        completeEntered.await()

        request.cancel(original)
        releaseComplete.complete(Unit)
        val outside = runCatching { request.await() }.exceptionOrNull()

        assertTrue(generateSequence(outside) { it.cause }.any { it === original })
        assertEquals(WipePhase.NONE, h.phase)
        assertEquals(2, h.keepAliveStops)
        assertEquals(2, h.modelWipes)
        assertEquals(2, h.secretCompletes)
    }

    @Test
    fun future_unknown_phase_stops_business_but_deletes_nothing() = runTest {
        val h = harness().apply { rawPhase = "FUTURE_PHASE" }
        h.startCapture()

        assertEquals(
            WipeResult.Incomplete(intent = null, reason = WipeFailure.UNKNOWN_PHASE),
            h.coordinator.resumePending()
        )
        assertEquals(0, h.exclusiveCalls)
        assertEquals(0, h.legacyDeletes)
        assertEquals(0, h.backupDeletes)
        assertNull(h.fence.startEnabledIfReady())
    }

    @Test
    fun two_concurrent_knowledge_wipes_are_serialized() = runTest {
        val firstBegin = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val h = harness().apply {
            afterBegin = {
                if (beginCalls == 1) {
                    firstBegin.complete(Unit)
                    releaseFirst.await()
                }
            }
        }
        h.startCapture()
        val first = async { h.coordinator.clearKnowledgeAndHistory() }
        firstBegin.await()
        val second = async { h.coordinator.clearKnowledgeAndHistory() }
        yield()

        assertFalse(second.isCompleted)
        releaseFirst.complete(Unit)
        assertTrue(first.await() is WipeResult.Completed)
        assertTrue(second.await() is WipeResult.Completed)
        assertEquals(2, h.beginCalls)
        assertEquals(2, h.legacyDeletes)
        assertEquals(2, h.backupDeletes)
    }

    private fun TestScope.harness(
        initialPhase: WipePhase = WipePhase.NONE,
        stopFailure: Boolean = false,
        internalStopCancellation: Boolean = false
    ) = CoordinatorHarness(this, initialPhase, stopFailure, internalStopCancellation)

    private class CoordinatorHarness(
        scope: TestScope,
        initialPhase: WipePhase,
        private val stopFailure: Boolean,
        private val internalStopCancellation: Boolean
    ) {
        var phase = initialPhase
        var rawPhase: String = initialPhase.stored
        var beginFailure = false
        var beginCalls = 0
        var exclusiveCalls = 0
        var legacyDeletes = 0
        var backupDeletes = 0
        var validationDeletes = 0
        var knowledgeFinalizes = 0
        var keepAliveStops = 0
        var modelWipes = 0
        var secretCompletes = 0
        var modelResult = ModelWipeResult.CLEARED
        var modelWipeAction: suspend () -> ModelWipeResult = { modelResult }
        var legacyResult = OwnedDataDeleteResult.DELETED
        var backupResult = OwnedDataDeleteResult.DELETED
        var validationResult = OwnedDataDeleteResult.DELETED
        var keepAliveFailure = false
        var knowledgeCompleteSucceeds = true
        var secretCompleteSucceeds = true
        var beforeExclusive: suspend () -> Unit = {}
        var beforeStopComplete: suspend () -> Unit = {}
        var afterBegin: suspend () -> Unit = {}
        var beforeSecretComplete: suspend () -> Unit = {}
        val events = mutableListOf<String>()
        val sessions = mutableListOf<Session>()
        private val nextSession = AtomicInteger()
        private lateinit var registration: CaptureRegistration
        private val owner = Any()
        val fence = CaptureRuntimeFence<Session>(
            stopAndJoin = { session ->
                events += "stop"
                session.stopCalls++
                if (internalStopCancellation) {
                    throw CancellationException("stop implementation cancelled")
                }
                if (stopFailure) error("unproven stop")
                beforeStopComplete()
            },
            processScope = CoroutineScope(
                scope.backgroundScope.coroutineContext +
                    SupervisorJob(scope.backgroundScope.coroutineContext[Job])
            )
        )
        val coordinator = LocalDataWipeCoordinator(
            captureFence = fence,
            inspectPhase = { rawPhase },
            withExclusiveWipe = { block ->
                exclusiveCalls++
                beforeExclusive()
                events += "router-enter"
                try {
                    block(KbCounts(COUNTS.notes!!, COUNTS.contacts!!, COUNTS.chatLogs!!))
                } finally {
                    events += "router-exit"
                }
            },
            inspectStoragePhase = { rawPhase },
            previewCounts = { COUNTS },
            beginWipe = { intent, _ ->
                beginCalls++
                events += "begin-${intent.name}"
                if (beginFailure) error("begin failed")
                phase = intent.pendingPhase
                rawPhase = phase.stored
                afterBegin()
                RoomWipeBeginResult.Started(COUNTS)
            },
            completeKnowledgeLayer = { expected ->
                knowledgeFinalizes++
                events += "finalize-${expected.name}"
                if (!knowledgeCompleteSucceeds) {
                    RoomWipeFinishResult.PHASE_MISMATCH
                } else {
                    phase = if (expected == WipePhase.KNOWLEDGE_PENDING) WipePhase.NONE
                    else WipePhase.SECRET_PENDING
                    rawPhase = phase.stored
                    RoomWipeFinishResult.COMPLETED
                }
            },
            deleteLegacy = {
                legacyDeletes++
                events += "legacy"
                legacyResult
            },
            deleteBackup = {
                backupDeletes++
                events += "backup"
                backupResult
            },
            deleteDatabaseValidation = {
                validationDeletes++
                events += "validation"
                validationResult
            },
            keepAliveStop = {
                keepAliveStops++
                events += "keep-alive-stop"
                if (keepAliveFailure) error("keep alive stop failed")
            },
            wipeModel = {
                modelWipes++
                events += "model-wipe"
                modelWipeAction()
            },
            completeSecretLayer = {
                secretCompletes++
                events += "complete-secret"
                beforeSecretComplete()
                if (!secretCompleteSucceeds || phase != WipePhase.SECRET_PENDING) false else {
                    phase = WipePhase.NONE
                    rawPhase = phase.stored
                    true
                }
            }
        )

        suspend fun startCapture() {
            registration = fence.registerService(owner, enabled = { true }) {
                Session(nextSession.incrementAndGet()).also {
                    sessions += it
                    events += "factory-${it.id}"
                }
            }
            fence.completeStartupAndStart(registration)
            events.clear()
        }

        suspend fun completeStartupAndStart(): Session? =
            fence.completeStartupAndStart(registration)
    }

    private class Session(val id: Int) {
        var stopCalls = 0
    }

    private companion object {
        val COUNTS = LocalDataCounts(2, 3, 5, 7, 11, true)
    }
}
