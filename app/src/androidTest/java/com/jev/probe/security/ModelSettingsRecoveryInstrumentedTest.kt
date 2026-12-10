package com.jev.probe.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.settings.AndroidModelSettingsFile
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.settings.AtomicModelSettingsStore
import com.jev.probe.settings.CLEARED_BYTES
import com.jev.probe.settings.EndpointSettings
import com.jev.probe.settings.ModelSettingsLock
import com.jev.probe.settings.ModelSettingsLockRegistry
import com.jev.probe.settings.ModelWipeResult
import com.jev.probe.settings.SettingsDraft
import com.jev.probe.settings.SettingsSaveResult
import com.jev.probe.settings.StoredModelEndpointProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelSettingsRecoveryInstrumentedTest {
    private lateinit var context: Context
    private lateinit var prefsName: String
    private lateinit var directory: File
    private lateinit var snapshot: File
    private lateinit var alias: String
    private lateinit var lock: ModelSettingsLock

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val id = UUID.randomUUID().toString()
        prefsName = "pet_model_settings_test_$id"
        directory = File(context.noBackupFilesDir, "pet_model_settings_test_$id").apply { mkdirs() }
        snapshot = File(directory, "settings")
        alias = "pet_model_secrets_test_$id"
        lock = ModelSettingsLock()
        seedLegacy()
    }

    @After fun tearDown() {
        AndroidKeystoreSecretCodec(alias).deleteAliasForTest()
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        check(directory.canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
        directory.deleteRecursively()
    }

    @Test fun realAtomicFileAndSharedPreferencesSupportTwoStoreMigrationAndSaveInstances() = runBlocking {
        val first = fixture()
        val second = fixture()

        val migratedA = async(Dispatchers.Default) { first.migrator.migrateIfNeeded() }
        val migratedB = async(Dispatchers.Default) { second.migrator.migrateIfNeeded() }
        assertTrue(migratedA.await() is SecretMigrationResult.Ready)
        assertTrue(migratedB.await() is SecretMigrationResult.Ready)

        val saveA = async(Dispatchers.Default) { first.store.replaceValidated(first.draft("first")) }
        val saveB = async(Dispatchers.Default) { second.store.replaceValidated(second.draft("second")) }
        assertTrue(saveA.await() is SettingsSaveResult.Saved)
        assertTrue(saveB.await() is SettingsSaveResult.Saved)
        val rebuilt = fixture()
        assertTrue(rebuilt.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        assertTrue(rebuilt.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY)
            in setOf("first", "second"))
    }

    @Test fun emptyFirstRunThenNonEmptyModelSaveSurvivesRuntimeRebuild() = runBlocking {
        // All files, preferences and aliases belong to this isolated UUID fixture.
        assertTrue(rawPrefs().edit().putString("judge_key", "")
            .putString("reply_key", "").putString("vision_key", "").commit())
        val first = fixture()
        assertTrue(first.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        val draft = first.draft("diagnostic-judge").copy(keys = mapOf(
            SecretId.JUDGE_API_KEY to "diagnostic-judge",
            SecretId.REPLY_API_KEY to "diagnostic-reply",
            SecretId.VISION_API_KEY to ""))

        assertTrue("Non-empty keys must be saved after an empty first-run migration",
            first.store.replaceValidated(draft) is SettingsSaveResult.Saved)

        val rebuilt = fixture()
        assertTrue(rebuilt.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        assertEquals(draft.keys, rebuilt.provider.currentDraft()!!.keys)
    }

    @Test fun completedMarkerNeverFallsBackAfterAliasLoss() = runBlocking {
        val migrated = fixture()
        assertTrue(migrated.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        assertFalse(rawPrefs().contains("judge_key"))

        migrated.codec.deleteAliasForTest()
        val missingAlias = fixture()
        assertEquals(SecretMigrationResult.Failed(SecretFailure.KEY_UNAVAILABLE),
            missingAlias.migrator.migrateIfNeeded())
        assertNull(missingAlias.provider.currentDraft())
        assertFalse(rawPrefs().contains("judge_key"))
    }

    @Test fun completedMarkerNeverFallsBackAfterCiphertextDamage() = runBlocking {
        val damaged = fixture()
        assertTrue(damaged.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        val file = AndroidModelSettingsFile(snapshot)
        val bytes = file.read()!!
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.replace(bytes)
        val rebuilt = fixture()
        assertTrue(rebuilt.migrator.migrateIfNeeded() is SecretMigrationResult.Failed)
        assertNull(rebuilt.provider.currentDraft())
        assertFalse(rawPrefs().contains("judge_key"))
    }

    @Test fun processFixtureRebuildLoadsOnlyTheVerifiedCanonicalSnapshot() = runBlocking {
        val first = fixture()
        assertTrue(first.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)

        val rebuilt = fixture()
        assertTrue(rebuilt.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        assertEquals("judge", rebuilt.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
    }

    @Test fun falseCommitAfterMemoryMutationFencesEveryFixtureInThisProcess() = runBlocking {
        val falseAfterApply = LegacyCommitter { editor -> editor.apply(); false }
        val first = fixture(falseAfterApply)

        assertEquals(SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED),
            first.migrator.migrateIfNeeded())
        assertNull(first.provider.currentDraft())

        val rebuilt = fixture()
        assertEquals(SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED),
            rebuilt.migrator.migrateIfNeeded())
        assertNull(rebuilt.provider.currentDraft())
    }

    @Test fun realAtomicFilePrefsAndTestAliasClearAtExactEntriesOnly() = runBlocking {
        val migrated = fixture()
        assertTrue(migrated.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        val keep = File(snapshot.path + ".keep").apply { writeBytes("neighbor".toByteArray()) }
        File(snapshot.path + ".new").writeBytes("stale-new".toByteArray())
        File(snapshot.path + ".bak").writeBytes("stale-bak".toByteArray())
        val keepBefore = keep.readBytes()
        assertTrue(migrated.codec.configuredAliasExists())

        val result = migrated.store.clearForWipe(
            legacy = migrated.legacy,
            deleteAlias = migrated.codec::deleteConfiguredAliasForWipe,
            aliasExists = migrated.codec::configuredAliasExists
        )

        assertEquals(ModelWipeResult.CLEARED, result)
        assertArrayEquals(CLEARED_BYTES, snapshot.readBytes())
        assertFalse(File(snapshot.path + ".new").exists())
        assertFalse(File(snapshot.path + ".bak").exists())
        assertArrayEquals(keepBefore, keep.readBytes())
        assertEquals(mapOf("secret_migration_version" to 1), rawPrefs().all)
        assertFalse(migrated.codec.configuredAliasExists())
        assertNull(migrated.provider.currentDraft())
    }

    @Test fun processRebuildTreatsDurableTombstoneAsClearedBeforePrefsCheckpoint() = runBlocking {
        assertTrue(AndroidModelSettingsFile(snapshot).clearToTombstone())
        assertEquals(0, rawPrefs().getInt("secret_migration_version", 0))
        assertEquals("judge", rawPrefs().getString("judge_key", null))
        val rebuilt = fixture()

        assertEquals(SecretMigrationResult.Cleared, rebuilt.migrator.migrateIfNeeded())

        assertNull(rebuilt.provider.currentDraft())
        assertFalse(rebuilt.codec.configuredAliasExists())
        assertEquals(mapOf("secret_migration_version" to 1), rawPrefs().all)
    }

    @Test fun uncertainPrefsClearNeverDeletesAliasAndCanRetryFromTombstone() = runBlocking {
        val migrated = fixture()
        assertTrue(migrated.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        seedLegacy()
        val uncertainLegacy = SharedPreferencesLegacySecrets(
            rawPrefs(), lock, LegacyCommitter { editor -> editor.apply(); false })

        assertEquals(
            ModelWipeResult.SETTINGS_FAILED,
            migrated.store.clearForWipe(
                uncertainLegacy,
                migrated.codec::deleteConfiguredAliasForWipe,
                migrated.codec::configuredAliasExists
            )
        )
        assertTrue(migrated.codec.configuredAliasExists())
        assertArrayEquals(CLEARED_BYTES, snapshot.readBytes())

        val durableLegacy = SharedPreferencesLegacySecrets(rawPrefs(), lock)
        assertEquals(
            ModelWipeResult.CLEARED,
            migrated.store.clearForWipe(
                durableLegacy,
                migrated.codec::deleteConfiguredAliasForWipe,
                migrated.codec::configuredAliasExists
            )
        )
        assertFalse(migrated.codec.configuredAliasExists())
        assertEquals(mapOf("secret_migration_version" to 1), rawPrefs().all)
    }

    @Test fun dedicatedReconfigureCommitsModelAndAppBeforeOneCallback() = runBlocking {
        val migrated = fixture()
        assertTrue(migrated.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        assertEquals(
            ModelWipeResult.CLEARED,
            migrated.store.clearForWipe(
                migrated.legacy,
                migrated.codec::deleteConfiguredAliasForWipe,
                migrated.codec::configuredAliasExists
            )
        )
        lock = ModelSettingsLock()
        var appCommitObserved = false
        val rebuilt = fixture(LegacyCommitter { editor ->
            editor.commit().also { committed ->
                if (committed) {
                    appCommitObserved = true
                    assertTrue(AndroidModelSettingsFile(snapshot).isExactTombstone())
                }
            }
        })
        var callbacks = 0

        val result = rebuilt.store.replaceClearedWithValidatedSettings(
            rebuilt.draft("fresh"),
            AppSettingsDraft.Default,
            rebuilt.legacy,
            rebuilt.codec::deleteConfiguredAliasForWipe,
            rebuilt.codec::configuredAliasExists
        ) { callbacks++ }

        assertTrue(result is SettingsSaveResult.Saved)
        assertTrue(appCommitObserved)
        assertEquals(1, callbacks)
        assertEquals("fresh", rebuilt.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
        assertTrue(rebuilt.codec.configuredAliasExists())
        assertTrue(rebuilt.legacy.isConfiguredAfterWipe(AppSettingsDraft.Default))
        assertFalse(AndroidModelSettingsFile(snapshot).isExactTombstone())
    }

    @Test fun processRebuildAfterAppCheckpointCanonicalizesPrefsBackToCleared() = runBlocking {
        val migrated = fixture()
        assertTrue(migrated.migrator.migrateIfNeeded() is SecretMigrationResult.Ready)
        assertEquals(
            ModelWipeResult.CLEARED,
            migrated.store.clearForWipe(
                migrated.legacy,
                migrated.codec::deleteConfiguredAliasForWipe,
                migrated.codec::configuredAliasExists
            )
        )
        assertTrue(migrated.legacy.replaceAppSettingsForReconfigure(AppSettingsDraft.Default))
        assertTrue(AndroidModelSettingsFile(snapshot).isExactTombstone())

        lock = ModelSettingsLock()
        val rebuilt = fixture()
        assertEquals(SecretMigrationResult.Cleared, rebuilt.migrator.migrateIfNeeded())

        assertTrue(lock.wipeBlocked)
        assertNull(rebuilt.provider.currentDraft())
        assertEquals(mapOf("secret_migration_version" to 1), rawPrefs().all)
        assertFalse(rebuilt.codec.configuredAliasExists())
    }

    @Test fun contextAppSettingsUsesTheProcessModelWipeLock() {
        val appPrefs = context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
        val registryLock = ModelSettingsLockRegistry.forContext(context)
        try {
            assertTrue(appPrefs.edit().clear().putInt("secret_migration_version", 1).commit())
            registryLock.wipeBlocked = true
            val settings = AppSettings(context)

            settings.writeCaptureEnabled(false)
            assertEquals(AppSettingsSaveResult.Failed, settings.replace(AppSettingsDraft.Default))
            settings.savePetAnchor(12, 34)

            assertEquals(mapOf("secret_migration_version" to 1), appPrefs.all)
        } finally {
            registryLock.wipeBlocked = false
            appPrefs.edit().clear().commit()
        }
    }

    private fun fixture(committer: LegacyCommitter = LegacyCommitter.Durable): Fixture {
        val legacy = SharedPreferencesLegacySecrets(rawPrefs(), lock, committer)
        val provider = StoredModelEndpointProvider()
        val codec = AndroidKeystoreSecretCodec(alias)
        val store = AtomicModelSettingsStore(
            AndroidModelSettingsFile(snapshot), codec, provider, lock,
            migrationComplete = {
                !legacy.commitUncertain() &&
                    legacy.snapshot().migrationVersion == LegacySecretMigrator.TARGET_VERSION
            })
        return Fixture(legacy, provider, codec, store,
            LegacySecretMigrator(
                legacy, store, lock,
                codec::deleteConfiguredAliasForWipe,
                codec::configuredAliasExists))
    }

    private fun seedLegacy() {
        assertTrue(rawPrefs().edit()
            .putString("judge_provider", "openrouter")
            .putString("judge_base_url", "https://judge.example")
            .putString("judge_model", "judge-model")
            .putString("reply_base_url", "https://reply.example/v1")
            .putString("reply_model", "reply-model")
            .putString("vision_base_url", "https://vision.example/v1")
            .putString("vision_model", "vision-model")
            .putString("judge_key", "judge")
            .putString("reply_key", "reply")
            .putString("vision_key", "vision")
            .commit())
    }

    private fun rawPrefs() = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private data class Fixture(
        val legacy: SharedPreferencesLegacySecrets,
        val provider: StoredModelEndpointProvider,
        val codec: AndroidKeystoreSecretCodec,
        val store: AtomicModelSettingsStore,
        val migrator: LegacySecretMigrator
    ) {
        fun draft(judgeKey: String) = SettingsDraft(
            judge = EndpointSettings("openrouter", "https://judge.example", "judge-model"),
            reply = EndpointSettings("openai", "https://reply.example/v1", "reply-model"),
            vision = EndpointSettings("openai", "https://vision.example/v1", "vision-model"),
            keys = mapOf(
                SecretId.JUDGE_API_KEY to judgeKey,
                SecretId.REPLY_API_KEY to "reply",
                SecretId.VISION_API_KEY to "vision"))
    }
}
