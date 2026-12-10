package com.jev.probe.security

import com.jev.probe.settings.EndpointSettings
import com.jev.probe.settings.LegacyCommitResult
import com.jev.probe.settings.LegacyModelSnapshot
import com.jev.probe.settings.LegacySecretPreferences
import com.jev.probe.settings.ModelSettingsFile
import com.jev.probe.settings.ModelSettingsLock
import com.jev.probe.settings.AtomicModelSettingsStore
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.settings.AppSettingsStore
import com.jev.probe.settings.SettingsSaver
import com.jev.probe.settings.SettingsSaveResult
import com.jev.probe.settings.StoredModelEndpointProvider
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LegacySecretMigratorTest {
    @Test fun `invalid legacy marker types and negative markers fail closed without side effects`() {
        val invalidMarkers = listOf<Any>(
            1L, 1f, 1.0, "1", 4_294_967_297L, -1
        )
        invalidMarkers.forEach { rawMarker ->
            val legacy = RawMarkerLegacy(rawMarker)
            val codec = FakeCodec()
            val file = FakeFile().apply { bytes = "existing-ciphertext".toByteArray() }
            val beforeBytes = file.bytes!!.clone()
            val beforeSource = legacy.source.toMap()
            val provider = StoredModelEndpointProvider()
            val lock = ModelSettingsLock()
            val store = AtomicModelSettingsStore(
                file, codec, provider, lock,
                migrationComplete = { false }, ioDispatcher = Dispatchers.Unconfined)
            val migrator = LegacySecretMigrator(
                legacy, store, lock,
                deleteAlias = { true }, aliasExists = { false },
                ioDispatcher = Dispatchers.Unconfined)

            val result = runBlocking { migrator.migrateIfNeeded() }

            assertEquals(SecretMigrationResult.Failed(SecretFailure.CORRUPT_LEGACY_STATE), result)
            assertEquals(rawMarker, legacy.rawMarker)
            assertEquals(beforeSource, legacy.source)
            assertArrayEquals(beforeBytes, file.bytes)
            assertEquals(0, file.replaceCalls)
            assertEquals(0, codec.seals)
            assertEquals(0, codec.opens)
            assertEquals(0, legacy.commitCalls)
            assertNull(provider.currentDraft())
        }
    }

    @Test fun `newer migration version is rejected without touching ciphertext legacy data or provider`() {
        val seeded = Fixture()
        assertTrue(runBlocking { seeded.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)
        val before = seeded.file.bytes!!.clone()
        val futureLegacy = FakeLegacy().apply {
            migrationVersion = 2
            keys.clear()
        }
        val codec = FakeCodec()
        val fixture = Fixture(futureLegacy, codec, seeded.file)
        seeded.file.replaceCalls = 0

        val result = runBlocking { fixture.migrator.migrateIfNeeded() }

        assertEquals(SecretMigrationResult.Failed(SecretFailure.UNSUPPORTED_VERSION), result)
        assertArrayEquals(before, fixture.file.bytes)
        assertEquals(0, codec.seals)
        assertEquals(0, codec.opens)
        assertEquals(0, seeded.file.replaceCalls)
        assertEquals(0, futureLegacy.commitCalls)
        assertEquals(2, futureLegacy.migrationVersion)
        assertNull(fixture.provider.currentDraft())
    }

    @Test fun `second or third seal failure keeps every legacy key and does not activate partial settings`() {
        for (failureAt in listOf(2, 3)) {
            val fixture = Fixture(codec = FakeCodec(failSealAt = failureAt))

            val result = runBlocking { fixture.migrator.migrateIfNeeded() }

            assertTrue(result is SecretMigrationResult.Failed)
            assertEquals(0, fixture.legacy.migrationVersion)
            assertEquals(setOf("openrouter_key", "judge_key", "reply_key", "vision_key"),
                fixture.legacy.keys.keys)
            assertNull(fixture.provider.currentDraft())
            assertNull(fixture.file.bytes)
        }
    }

    @Test fun `second or third open failure keeps legacy values and never publishes the staged snapshot`() {
        for (failureAt in listOf(2, 3)) {
            val fixture = Fixture(codec = FakeCodec(failOpenAt = failureAt))

            val result = runBlocking { fixture.migrator.migrateIfNeeded() }

            assertTrue(result is SecretMigrationResult.Failed)
            assertEquals("legacy", fixture.legacy.keys["openrouter_key"])
            assertEquals("judge", fixture.legacy.keys["judge_key"])
            assertEquals("reply", fixture.legacy.keys["reply_key"])
            assertEquals("vision", fixture.legacy.keys["vision_key"])
            assertEquals(0, fixture.legacy.migrationVersion)
            assertNull(fixture.provider.currentDraft())
        }
    }

    @Test fun `legacy commit failure fences the process even when a later retry would report success`() {
        val fixture = Fixture()
        fixture.legacy.commitSucceeds = false

        val first = runBlocking { fixture.migrator.migrateIfNeeded() }
        assertEquals(SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED), first)
        assertNotNull(fixture.file.bytes)
        assertEquals(0, fixture.legacy.migrationVersion)
        assertEquals(4, fixture.legacy.keys.size)
        assertNull(fixture.provider.currentDraft())

        fixture.legacy.commitSucceeds = true
        val second = runBlocking { fixture.migrator.migrateIfNeeded() }
        assertEquals(SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED), second)
        assertEquals(0, fixture.legacy.migrationVersion)
        assertEquals(4, fixture.legacy.keys.size)
        assertNull(fixture.provider.currentDraft())
    }

    @Test fun `finish write failure retains the previous complete snapshot`() {
        val fixture = Fixture()
        assertTrue(runBlocking { fixture.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)
        val before = fixture.file.bytes!!.clone()
        fixture.file.failWrites = true
        val changed = fixture.provider.currentDraft()!!.copy(
            keys = fixture.provider.currentDraft()!!.keys + (SecretId.JUDGE_API_KEY to "new-judge"))

        val result = runBlocking { fixture.store.replaceValidated(changed) }

        assertTrue(result is com.jev.probe.settings.SettingsSaveResult.Failed)
        assertArrayEquals(before, fixture.file.bytes)
        assertEquals("judge", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
    }

    @Test fun `only openrouter legacy key becomes judge while blank reply and vision remain independent`() {
        val legacy = FakeLegacy().apply {
            keys.remove("judge_key")
            keys.remove("reply_key")
            keys.remove("vision_key")
        }
        val fixture = Fixture(legacy = legacy)

        assertTrue(runBlocking { fixture.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)

        val draft = fixture.provider.currentDraft()!!
        assertEquals("legacy", draft.keys.getValue(SecretId.JUDGE_API_KEY))
        assertEquals("", draft.keys.getValue(SecretId.REPLY_API_KEY))
        assertEquals("", draft.keys.getValue(SecretId.VISION_API_KEY))
        assertEquals("legacy", fixture.provider.endpoint(com.jev.probe.pet.integration.model.ModelRoute.REPLY).key)
        assertEquals("https://openrouter.ai/api/v1", draft.vision.baseUrl)
    }

    @Test fun `crash after each seal or file commit recovers to exactly one complete configuration`() {
        val stages = listOf(
            MigrationStage.SEALED_JUDGE,
            MigrationStage.SEALED_REPLY,
            MigrationStage.SEALED_VISION,
            MigrationStage.SNAPSHOT_COMMITTED,
            MigrationStage.BEFORE_LEGACY_COMMIT
        )
        for (stage in stages) {
            val fixture = Fixture(checkpoint = MigrationCheckpoint { actual ->
                if (actual == stage) throw SimulatedCrash()
            })
            assertTrue(runBlocking { fixture.migrator.migrateIfNeeded() } is SecretMigrationResult.Failed)
            assertEquals(0, fixture.legacy.migrationVersion)
            assertEquals(4, fixture.legacy.keys.size)
            assertNull(fixture.provider.currentDraft())

            val restarted = fixture.restart()
            assertTrue(runBlocking { restarted.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)
            assertEquals(setOf("judge", "reply", "vision"),
                restarted.provider.currentDraft()!!.keys.values.toSet())
            assertEquals(1, restarted.legacy.migrationVersion)
            assertTrue(restarted.legacy.keys.isEmpty())
        }
    }

    @Test fun `legacy value changed before deletion is restaged instead of deleting the newer value`() {
        val legacy = FakeLegacy()
        var changed = false
        val fixture = Fixture(legacy = legacy, checkpoint = MigrationCheckpoint { stage ->
            if (stage == MigrationStage.BEFORE_LEGACY_COMMIT && !changed) {
                changed = true
                legacy.keys["judge_key"] = "newer"
            }
        })

        assertTrue(runBlocking { fixture.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)

        assertEquals("newer", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
        assertEquals(1, legacy.migrationVersion)
        assertTrue(legacy.keys.isEmpty())
    }

    @Test fun `legacy value changed after compare but before commit is restaged`() {
        val legacy = FakeLegacy().apply {
            afterCompareBeforeCommit = {
                afterCompareBeforeCommit = null
                keys["judge_key"] = "raced"
            }
        }
        val fixture = Fixture(legacy = legacy)

        assertTrue(runBlocking { fixture.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)

        assertEquals("raced", fixture.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
        assertEquals(1, legacy.staleCommits)
        assertEquals(1, legacy.migrationVersion)
        assertTrue(legacy.keys.isEmpty())
    }

    @Test fun `commit false after in memory mutation fences current process until durable state is rebuilt`() {
        val legacy = FakeLegacy().apply { commitMode = CommitMode.FALSE_AFTER_MEMORY_CHANGE }
        val fixture = Fixture(legacy = legacy)

        val first = runBlocking { fixture.migrator.migrateIfNeeded() }
        val second = runBlocking { fixture.migrator.migrateIfNeeded() }

        assertEquals(SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED), first)
        assertEquals(SecretMigrationResult.Failed(SecretFailure.RECOVERY_REQUIRED), second)
        assertEquals(1, legacy.migrationVersion)
        assertTrue(legacy.keys.isEmpty())
        assertTrue(legacy.commitUncertain())
        assertNull(fixture.provider.currentDraft())

        val rebuilt = fixture.restart(legacy.restartFromDurable())
        assertTrue(runBlocking { rebuilt.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)
        assertEquals("judge", rebuilt.provider.currentDraft()!!.keys.getValue(SecretId.JUDGE_API_KEY))
    }

    @Test fun `two settings instances concurrently migrate and save only complete versions`() = runBlocking {
        val fixture = Fixture()
        val secondProvider = StoredModelEndpointProvider()
        val secondStore = AtomicModelSettingsStore(
            fixture.file, FakeCodec(), secondProvider, fixture.lock,
            migrationComplete = { fixture.legacy.migrationVersion == 1 },
            ioDispatcher = Dispatchers.Unconfined)
        val secondMigrator = LegacySecretMigrator(
            fixture.legacy, secondStore, fixture.lock,
            deleteAlias = { true }, aliasExists = { false },
            ioDispatcher = Dispatchers.Unconfined)
        fun saver(migrator: LegacySecretMigrator, store: AtomicModelSettingsStore) = SettingsSaver(
            migrate = { migrator.migrateIfNeeded() }, modelSettings = store,
            appSettings = object : AppSettingsStore {
                override fun replace(draft: AppSettingsDraft) = AppSettingsSaveResult.Saved
            }, ioDispatcher = Dispatchers.Unconfined)
        val base = fixture.legacy.snapshot().toDraft()
        fun draft(key: String) = base.copy(
            keys = base.keys + (SecretId.JUDGE_API_KEY to key))

        val first = async(Dispatchers.Default) {
            saver(fixture.migrator, fixture.store).save(draft("first"), AppSettingsDraft.Default)
        }
        val second = async(Dispatchers.Default) {
            saver(secondMigrator, secondStore).save(draft("second"), AppSettingsDraft.Default)
        }

        assertTrue(first.await().model is SettingsSaveResult.Saved)
        assertTrue(second.await().model is SettingsSaveResult.Saved)
        val restarted = fixture.restart()
        assertTrue(runBlocking { restarted.migrator.migrateIfNeeded() } is SecretMigrationResult.Ready)
        val active = restarted.provider.currentDraft()!!
        assertTrue(active.keys.getValue(SecretId.JUDGE_API_KEY) in setOf("first", "second"))
        assertEquals(3L, active.version)
        assertEquals(1, fixture.legacy.migrationVersion)
        assertTrue(fixture.legacy.keys.isEmpty())
    }

    private class Fixture(
        val legacy: FakeLegacy = FakeLegacy(),
        codec: FakeCodec = FakeCodec(),
        val file: FakeFile = FakeFile(),
        checkpoint: MigrationCheckpoint = MigrationCheckpoint.None
    ) {
        val provider = StoredModelEndpointProvider()
        val lock = ModelSettingsLock()
        val store = AtomicModelSettingsStore(file, codec, provider, lock,
            migrationComplete = { legacy.migrationVersion == 1 }, ioDispatcher = Dispatchers.Unconfined)
        val migrator = LegacySecretMigrator(
            legacy, store, lock,
            deleteAlias = { true }, aliasExists = { false },
            checkpoint = checkpoint, ioDispatcher = Dispatchers.Unconfined)

        fun restart(nextLegacy: FakeLegacy = legacy): Fixture = Fixture(nextLegacy, FakeCodec(), file)
    }

    private class FakeFile : ModelSettingsFile {
        var bytes: ByteArray? = null
        var failWrites = false
        var replaceCalls = 0
        override fun exists() = bytes != null
        override fun read(): ByteArray? = bytes?.clone()
        override fun replace(content: ByteArray) {
            replaceCalls++
            if (failWrites) throw IOException("finishWrite")
            bytes = content.clone()
        }
        override fun restore(previous: ByteArray?): Boolean {
            if (matches(previous)) return true
            if (failWrites) return false
            bytes = previous?.clone()
            return matches(previous)
        }
        override fun clearToTombstone(): Boolean {
            bytes = com.jev.probe.settings.CLEARED_BYTES
            return true
        }
        override fun isExactTombstone(): Boolean =
            bytes?.contentEquals(com.jev.probe.settings.CLEARED_BYTES) == true
        private fun matches(other: ByteArray?) = when {
            bytes == null || other == null -> bytes == null && other == null
            else -> bytes!!.contentEquals(other)
        }
    }

    private class FakeCodec(
        private val failSealAt: Int? = null,
        private val failOpenAt: Int? = null
    ) : SecretCodec {
        var seals = 0
        var opens = 0
        override fun seal(id: SecretId, plaintext: String): String {
            seals++
            if (seals == failSealAt) throw SecretCodecException(SecretFailure.KEY_UNAVAILABLE)
            return "v1|${id.name}|$plaintext"
        }
        override fun open(id: SecretId, blob: String): String {
            opens++
            if (opens == failOpenAt) throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT)
            val parts = blob.split('|', limit = 3)
            if (parts.size != 3 || parts[1] != id.name)
                throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT)
            return parts[2]
        }
    }

    private class FakeLegacy : LegacySecretPreferences {
        val keys = linkedMapOf(
            "openrouter_key" to "legacy",
            "judge_key" to "judge",
            "reply_key" to "reply",
            "vision_key" to "vision"
        )
        var migrationVersion = 0
        var commitSucceeds = true
        var commitCalls = 0
        var staleCommits = 0
        var afterCompareBeforeCommit: (() -> Unit)? = null
        var commitMode = CommitMode.NORMAL
        private var uncertain = false
        override fun snapshot() = LegacyModelSnapshot(
            migrationVersion,
            keys["openrouter_key"].orEmpty(),
            keys["judge_key"].orEmpty(),
            keys["reply_key"].orEmpty(),
            keys["vision_key"].orEmpty(),
            EndpointSettings("openrouter", "https://openrouter.ai/api", "judge-model"),
            EndpointSettings("openai", "https://openrouter.ai/api/v1", "reply-model"),
            EndpointSettings("openai", "https://openrouter.ai/api/v1", "vision-model")
        )
        override fun commitUncertain(): Boolean = uncertain

        override fun compareAndCommitMigration(expected: LegacyModelSnapshot): LegacyCommitResult {
            commitCalls++
            if (snapshot() != expected) {
                staleCommits++
                return LegacyCommitResult.STALE
            }
            afterCompareBeforeCommit?.invoke()
            if (snapshot() != expected) {
                staleCommits++
                return LegacyCommitResult.STALE
            }
            if (commitMode == CommitMode.FALSE_AFTER_MEMORY_CHANGE) {
                migrationVersion = 1
                keys.clear()
                uncertain = true
                return LegacyCommitResult.FAILED_UNCERTAIN
            }
            if (!commitSucceeds) {
                uncertain = true
                return LegacyCommitResult.FAILED_UNCERTAIN
            }
            migrationVersion = 1
            keys.clear()
            return LegacyCommitResult.COMMITTED
        }

        fun restartFromDurable(): FakeLegacy = FakeLegacy()
    }

    private class RawMarkerLegacy(val rawMarker: Any) : LegacySecretPreferences {
        val source = linkedMapOf(
            "judge_key" to "judge",
            "reply_key" to "reply",
            "vision_key" to "vision")
        var commitCalls = 0

        override fun snapshot() = LegacyModelSnapshot(
            migrationVersion = LegacyMigrationMarker.parse(rawMarker),
            openRouterKey = "",
            judgeKey = source.getValue("judge_key"),
            replyKey = source.getValue("reply_key"),
            visionKey = source.getValue("vision_key"),
            judge = EndpointSettings("openrouter", "https://judge.example", "judge-model"),
            reply = EndpointSettings("openai", "https://reply.example/v1", "reply-model"),
            vision = EndpointSettings("openai", "https://vision.example/v1", "vision-model"))

        override fun commitUncertain() = false
        override fun compareAndCommitMigration(expected: LegacyModelSnapshot): LegacyCommitResult {
            commitCalls++
            return LegacyCommitResult.COMMITTED
        }
    }

    private enum class CommitMode {
        NORMAL,
        FALSE_AFTER_MEMORY_CHANGE
    }

    private class SimulatedCrash : RuntimeException()
}
