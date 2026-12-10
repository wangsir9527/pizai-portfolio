package com.jev.probe.settings

import com.jev.probe.security.SecretCodec
import com.jev.probe.security.SecretId
import com.jev.probe.security.LegacySecretMigrator
import com.jev.probe.security.SecretMigrationResult
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.withLock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSettingsWipeTest {
    @Test
    fun `strict union accepts only the canonical cleared bytes or a complete settings snapshot`() {
        assertEquals(ModelSettingsDocument.Cleared, ModelSettingsJson.decodeDocument(CLEARED_BYTES))
        listOf(
            " {\"schemaVersion\":1,\"state\":\"CLEARED\"}",
            "{\"state\":\"CLEARED\",\"schemaVersion\":1}",
            "{\"schemaVersion\":1,\"state\":\"CLEARED\",\"extra\":true}",
            "{\"schemaVersion\":1,\"state\":\"CLEARED\",\"state\":\"CLEARED\"}"
        ).forEach { malformed ->
            assertTrue(runCatching {
                ModelSettingsJson.decodeDocument(malformed.toByteArray())
            }.isFailure)
        }

        val fixture = Fixture()
        fixture.seed()
        assertTrue(ModelSettingsJson.decodeDocument(fixture.file.bytes!!) is ModelSettingsDocument.Settings)
    }

    @Test
    fun `wipe deactivates provider before disk then clears prefs before deleting alias`() {
        val fixture = Fixture()
        fixture.seed()
        fixture.events.clear()
        fixture.file.beforeClear = {
            assertNull(fixture.provider.currentDraft())
            fixture.events += "file"
        }
        fixture.legacy.onClear = { fixture.events += "prefs" }
        fixture.deleteAlias = {
            fixture.events += "alias"
            fixture.aliasExists = false
            true
        }

        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })

        assertEquals(listOf("file", "prefs", "alias"), fixture.events)
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.aliasExists)
        assertTrue(fixture.lock.wipeBlocked)
        assertNull(fixture.provider.currentDraft())
    }

    @Test
    fun `uncertain prefs commit keeps alias and retry resumes from durable tombstone`() {
        val fixture = Fixture()
        fixture.seed()
        fixture.legacy.clearSucceeds = false

        assertEquals(ModelWipeResult.SETTINGS_FAILED, runBlocking { fixture.clear() })
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.aliasExists)
        assertEquals(0, fixture.aliasDeleteCalls)
        assertTrue(fixture.legacy.uncertain)

        fixture.legacy.clearSucceeds = true
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        assertFalse(fixture.legacy.uncertain)
        assertFalse(fixture.aliasExists)
        assertEquals(1, fixture.aliasDeleteCalls)
    }

    @Test
    fun `snapshot and alias checkpoint failures stay blocked and map to stable layers`() {
        val snapshot = Fixture().apply { seed(); file.failClear = true }
        assertEquals(ModelWipeResult.MODEL_SNAPSHOT_FAILED, runBlocking { snapshot.clear() })
        assertTrue(snapshot.aliasExists)
        assertEquals(0, snapshot.legacy.clearCalls)

        val alias = Fixture().apply {
            seed()
            deleteAlias = { aliasDeleteCalls++; false }
        }
        assertEquals(ModelWipeResult.KEYSTORE_FAILED, runBlocking { alias.clear() })
        assertArrayEquals(CLEARED_BYTES, alias.file.bytes)
        assertTrue(alias.legacy.cleared)
        assertTrue(alias.lock.wipeBlocked)
    }

    @Test
    fun `failed tombstone blocks model activation in the same and second store`() {
        val fixture = Fixture()
        fixture.seed()
        fixture.file.failClear = true
        assertEquals(ModelWipeResult.MODEL_SNAPSHOT_FAILED, runBlocking { fixture.clear() })
        assertNull(fixture.provider.currentDraft())

        val sameFailure = runCatching {
            fixture.lock.delegate.withLock { fixture.store.loadAndActivateLocked() }
        }.exceptionOrNull()
        assertTrue(sameFailure is ModelSettingsException)
        assertEquals(SettingsFailure.WIPE_IN_PROGRESS, (sameFailure as? ModelSettingsException)?.reason)
        assertNull(fixture.provider.currentDraft())

        val secondProvider = StoredModelEndpointProvider()
        val secondStore = AtomicModelSettingsStore(
            fixture.file,
            fixture.codec,
            secondProvider,
            fixture.lock,
            migrationComplete = { true },
            ioDispatcher = Dispatchers.Unconfined
        )
        val secondFailure = runCatching {
            fixture.lock.delegate.withLock { secondStore.loadAndActivateLocked() }
        }.exceptionOrNull()
        assertTrue(secondFailure is ModelSettingsException)
        assertEquals(SettingsFailure.WIPE_IN_PROGRESS, (secondFailure as? ModelSettingsException)?.reason)
        assertNull(secondProvider.currentDraft())
    }

    @Test
    fun `retry with an already missing alias overwrites residual ciphertext without decrypting it`() {
        val fixture = Fixture()
        fixture.seed()
        fixture.aliasExists = false
        fixture.codec.opens = 0

        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })

        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertEquals(0, fixture.codec.opens)
        assertFalse(fixture.aliasExists)
    }

    @Test
    fun `normal saves sharing the lock stay blocked and never seal or replace`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        val secondProvider = StoredModelEndpointProvider()
        val secondCodec = RecordingCodec()
        val secondStore = AtomicModelSettingsStore(
            fixture.file, secondCodec, secondProvider, fixture.lock,
            migrationComplete = { true }, ioDispatcher = Dispatchers.Unconfined)
        val writes = fixture.file.replaceCalls

        assertEquals(
            SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS),
            runBlocking { secondStore.replaceValidated(fixture.draft("new")) }
        )
        assertEquals(0, secondCodec.seals)
        assertEquals(writes, fixture.file.replaceCalls)
        assertTrue(fixture.aliasExists.not())
    }

    @Test
    fun `durable tombstone wins over marker zero and leftover plaintext after process rebuild`() {
        val fixture = Fixture()
        fixture.file.bytes = CLEARED_BYTES.clone()
        fixture.file.replaceCalls = 0
        val migrator = LegacySecretMigrator(
            fixture.legacy,
            fixture.store,
            fixture.lock,
            deleteAlias = fixture::cleanupAlias,
            aliasExists = { fixture.aliasExists },
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = runBlocking { migrator.migrateIfNeeded() }

        assertEquals(SecretMigrationResult.Cleared, result)
        assertTrue(fixture.lock.wipeBlocked)
        assertNull(fixture.provider.currentDraft())
        assertEquals(0, fixture.codec.seals)
        assertEquals(0, fixture.file.replaceCalls)
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.aliasExists)
    }

    @Test
    fun `migration marker without a snapshot is a storage failure not a cleared state`() {
        val fixture = Fixture()
        fixture.legacy.cleared = true
        val migrator = LegacySecretMigrator(
            fixture.legacy,
            fixture.store,
            fixture.lock,
            deleteAlias = fixture::cleanupAlias,
            aliasExists = { fixture.aliasExists },
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = runBlocking { migrator.migrateIfNeeded() }

        assertEquals(SecretMigrationResult.Failed(com.jev.probe.security.SecretFailure.STORAGE_FAILURE), result)
        assertFalse(fixture.lock.wipeBlocked)
        assertNull(fixture.provider.currentDraft())
        assertNull(fixture.file.bytes)
    }

    @Test
    fun `ordinary save during pre tombstone wipe is rejected without migration or app writes`() {
        val fixture = Fixture()
        fixture.seed()
        fixture.file.replaceCalls = 0
        fixture.codec.seals = 0
        fixture.lock.wipeBlocked = true
        var appWrites = 0
        val migrator = LegacySecretMigrator(
            fixture.legacy, fixture.store, fixture.lock,
            deleteAlias = fixture::cleanupAlias,
            aliasExists = { fixture.aliasExists },
            ioDispatcher = Dispatchers.Unconfined)
        val saver = SettingsSaver(
            migrate = migrator::migrateIfNeeded,
            modelSettings = fixture.store,
            appSettings = object : AppSettingsStore {
                override fun replace(draft: AppSettingsDraft): AppSettingsSaveResult {
                    appWrites++
                    return AppSettingsSaveResult.Saved
                }
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        val report = runBlocking { saver.save(fixture.draft("new"), AppSettingsDraft.Default) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS), report.model)
        assertEquals(AppSettingsSaveResult.Failed, report.app)
        assertEquals(0, appWrites)
        assertEquals(0, fixture.file.replaceCalls)
        assertEquals(0, fixture.codec.seals)
        assertEquals(0, fixture.legacy.commitCalls)
        assertNull(fixture.provider.currentDraft())
    }

    @Test
    fun `dedicated replacement proves cleared state and notifies exactly once after releasing lock`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        var callbacks = 0

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = fixture::cleanupAlias,
                aliasExists = { fixture.aliasExists }
            ) {
                assertFalse(fixture.lock.delegate.isLocked)
                callbacks++
            }
        }

        assertTrue(result is SettingsSaveResult.Saved)
        assertEquals(1, callbacks)
        assertFalse(fixture.lock.wipeBlocked)
        assertTrue(fixture.legacy.appConfigured)
        assertEquals("fresh", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
        assertTrue(ModelSettingsJson.decodeDocument(fixture.file.bytes!!) is ModelSettingsDocument.Settings)
    }

    @Test
    fun `dedicated replacement commits app settings while the model file is still the exact tombstone`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        var sawExactTombstone = false
        var callbacks = 0
        fixture.legacy.beforeAppReplace = {
            sawExactTombstone = fixture.file.isExactTombstone()
        }

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = fixture::cleanupAlias,
                aliasExists = { fixture.aliasExists }
            ) { callbacks++ }
        }

        assertTrue(result is SettingsSaveResult.Saved)
        assertTrue(sawExactTombstone)
        assertEquals(1, callbacks)
    }

    @Test
    fun `process rebuild before reconfigure keeps the durable cleared checkpoint blocked`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })

        val restarted = fixture.restart()
        assertEquals(SecretMigrationResult.Cleared, runBlocking { restarted.migrator.migrateIfNeeded() })

        assertTrue(restarted.lock.wipeBlocked)
        assertNull(restarted.provider.currentDraft())
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.aliasExists)
    }

    @Test
    fun `process rebuild at the app committed model tombstone checkpoint canonicalizes back to cleared`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.legacy.afterAppReplace = { throw SimulatedProcessDeath() }

        val crash = runCatching {
            runBlocking {
                fixture.store.replaceClearedWithValidatedSettings(
                    fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                    cleanupAlias = fixture::cleanupAlias,
                    aliasExists = { fixture.aliasExists }
                ) { throw AssertionError("callback before both durable layers") }
            }
        }.exceptionOrNull()

        assertTrue(crash is SimulatedProcessDeath)
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.appConfigured)

        val restarted = fixture.restart()
        assertEquals(SecretMigrationResult.Cleared, runBlocking { restarted.migrator.migrateIfNeeded() })
        assertTrue(restarted.lock.wipeBlocked)
        assertNull(restarted.provider.currentDraft())
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.legacy.appConfigured)
        assertFalse(fixture.aliasExists)
    }

    @Test
    fun `process rebuild at the sealed alias model tombstone checkpoint clears every layer`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.codec.afterSeal = { throw SimulatedProcessDeath() }

        val crash = runCatching {
            runBlocking {
                fixture.store.replaceClearedWithValidatedSettings(
                    fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                    cleanupAlias = fixture::cleanupAlias,
                    aliasExists = { fixture.aliasExists }
                ) { throw AssertionError("callback before both durable layers") }
            }
        }.exceptionOrNull()

        assertTrue(crash is SimulatedProcessDeath)
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.appConfigured)
        assertTrue(fixture.aliasExists)

        fixture.codec.afterSeal = {}
        val restarted = fixture.restart()
        assertEquals(SecretMigrationResult.Cleared, runBlocking { restarted.migrator.migrateIfNeeded() })
        assertTrue(restarted.lock.wipeBlocked)
        assertNull(restarted.provider.currentDraft())
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.legacy.appConfigured)
        assertFalse(fixture.aliasExists)
    }

    @Test
    fun `process rebuild after atomic model replace verifies both durable layers as ready`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.file.afterSettingsReplace = { throw SimulatedProcessDeath() }

        val crash = runCatching {
            runBlocking {
                fixture.store.replaceClearedWithValidatedSettings(
                    fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                    cleanupAlias = fixture::cleanupAlias,
                    aliasExists = { fixture.aliasExists }
                ) { throw AssertionError("callback before model readback") }
            }
        }.exceptionOrNull()

        assertTrue(crash is SimulatedProcessDeath)
        assertTrue(ModelSettingsJson.decodeDocument(fixture.file.bytes!!) is ModelSettingsDocument.Settings)
        assertTrue(fixture.legacy.appConfigured)

        fixture.file.afterSettingsReplace = {}
        val restarted = fixture.restart()
        assertEquals(SecretMigrationResult.Ready(1), runBlocking { restarted.migrator.migrateIfNeeded() })
        assertFalse(restarted.lock.wipeBlocked)
        assertEquals("fresh", restarted.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
        assertTrue(fixture.aliasExists)
    }

    @Test
    fun `process rebuild after both layers commit but before callback returns is ready`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        var callbacks = 0

        val crash = runCatching {
            runBlocking {
                fixture.store.replaceClearedWithValidatedSettings(
                    fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                    cleanupAlias = fixture::cleanupAlias,
                    aliasExists = { fixture.aliasExists }
                ) {
                    callbacks++
                    throw SimulatedProcessDeath()
                }
            }
        }.exceptionOrNull()

        assertTrue(crash is SimulatedProcessDeath)
        assertEquals(1, callbacks)
        assertTrue(ModelSettingsJson.decodeDocument(fixture.file.bytes!!) is ModelSettingsDocument.Settings)
        assertTrue(fixture.legacy.appConfigured)

        val restarted = fixture.restart()
        assertEquals(SecretMigrationResult.Ready(1), runBlocking { restarted.migrator.migrateIfNeeded() })
        assertEquals("fresh", restarted.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
    }

    @Test
    fun `tombstone recovery cleanup failure stays blocked and reports recovery required`() {
        val fixture = Fixture()
        fixture.file.bytes = CLEARED_BYTES.clone()
        fixture.aliasExists = true
        val restartedProvider = StoredModelEndpointProvider()
        val restartedLock = ModelSettingsLock()
        val restartedStore = AtomicModelSettingsStore(
            fixture.file, fixture.codec, restartedProvider, restartedLock,
            migrationComplete = { true }, ioDispatcher = Dispatchers.Unconfined)
        val migrator = LegacySecretMigrator(
            fixture.legacy, restartedStore, restartedLock,
            deleteAlias = { true }, aliasExists = { true },
            ioDispatcher = Dispatchers.Unconfined)

        val result = runBlocking { migrator.migrateIfNeeded() }

        assertEquals(SecretMigrationResult.Failed(
            com.jev.probe.security.SecretFailure.RECOVERY_REQUIRED), result)
        assertTrue(restartedLock.wipeBlocked)
        assertNull(restartedProvider.currentDraft())
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.cleared)
    }

    @Test
    fun `dedicated replacement reconstructs the in memory block from durable cleared proof`() {
        val fixture = Fixture()
        fixture.file.bytes = CLEARED_BYTES.clone()
        fixture.legacy.cleared = true
        assertFalse(fixture.lock.wipeBlocked)
        var callbacks = 0

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = fixture::cleanupAlias,
                aliasExists = { fixture.aliasExists }
            ) { callbacks++ }
        }

        assertTrue(result is SettingsSaveResult.Saved)
        assertFalse(fixture.lock.wipeBlocked)
        assertTrue(fixture.legacy.appConfigured)
        assertEquals(1, callbacks)
        assertEquals("fresh", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
    }

    @Test
    fun `dedicated replacement requires judge key but preserves blank reply and vision compatibility`() {
        val missingJudge = Fixture()
        missingJudge.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { missingJudge.clear() })
        var rejectedCallbacks = 0

        val rejected = runBlocking {
            missingJudge.store.replaceClearedWithValidatedSettings(
                missingJudge.draft(""), AppSettingsDraft.Default, missingJudge.legacy,
                cleanupAlias = missingJudge::cleanupAlias,
                aliasExists = { missingJudge.aliasExists }
            ) { rejectedCallbacks++ }
        }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.INVALID_KEYS), rejected)
        assertArrayEquals(CLEARED_BYTES, missingJudge.file.bytes)
        assertTrue(missingJudge.lock.wipeBlocked)
        assertNull(missingJudge.provider.currentDraft())
        assertEquals(0, rejectedCallbacks)

        val compatible = Fixture()
        compatible.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { compatible.clear() })
        val compatibleDraft = compatible.draft("judge").copy(
            keys = mapOf(
                SecretId.JUDGE_API_KEY to "judge",
                SecretId.REPLY_API_KEY to "",
                SecretId.VISION_API_KEY to ""
            )
        )
        var acceptedCallbacks = 0

        val accepted = runBlocking {
            compatible.store.replaceClearedWithValidatedSettings(
                compatibleDraft, AppSettingsDraft.Default, compatible.legacy,
                cleanupAlias = compatible::cleanupAlias,
                aliasExists = { compatible.aliasExists }
            ) { acceptedCallbacks++ }
        }

        assertTrue(accepted is SettingsSaveResult.Saved)
        assertEquals(1, acceptedCallbacks)
        assertFalse(compatible.lock.wipeBlocked)
    }

    @Test
    fun `failed dedicated replacement restores tombstone deactivates provider and cleans alias`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.file.failAfterWrite = true
        var callbacks = 0

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = fixture::cleanupAlias,
                aliasExists = { fixture.aliasExists }
            ) { callbacks++ }
        }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.VERIFICATION_FAILED), result)
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertNull(fixture.provider.currentDraft())
        assertTrue(fixture.lock.wipeBlocked)
        assertFalse(fixture.aliasExists)
        assertEquals(0, callbacks)
    }

    @Test
    fun `final app settings verification failure restores the exact cleared state`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.legacy.throwOnConfiguredCheck = 2
        var callbacks = 0

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = fixture::cleanupAlias,
                aliasExists = { fixture.aliasExists }
            ) { callbacks++ }
        }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.VERIFICATION_FAILED), result)
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.aliasExists)
        assertNull(fixture.provider.currentDraft())
        assertTrue(fixture.lock.wipeBlocked)
        assertEquals(0, callbacks)
    }

    @Test
    fun `callback failure or cancellation cannot report the durable configuration as unsaved`() {
        listOf<Throwable>(IOException("callback"), CancellationException("callback cancelled"))
            .forEach { callbackFailure ->
                val fixture = Fixture()
                fixture.seed()
                assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
                var callbacks = 0

                val result = runBlocking {
                    fixture.store.replaceClearedWithValidatedSettings(
                        fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                        cleanupAlias = fixture::cleanupAlias,
                        aliasExists = { fixture.aliasExists }
                    ) {
                        callbacks++
                        throw callbackFailure
                    }
                }

                assertTrue(result is SettingsSaveResult.Saved)
                assertEquals(1, callbacks)
                assertFalse(fixture.lock.wipeBlocked)
                assertEquals("fresh", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
                assertTrue(ModelSettingsJson.decodeDocument(fixture.file.bytes!!) is ModelSettingsDocument.Settings)
            }
    }

    @Test
    fun `app settings commit failure rolls every layer back before callback`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.legacy.appReplaceSucceeds = false
        var callbacks = 0

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = fixture::cleanupAlias,
                aliasExists = { fixture.aliasExists }
            ) { callbacks++ }
        }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.STORAGE_FAILURE), result)
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
        assertTrue(fixture.legacy.cleared)
        assertFalse(fixture.legacy.appConfigured)
        assertFalse(fixture.aliasExists)
        assertNull(fixture.provider.currentDraft())
        assertTrue(fixture.lock.wipeBlocked)
        assertEquals(0, callbacks)
    }

    @Test
    fun `alias cleanup that still contains the exact alias returns recovery required`() {
        val fixture = Fixture()
        fixture.seed()
        assertEquals(ModelWipeResult.CLEARED, runBlocking { fixture.clear() })
        fixture.legacy.appReplaceSucceeds = false

        val result = runBlocking {
            fixture.store.replaceClearedWithValidatedSettings(
                fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                cleanupAlias = { true },
                aliasExists = { true }
            ) { error("must not notify") }
        }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED), result)
        assertTrue(fixture.lock.wipeBlocked)
        assertNull(fixture.provider.currentDraft())
        assertArrayEquals(CLEARED_BYTES, fixture.file.bytes)
    }

    @Test
    fun `caller cancellation after durable reconfigure starts cannot skip the one fence callback`() =
        runBlocking {
            val fixture = Fixture()
            fixture.seed()
            assertEquals(ModelWipeResult.CLEARED, fixture.clear())
            val callbackEntered = CompletableDeferred<Unit>()
            val releaseCallback = CompletableDeferred<Unit>()
            var callbacks = 0
            val request = async(Dispatchers.Default) {
                fixture.store.replaceClearedWithValidatedSettings(
                    fixture.draft("fresh"), AppSettingsDraft.Default, fixture.legacy,
                    cleanupAlias = fixture::cleanupAlias,
                    aliasExists = { fixture.aliasExists }
                ) {
                    callbackEntered.complete(Unit)
                    releaseCallback.await()
                    callbacks++
                }
            }
            callbackEntered.await()

            request.cancel(CancellationException("UI destroyed"))
            releaseCallback.complete(Unit)
            runCatching { request.await() }

            assertEquals(1, callbacks)
            assertFalse(fixture.lock.wipeBlocked)
            assertTrue(fixture.legacy.appConfigured)
            assertEquals("fresh", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
        }

    private class Fixture {
        val file = FakeFile()
        val provider = StoredModelEndpointProvider()
        val lock = ModelSettingsLock()
        val codec = RecordingCodec { aliasExists = true }
        val legacy = FakeLegacy()
        var aliasExists = true
        var aliasDeleteCalls = 0
        var deleteAlias: () -> Boolean = {
            aliasDeleteCalls++
            aliasExists = false
            true
        }
        val events = mutableListOf<String>()
        val store = AtomicModelSettingsStore(
            file, codec, provider, lock,
            migrationComplete = { true }, ioDispatcher = Dispatchers.Unconfined)

        fun seed() {
            assertTrue(runBlocking { store.replaceValidated(draft()) } is SettingsSaveResult.Saved)
            aliasExists = true
        }

        suspend fun clear(): ModelWipeResult = store.clearForWipe(
            legacy = legacy,
            deleteAlias = deleteAlias,
            aliasExists = { aliasExists }
        )

        fun cleanupAlias(): Boolean {
            aliasDeleteCalls++
            aliasExists = false
            return true
        }

        fun restart(): Restarted {
            val restartedProvider = StoredModelEndpointProvider()
            val restartedLock = ModelSettingsLock()
            val restartedStore = AtomicModelSettingsStore(
                file, codec, restartedProvider, restartedLock,
                migrationComplete = { true }, ioDispatcher = Dispatchers.Unconfined)
            return Restarted(
                restartedProvider,
                restartedLock,
                LegacySecretMigrator(
                    legacy, restartedStore, restartedLock,
                    deleteAlias = ::cleanupAlias,
                    aliasExists = { aliasExists },
                    ioDispatcher = Dispatchers.Unconfined)
            )
        }

        fun draft(judge: String = "judge") = SettingsDraft(
            judge = EndpointSettings("openrouter", "https://judge.example", "judge-model"),
            reply = EndpointSettings("openai", "https://reply.example/v1", "reply-model"),
            vision = EndpointSettings("openai", "https://vision.example/v1", "vision-model"),
            keys = mapOf(
                SecretId.JUDGE_API_KEY to judge,
                SecretId.REPLY_API_KEY to "reply",
                SecretId.VISION_API_KEY to "vision"
            )
        )
    }

    private class FakeFile : ModelSettingsFile {
        var bytes: ByteArray? = null
        var failClear = false
        var failAfterWrite = false
        var postWriteReadFailures = 0
        var replaceCalls = 0
        var beforeClear: () -> Unit = {}
        var afterSettingsReplace: () -> Unit = {}
        override fun exists() = bytes != null
        override fun read(): ByteArray? {
            if (postWriteReadFailures > 0) {
                postWriteReadFailures--
                throw IOException("readback")
            }
            return bytes?.clone()
        }
        override fun replace(content: ByteArray) {
            replaceCalls++
            bytes = content.clone()
            if (failAfterWrite && !content.contentEquals(CLEARED_BYTES)) {
                failAfterWrite = false
                postWriteReadFailures = 1
            }
            if (!content.contentEquals(CLEARED_BYTES)) afterSettingsReplace()
        }
        override fun restore(previous: ByteArray?): Boolean {
            bytes = previous?.clone()
            return when {
                bytes == null || previous == null -> bytes == null && previous == null
                else -> bytes!!.contentEquals(previous)
            }
        }
        override fun clearToTombstone(): Boolean {
            beforeClear()
            if (failClear) return false
            bytes = CLEARED_BYTES.clone()
            return true
        }
        override fun isExactTombstone(): Boolean = bytes?.contentEquals(CLEARED_BYTES) == true
    }

    private class FakeLegacy : LegacySecretPreferences {
        var clearSucceeds = true
        var clearCalls = 0
        var cleared = false
            set(value) {
                field = value
                if (value) migrationVersion = 1
            }
        var migrationVersion = 0
        var uncertain = false
        var commitCalls = 0
        var appReplaceSucceeds = true
        var appConfigured = false
        var onClear: () -> Unit = {}
        var beforeAppReplace: () -> Unit = {}
        var afterAppReplace: () -> Unit = {}
        var configuredChecks = 0
        var throwOnConfiguredCheck: Int? = null
        override fun snapshot() = LegacyModelSnapshot(
            migrationVersion = migrationVersion,
            openRouterKey = if (cleared) "" else "legacy",
            judgeKey = if (cleared) "" else "judge",
            replyKey = if (cleared) "" else "reply",
            visionKey = if (cleared) "" else "vision",
            judge = EndpointSettings("openrouter", "https://judge.example", "judge-model"),
            reply = EndpointSettings("openai", "https://reply.example/v1", "reply-model"),
            vision = EndpointSettings("openai", "https://vision.example/v1", "vision-model")
        )
        override fun commitUncertain() = uncertain
        override fun compareAndCommitMigration(expected: LegacyModelSnapshot): LegacyCommitResult {
            commitCalls++
            return LegacyCommitResult.COMMITTED
        }
        override fun clearForWipe(): Boolean {
            clearCalls++
            onClear()
            if (!clearSucceeds) {
                uncertain = true
                return false
            }
            cleared = true
            appConfigured = false
            uncertain = false
            return true
        }
        override fun isClearedForWipe() = cleared && !uncertain
        override fun replaceAppSettingsForReconfigure(draft: AppSettingsDraft): Boolean {
            beforeAppReplace()
            cleared = false
            appConfigured = true
            if (!appReplaceSucceeds) {
                uncertain = true
                return false
            }
            afterAppReplace()
            return true
        }
        override fun isConfiguredAfterWipe(draft: AppSettingsDraft): Boolean {
            configuredChecks++
            if (configuredChecks == throwOnConfiguredCheck) throw IOException("configured readback")
            return appConfigured && !uncertain
        }
    }

    private class RecordingCodec(private val onSeal: () -> Unit = {}) : SecretCodec {
        var seals = 0
        var opens = 0
        var afterSeal: () -> Unit = {}
        override fun seal(id: SecretId, plaintext: String): String {
            seals++
            onSeal()
            afterSeal()
            return "${id.name}:$plaintext"
        }
        override fun open(id: SecretId, blob: String): String {
            opens++
            return blob.substringAfter(':')
        }
    }

    private data class Restarted(
        val provider: StoredModelEndpointProvider,
        val lock: ModelSettingsLock,
        val migrator: LegacySecretMigrator
    )

    private class SimulatedProcessDeath : Error()
}
