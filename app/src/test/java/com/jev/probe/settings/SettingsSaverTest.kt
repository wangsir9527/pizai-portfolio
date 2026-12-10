package com.jev.probe.settings

import com.jev.probe.security.SecretCodec
import com.jev.probe.security.SecretCodecException
import com.jev.probe.security.SecretFailure
import com.jev.probe.security.SecretId
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.pet.integration.model.ModelRoute
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.withLock
import org.junit.Assert.*
import org.junit.Test

class SettingsSaverTest {
    @Test fun `maximum stored version cannot overflow into a saved negative version`() {
        val fixture = Fixture()
        fixture.seed()
        val maximum = ModelSettingsJson.decode(fixture.file.bytes!!).copy(version = Long.MAX_VALUE)
        fixture.file.bytes = ModelSettingsJson.encode(maximum)
        fixture.lock.delegate.withLock { fixture.store.loadAndActivateLocked() }
        val before = fixture.file.bytes!!.clone()

        val result = runBlocking { fixture.store.replaceValidated(fixture.draft("new")) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.VERSION_OVERFLOW), result)
        assertArrayEquals(before, fixture.file.bytes)
        assertEquals(Long.MAX_VALUE, fixture.provider.currentDraft()!!.version)
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.JUDGE).key)
    }

    @Test fun `invalid endpoint or model leaves provider on previous complete snapshot`() {
        val fixture = Fixture()
        fixture.seed()
        val before = fixture.provider.currentDraft()

        val badUrl = fixture.draft().copy(reply = fixture.draft().reply.copy(baseUrl = "file:///secret"))
        val badModel = fixture.draft().copy(vision = fixture.draft().vision.copy(model = ""))

        assertTrue(runBlocking { fixture.store.replaceValidated(badUrl) } is SettingsSaveResult.Failed)
        assertTrue(runBlocking { fixture.store.replaceValidated(badModel) } is SettingsSaveResult.Failed)
        assertEquals(before, fixture.provider.currentDraft())
        assertEquals(1L, fixture.provider.currentDraft()!!.version)
    }

    @Test fun `unknown judge provider and non OpenAI reply provider are rejected`() {
        val fixture = Fixture()
        fixture.seed()
        val unknownJudge = fixture.draft().copy(
            judge = fixture.draft().judge.copy(provider = "mystery"))
        val wrongReply = fixture.draft().copy(
            reply = fixture.draft().reply.copy(provider = "openrouter"))

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.INVALID_PROVIDER),
            runBlocking { fixture.store.replaceValidated(unknownJudge) })
        assertEquals(SettingsSaveResult.Failed(SettingsFailure.INVALID_PROVIDER),
            runBlocking { fixture.store.replaceValidated(wrongReply) })
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.JUDGE).key)
        assertEquals(1L, fixture.provider.currentDraft()!!.version)
    }

    @Test fun `post validation or atomic file failure does not publish the new draft`() {
        val fixture = Fixture()
        fixture.seed()
        val beforeBytes = fixture.file.bytes!!.clone()
        fixture.file.failWrites = true

        val result = runBlocking { fixture.store.replaceValidated(fixture.draft("new")) }

        assertTrue(result is SettingsSaveResult.Failed)
        assertArrayEquals(beforeBytes, fixture.file.bytes)
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.JUDGE).key)
    }

    @Test fun `post commit read failure with failed old restore deactivates provider and requires recovery`() {
        val fixture = Fixture()
        fixture.seed()
        fixture.file.armPostCommitReadFailure(restoreSucceeds = false)

        val result = runBlocking { fixture.store.replaceValidated(fixture.draft("new")) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED), result)
        assertNull(fixture.provider.currentDraft())
        assertTrue(fixture.file.bytes!!.toString(Charsets.UTF_8).contains("new"))
    }

    @Test fun `post commit read failure with failed delete leaves a new file inactive and requires recovery`() {
        val fixture = Fixture()
        fixture.file.armPostCommitReadFailure(restoreSucceeds = false)

        val result = runBlocking { fixture.store.replaceValidated(fixture.draft("new")) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.RECOVERY_REQUIRED), result)
        assertNull(fixture.provider.currentDraft())
        assertNotNull(fixture.file.bytes)
    }

    @Test fun `verified rollback after post commit read failure keeps old bytes and provider`() {
        val fixture = Fixture()
        fixture.seed()
        val before = fixture.file.bytes!!.clone()
        fixture.file.armPostCommitReadFailure(restoreSucceeds = true)

        val result = runBlocking { fixture.store.replaceValidated(fixture.draft("new")) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.VERIFICATION_FAILED), result)
        assertArrayEquals(before, fixture.file.bytes)
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.JUDGE).key)
    }

    @Test fun `canonical post commit read must match the exact bytes before activation`() {
        val fixture = Fixture()
        fixture.seed()
        val before = fixture.file.bytes!!.clone()
        fixture.file.armPostCommitByteMismatch()

        val result = runBlocking { fixture.store.replaceValidated(fixture.draft("new")) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.VERIFICATION_FAILED), result)
        assertArrayEquals(before, fixture.file.bytes)
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.JUDGE).key)
    }

    @Test fun `provider derives reply behavior fallback without copying raw blanks`() {
        val fixture = Fixture()
        fixture.seed(fixture.draft().copy(keys = mapOf(
            SecretId.JUDGE_API_KEY to "judge",
            SecretId.REPLY_API_KEY to "",
            SecretId.VISION_API_KEY to ""
        )))

        assertEquals("judge", fixture.provider.endpoint(ModelRoute.JUDGE).key)
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.REPLY).key)
        assertEquals("judge", fixture.provider.endpoint(ModelRoute.BEHAVIOR).key)
        assertEquals("", fixture.provider.currentDraft()!!.keys.getValue(SecretId.REPLY_API_KEY))
        assertEquals("", fixture.provider.currentDraft()!!.keys.getValue(SecretId.VISION_API_KEY))
    }

    @Test fun `visible judge reply edit preserves hidden vision endpoint and raw key after reload`() {
        val fixture = Fixture()
        val original = fixture.draft().copy(
            vision = EndpointSettings("openai", "https://vision.private/v9", "vision-private"),
            keys = fixture.draft().keys + (SecretId.VISION_API_KEY to "raw-vision-only"))
        fixture.seed(original)

        val edited = updateVisibleModelSettings(
            saved = fixture.provider.currentDraft()!!,
            judge = original.judge.copy(model = "judge-new"),
            reply = original.reply.copy(model = "reply-new"),
            judgeKey = "judge-new-key",
            replyKey = "reply-new-key"
        )
        assertTrue(runBlocking { fixture.store.replaceValidated(edited) } is SettingsSaveResult.Saved)

        val stored = ModelSettingsJson.decode(fixture.file.bytes!!)
        assertEquals(original.vision, stored.vision)
        assertEquals("VISION_API_KEY:raw-vision-only",
            stored.encryptedKeys.getValue(SecretId.VISION_API_KEY))
        assertEquals(original.vision, fixture.provider.currentDraft()!!.vision)
        assertEquals("raw-vision-only",
            fixture.provider.currentDraft()!!.keys.getValue(SecretId.VISION_API_KEY))
    }

    @Test fun `settings saver reports model and ordinary settings results separately`() {
        val fixture = Fixture()
        fixture.seed()
        val app = FakeAppSettings(save = false)
        val saver = SettingsSaver(
            migrate = { SecretMigrationResult.Ready(1) },
            modelSettings = fixture.store,
            appSettings = app
        )

        val report = runBlocking { saver.save(fixture.draft("new"), AppSettingsDraft.Default) }

        assertTrue(report.model is SettingsSaveResult.Saved)
        assertEquals(AppSettingsSaveResult.Failed, report.app)
        assertFalse(report.allSaved)
        assertEquals("new", fixture.provider.endpoint(ModelRoute.JUDGE).key)
    }

    @Test fun `migration failure blocks model replacement but can still report ordinary settings success`() {
        val fixture = Fixture()
        val app = FakeAppSettings(save = true)
        val saver = SettingsSaver(
            migrate = { SecretMigrationResult.Failed(SecretFailure.KEY_UNAVAILABLE) },
            modelSettings = fixture.store,
            appSettings = app
        )

        val report = runBlocking { saver.save(fixture.draft("new"), AppSettingsDraft.Default) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.MIGRATION_REQUIRED), report.model)
        assertEquals(AppSettingsSaveResult.Saved, report.app)
        assertNull(fixture.provider.currentDraft())
    }

    @Test fun `cleared migration blocks both model and ordinary settings save`() {
        val fixture = Fixture()
        val app = FakeAppSettings(save = true)
        val saver = SettingsSaver(
            migrate = { SecretMigrationResult.Cleared },
            modelSettings = fixture.store,
            appSettings = app
        )

        val report = runBlocking { saver.save(fixture.draft("new"), AppSettingsDraft.Default) }

        assertEquals(SettingsSaveResult.Failed(SettingsFailure.WIPE_IN_PROGRESS), report.model)
        assertEquals(AppSettingsSaveResult.Failed, report.app)
        assertEquals(0, app.calls)
        assertNull(fixture.provider.currentDraft())
    }

    @Test fun `loading swapped judge and reply blobs clears active provider and enters safe recovery`() {
        val fixture = Fixture()
        fixture.seed()
        val stored = ModelSettingsJson.decode(fixture.file.bytes!!)
        val swapped = stored.copy(encryptedKeys = stored.encryptedKeys + mapOf(
            SecretId.JUDGE_API_KEY to stored.encryptedKeys.getValue(SecretId.REPLY_API_KEY),
            SecretId.REPLY_API_KEY to stored.encryptedKeys.getValue(SecretId.JUDGE_API_KEY)
        ))
        fixture.file.bytes = ModelSettingsJson.encode(swapped)

        val failure = runCatching {
            fixture.lock.delegate.withLock { fixture.store.loadAndActivateLocked() }
        }.exceptionOrNull()

        assertTrue(failure is ModelSettingsException)
        assertNull(fixture.provider.currentDraft())
    }

    private class Fixture {
        val file = FakeFile()
        val provider = StoredModelEndpointProvider()
        val lock = ModelSettingsLock()
        val store = AtomicModelSettingsStore(file, BoundCodec(), provider, lock,
            migrationComplete = { true }, ioDispatcher = Dispatchers.Unconfined)

        fun seed(draft: SettingsDraft = draft()) {
            assertTrue(runBlocking { store.replaceValidated(draft) } is SettingsSaveResult.Saved)
        }

        fun draft(judgeKey: String = "judge") = SettingsDraft(
            judge = EndpointSettings("openrouter", "https://openrouter.ai/api", "judge-model"),
            reply = EndpointSettings("openai", "https://reply.example/v1", "reply-model"),
            vision = EndpointSettings("openai", "https://vision.example/v1", "vision-model"),
            keys = mapOf(
                SecretId.JUDGE_API_KEY to judgeKey,
                SecretId.REPLY_API_KEY to "reply",
                SecretId.VISION_API_KEY to "vision"
            )
        )
    }

    private class FakeFile : ModelSettingsFile {
        var bytes: ByteArray? = null
        var failWrites = false
        private var postCommitReadFailures = 0
        private var armed = false
        private var restoreSucceeds = true
        private var writesSinceArm = 0
        private var failReadAfterNextReplace = false
        private var suffixNextRead = false
        private var suffixAfterNextReplace = false
        override fun exists() = bytes != null
        override fun read(): ByteArray? {
            if (postCommitReadFailures > 0) {
                postCommitReadFailures--
                throw IOException("post-commit read")
            }
            if (suffixNextRead) {
                suffixNextRead = false
                return bytes?.plus(' '.code.toByte())
            }
            return bytes?.clone()
        }
        override fun replace(content: ByteArray) {
            if (failWrites) throw IOException("finishWrite")
            if (armed) {
                writesSinceArm++
                if (writesSinceArm > 1 && !restoreSucceeds) throw IOException("restore")
            }
            bytes = content.clone()
            if (failReadAfterNextReplace && writesSinceArm == 1) {
                failReadAfterNextReplace = false
                postCommitReadFailures = 1
            }
            if (suffixAfterNextReplace && writesSinceArm == 1) {
                suffixAfterNextReplace = false
                suffixNextRead = true
            }
        }

        override fun restore(previous: ByteArray?): Boolean {
            if (matches(previous)) return true
            if (!restoreSucceeds) return false
            bytes = previous?.clone()
            return matches(previous)
        }
        override fun clearToTombstone(): Boolean {
            bytes = CLEARED_BYTES
            return true
        }
        override fun isExactTombstone(): Boolean = bytes?.contentEquals(CLEARED_BYTES) == true
        private fun matches(other: ByteArray?) = when {
            bytes == null || other == null -> bytes == null && other == null
            else -> bytes!!.contentEquals(other)
        }

        fun armPostCommitReadFailure(restoreSucceeds: Boolean) {
            armed = true
            this.restoreSucceeds = restoreSucceeds
            writesSinceArm = 0
            failReadAfterNextReplace = true
        }

        fun armPostCommitByteMismatch() {
            armed = true
            restoreSucceeds = true
            writesSinceArm = 0
            suffixAfterNextReplace = true
        }
    }

    private class BoundCodec : SecretCodec {
        override fun seal(id: SecretId, plaintext: String) = "${id.name}:$plaintext"
        override fun open(id: SecretId, blob: String): String {
            if (!blob.startsWith("${id.name}:"))
                throw SecretCodecException(SecretFailure.CORRUPT_CIPHERTEXT)
            return blob.substringAfter(':')
        }
    }

    private class FakeAppSettings(private val save: Boolean) : AppSettingsStore {
        var calls = 0
        override fun replace(draft: AppSettingsDraft): AppSettingsSaveResult {
            calls++
            return if (save) AppSettingsSaveResult.Saved else AppSettingsSaveResult.Failed
        }
    }
}
