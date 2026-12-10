package com.jev.probe

import com.jev.probe.capture.CaptureStartupRetryResult
import com.jev.probe.pet.memory.CaptureRecovery
import com.jev.probe.pet.memory.LocalDataCounts
import com.jev.probe.pet.memory.MigrationResult
import com.jev.probe.pet.memory.WipePreview
import com.jev.probe.pet.memory.WipeIntent
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.settings.SettingsLocalDataPresentation
import com.jev.probe.settings.SettingsMutationGate
import com.jev.probe.settings.SettingsSaveReport
import com.jev.probe.settings.SettingsSaveResult
import com.jev.probe.settings.runSettingsTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsActivityContractTest {
    @Test fun `runtime start failure never rewrites successful migration as unchanged data`() {
        listOf(
            MigrationResult.AlreadyRoom,
            MigrationResult.Migrated("manifest")
        ).forEach { migration ->
            assertEquals(
                "本地知识库已就绪，但助手启动失败，请稍后重试",
                knowledgeRetryFeedback(
                    CaptureStartupRetryResult(migration, runtimeStartFailed = true),
                    recoverableMigrationFailure = false
                )
            )
        }
    }

    @Test fun `startup resumes pending before model prepare and publishes ready settings`() = runTest {
        val events = mutableListOf<String>()
        val model = SettingsLocalDataPresentation.blankModelDraft()
        var loaded: Boolean? = null

        orchestrateSettingsStartup(
            resumePending = { events += "resume"; WipeResult.NoPendingWipe },
            prepareModel = { events += "prepare"; SecretMigrationResult.Ready(7) },
            currentModel = { events += "model"; model },
            currentApp = { events += "app"; AppSettingsDraft.Default },
            onLoaded = { actualModel, actualApp, cleared, feedback ->
                events += "loaded"
                assertEquals(model, actualModel)
                assertEquals(AppSettingsDraft.Default, actualApp)
                assertFalse(cleared)
                assertNull(feedback)
                loaded = true
            },
            onUnavailable = { error("unexpected unavailable") }
        )

        assertEquals(listOf("resume", "prepare", "model", "app", "loaded"), events)
        assertEquals(true, loaded)
    }

    @Test fun `cleared startup publishes blank defaults while incomplete recovery never prepares model`() = runTest {
        var prepareCalls = 0
        var loadedModel = SettingsLocalDataPresentation.blankModelDraft().copy(version = 99)
        var loadedApp = AppSettingsDraft.Default.copy(relationship = "stale")
        var cleared = false

        orchestrateSettingsStartup(
            resumePending = { WipeResult.NoPendingWipe },
            prepareModel = { prepareCalls++; SecretMigrationResult.Cleared },
            currentModel = { error("cleared must not read cached model") },
            currentApp = { error("cleared must not read stale app settings") },
            onLoaded = { model, app, isCleared, _ ->
                loadedModel = model
                loadedApp = app
                cleared = isCleared
            },
            onUnavailable = { error("unexpected unavailable") }
        )

        assertEquals(1, prepareCalls)
        assertEquals(SettingsLocalDataPresentation.blankModelDraft(), loadedModel)
        assertEquals(AppSettingsDraft.Default, loadedApp)
        assertTrue(cleared)

        var unavailable = ""
        orchestrateSettingsStartup(
            resumePending = {
                WipeResult.Incomplete(WipeIntent.ALL_LOCAL_DATA,
                    com.jev.probe.pet.memory.WipeFailure.STORAGE_UNAVAILABLE)
            },
            prepareModel = { prepareCalls++; error("must not prepare") },
            currentModel = { error("must not read") },
            currentApp = { error("must not read") },
            onLoaded = { _, _, _, _ -> error("must not load") },
            onUnavailable = { unavailable = it }
        )

        assertEquals(1, prepareCalls)
        assertEquals("清除尚未完成，已暂停相关功能，可重试", unavailable)
    }

    @Test fun `cleared save uses dedicated replacement and normal save uses only normal path`() = runTest {
        var normalCalls = 0
        var dedicatedCalls = 0
        var cleared: SettingsActivitySaveOutcome? = null
        var normal: SettingsActivitySaveOutcome? = null

        assertTrue(executeSettingsActivitySave(
            gate = SettingsMutationGate(),
            cleared = true,
            normalSave = { normalCalls++; error("normal path must stay unused") },
            dedicatedSave = { dedicatedCalls++; SettingsSaveResult.Saved(1) },
            onComplete = { cleared = it.getOrThrow() }
        ))
        assertTrue(executeSettingsActivitySave(
            gate = SettingsMutationGate(),
            cleared = false,
            normalSave = {
                normalCalls++
                SettingsSaveReport(SettingsSaveResult.Saved(2), AppSettingsSaveResult.Saved)
            },
            dedicatedSave = { dedicatedCalls++; error("dedicated path must stay unused") },
            onComplete = { normal = it.getOrThrow() }
        ))

        assertTrue(requireNotNull(cleared).reconfigured)
        assertFalse(requireNotNull(normal).reconfigured)
        assertEquals(1, normalCalls)
        assertEquals(1, dedicatedCalls)
    }

    @Test fun `knowledge and all targets invoke distinct coordinator paths and all requires two confirmations`() = runTest {
        val calls = mutableListOf<String>()
        val counts = LocalDataCounts(1, 2, 3, 4, 5, true)
        val knowledge = WipeResult.Completed(
            WipeIntent.KNOWLEDGE_AND_HISTORY, counts, CaptureRecovery.RESTARTED)
        val all = WipeResult.Completed(
            WipeIntent.ALL_LOCAL_DATA, counts, CaptureRecovery.LEFT_STOPPED)

        var knowledgeResult: WipeResult? = null
        assertTrue(executeSettingsActivityWipe(
            gate = SettingsMutationGate(),
            target = SettingsWipeTarget.KNOWLEDGE,
            preview = { calls += "preview"; WipePreview.Ready(counts) },
            confirm = { calls += "confirm:${it.title}"; true },
            resumePending = { calls += "resume"; WipeResult.NoPendingWipe },
            clearKnowledge = { calls += "knowledge"; knowledge },
            clearAll = { calls += "all"; all },
            onComplete = { knowledgeResult = it.getOrThrow() }
        ))

        assertEquals(knowledge, knowledgeResult)
        assertEquals(listOf("preview", "confirm:清空知识库与历史", "knowledge"), calls)

        calls.clear()
        var allResult: WipeResult? = null
        assertTrue(executeSettingsActivityWipe(
            gate = SettingsMutationGate(),
            target = SettingsWipeTarget.ALL,
            preview = { calls += "preview"; WipePreview.Ready(counts) },
            confirm = { calls += "confirm:${it.title}"; true },
            resumePending = { calls += "resume"; WipeResult.NoPendingWipe },
            clearKnowledge = { calls += "knowledge"; knowledge },
            clearAll = { calls += "all"; all },
            onComplete = { allResult = it.getOrThrow() }
        ))

        assertEquals(all, allResult)
        assertEquals(listOf("confirm:清空所有本地数据", "confirm:最后确认", "all"), calls)
    }

    @Test fun `four writers share one gate while read only connection work stays available and destroy fences late ui`() = runTest {
        val gate = SettingsMutationGate()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var lateFeedback = 0
        val active = async {
            executeSettingsActivityMigration(
                gate = gate,
                migrate = {
                    started.complete(Unit)
                    release.await()
                    CaptureStartupRetryResult(
                        MigrationResult.AlreadyRoom,
                        runtimeStartFailed = false
                    )
                },
                onComplete = { lateFeedback++ }
            )
        }
        started.await()

        assertFalse(executeSettingsActivitySave(
            gate = gate,
            cleared = false,
            normalSave = { error("blocked save must not run") },
            dedicatedSave = { error("blocked save must not run") },
            onComplete = { error("blocked save must not publish") }
        ))
        SettingsWipeTarget.entries.forEach { target ->
            assertFalse(executeSettingsActivityWipe(
                gate = gate,
                target = target,
                preview = { error("blocked wipe must not run") },
                confirm = { error("blocked wipe must not confirm") },
                resumePending = { error("blocked wipe must not resume") },
                clearKnowledge = { error("blocked wipe must not clear") },
                clearAll = { error("blocked wipe must not clear") },
                onComplete = { error("blocked wipe must not publish") }
            ))
        }

        var connectionFeedback = 0
        runSettingsTask(task = { "read-only" }, onComplete = { connectionFeedback++ })
        assertEquals(1, connectionFeedback)

        var scopeCancelled = false
        destroySettingsActivity(gate) { scopeCancelled = true }
        release.complete(Unit)
        assertTrue(active.await())

        assertTrue(scopeCancelled)
        assertEquals(0, lateFeedback)
        assertFalse(gate.isBusy)
    }

    @Test fun `all completion rebuilds blank settings and never publishes stale screen feedback`() {
        val all = WipeResult.Completed(
            WipeIntent.ALL_LOCAL_DATA,
            LocalDataCounts(9, 8, 7, 6, 5, true),
            CaptureRecovery.LEFT_STOPPED
        )
        var blankModel = SettingsLocalDataPresentation.blankModelDraft().copy(version = 42)
        var blankApp = AppSettingsDraft.Default.copy(relationship = "stale")
        var feedback = ""

        publishSettingsWipeResult(
            result = all,
            showBlank = { model, app, message ->
                blankModel = model
                blankApp = app
                feedback = message
            },
            showFeedback = { error("full clear must rebuild instead of updating stale screen") }
        )

        assertEquals(SettingsLocalDataPresentation.blankModelDraft(), blankModel)
        assertEquals(AppSettingsDraft.Default, blankApp)
        assertEquals(SettingsLocalDataPresentation.clearedSettingsFeedback, feedback)
    }
}
