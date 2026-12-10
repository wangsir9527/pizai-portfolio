package com.jev.probe.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.overlay.AppSettingsPetPositionStore
import com.jev.probe.pet.overlay.PetAnchor
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.security.SharedPreferencesLegacySecrets
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {
    @Test fun `context construction does not query a filesystem directory for the shared wipe lock`() {
        val prefs = MapSharedPreferences()
        val settings = AppSettings(NoFileAccessContext(prefs))

        assertEquals(CaptureEnabledWriteResult.Saved, settings.writeCaptureEnabled(false))

        assertFalse(settings.enabled)
        assertEquals(1, prefs.commitCalls)
    }

    @Test fun `model runtime construction derives its unopened path without a filesystem getter`() {
        val runtime = ModelSettingsRuntime.get(NoFileAccessContext(MapSharedPreferences()))

        assertNull(runtime.currentDraft())
    }

    @Test fun `app settings and model runtime share the application context wipe lock`() = runBlocking {
        val prefs = MapSharedPreferences()
        val context = NoFileAccessContext(prefs)
        val lock = ModelSettingsLockRegistry.forContext(context)
        val runtime = ModelSettingsRuntime.get(context)
        lock.wipeBlocked = true
        try {
            assertEquals(SecretMigrationResult.WipeInProgress, runtime.prepare())
            assertEquals(
                CaptureEnabledWriteResult.Blocked,
                AppSettings(context).writeCaptureEnabled(false)
            )
            assertEquals(0, prefs.commitCalls)
        } finally {
            lock.wipeBlocked = false
        }
    }

    @Test fun `defaults match the existing ordinary settings contract`() {
        val settings = AppSettings(MapSharedPreferences())

        assertTrue(settings.enabled)
        assertEquals("对方是我的伴侣；from=me 的是我发的，from=other 的是对方发的", settings.relationship)
        assertEquals(emptySet<String>(), settings.whitelist)
        assertTrue(settings.autoAnalyze)
        assertTrue(settings.ocrFallback)
        assertFalse(settings.ocrAutoAnalyze)
        assertFalse(settings.contextEnabled)
        assertEquals(30, settings.contextHistoryCount)
        assertEquals(92, settings.overlayOpacity)
        assertEquals(PresenceMode.LOW_DISTURBANCE, settings.petPresenceMode)
        assertNull(settings.petAnchorX)
        assertNull(settings.petAnchorY)
        assertEquals(-1, settings.bubbleX)
        assertEquals(-1, settings.bubbleY)
    }

    @Test fun `ordinary getters read current shared preferences instead of cached values`() {
        val prefs = MapSharedPreferences()
        val settings = AppSettings(prefs)

        prefs.seed("relationship", "同事")
        prefs.seed("whitelist", setOf("项目群"))
        prefs.seed("auto_analyze", false)
        prefs.seed("ocr_fallback", false)
        prefs.seed("ocr_auto_analyze", true)
        prefs.seed("context_enabled", true)
        prefs.seed("context_history_count", 999)
        prefs.seed("overlay_opacity", 1)
        prefs.seed("pet_presence_mode", PresenceMode.ACTIVE.name)
        prefs.seed("pet_anchor_x", 7)
        prefs.seed("pet_anchor_y", 8)
        prefs.seed("bubble_x", 9)
        prefs.seed("bubble_y", 10)

        assertEquals("同事", settings.relationship)
        assertEquals(setOf("项目群"), settings.whitelist)
        assertFalse(settings.autoAnalyze)
        assertFalse(settings.ocrFallback)
        assertTrue(settings.ocrAutoAnalyze)
        assertTrue(settings.contextEnabled)
        assertEquals(100, settings.contextHistoryCount)
        assertEquals(60, settings.overlayOpacity)
        assertEquals(PresenceMode.ACTIVE, settings.petPresenceMode)
        assertEquals(7, settings.petAnchorX)
        assertEquals(8, settings.petAnchorY)
        assertEquals(9, settings.bubbleX)
        assertEquals(10, settings.bubbleY)
    }

    @Test fun `replace commits one clamped ordinary settings transaction`() {
        val prefs = MapSharedPreferences()
        val settings = AppSettings(prefs)

        val result = settings.replace(AppSettingsDraft(
            relationship = "朋友",
            whitelist = linkedSetOf("微信", "项目群"),
            autoAnalyze = false,
            ocrFallback = false,
            ocrAutoAnalyze = true,
            contextEnabled = true,
            contextHistoryCount = 101,
            overlayOpacity = 59,
            petPresenceMode = PresenceMode.ACTIVE
        ))

        assertEquals(AppSettingsSaveResult.Saved, result)
        assertEquals(1, prefs.commitCalls)
        assertEquals(0, prefs.applyCalls)
        assertEquals("朋友", settings.relationship)
        assertEquals(setOf("微信", "项目群"), settings.whitelist)
        assertFalse(settings.autoAnalyze)
        assertFalse(settings.ocrFallback)
        assertTrue(settings.ocrAutoAnalyze)
        assertTrue(settings.contextEnabled)
        assertEquals(100, settings.contextHistoryCount)
        assertEquals(60, settings.overlayOpacity)
        assertEquals(PresenceMode.ACTIVE, settings.petPresenceMode)
        assertEquals("朋友", prefs.all["relationship"])
        assertEquals(setOf("微信", "项目群"), prefs.all["whitelist"])
        assertEquals(false, prefs.all["auto_analyze"])
        assertEquals(false, prefs.all["ocr_fallback"])
        assertEquals(true, prefs.all["ocr_auto_analyze"])
        assertEquals(true, prefs.all["context_enabled"])
        assertEquals(100, prefs.all["context_history_count"])
        assertEquals(60, prefs.all["overlay_opacity"])
        assertEquals(PresenceMode.ACTIVE.name, prefs.all["pet_presence_mode"])
    }

    @Test fun `replace reports failed when durable commit fails`() {
        val prefs = MapSharedPreferences(commitResult = false)

        assertEquals(
            AppSettingsSaveResult.Failed,
            AppSettings(prefs).replace(AppSettingsDraft.Default)
        )
        assertEquals(1, prefs.commitCalls)
    }

    @Test fun `replace preserves independent enabled position and legacy model fields`() {
        val prefs = MapSharedPreferences().apply {
            seed("enabled", false)
            seed("pet_anchor_x", 12)
            seed("pet_anchor_y", 34)
            seed("bubble_x", 56)
            seed("bubble_y", 78)
            seed("judge_key", "legacy-secret")
            seed("judge_base_url", "https://legacy.invalid")
            seed("unknown_future_key", "keep")
        }

        AppSettings(prefs).replace(AppSettingsDraft.Default)

        assertEquals(false, prefs.all["enabled"])
        assertEquals(12, prefs.all["pet_anchor_x"])
        assertEquals(34, prefs.all["pet_anchor_y"])
        assertEquals(56, prefs.all["bubble_x"])
        assertEquals(78, prefs.all["bubble_y"])
        assertEquals("legacy-secret", prefs.all["judge_key"])
        assertEquals("https://legacy.invalid", prefs.all["judge_base_url"])
        assertEquals("keep", prefs.all["unknown_future_key"])
    }

    @Test fun `enabled changes independently and whitelist matches by contained keyword`() {
        val prefs = MapSharedPreferences().apply {
            seed("relationship", "保留")
            seed("whitelist", setOf("阿蓝", "项目群"))
        }
        val settings = AppSettings(prefs)

        assertEquals(CaptureEnabledWriteResult.Saved, settings.writeCaptureEnabled(false))

        assertFalse(settings.enabled)
        assertEquals("保留", settings.relationship)
        assertFalse(settings.isAllowed(null))
        assertTrue(settings.isAllowed("阿蓝的聊天"))
        assertFalse(settings.isAllowed("陌生会话"))
        prefs.seed("whitelist", emptySet<String>())
        assertTrue(settings.isAllowed(null))
    }

    @Test fun `failed enabled commit keeps the previous effective value until a verified retry`() {
        val prefs = MapSharedPreferences(commitResult = false).apply { seed("enabled", true) }
        val settings = AppSettings(prefs)

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(false))

        assertEquals(true, prefs.all["enabled"])
        assertTrue(settings.enabled)
        assertEquals(2, prefs.commitCalls)

        prefs.commitResult = true
        assertEquals(CaptureEnabledWriteResult.Saved, settings.writeCaptureEnabled(false))
        assertFalse(settings.enabled)
    }

    @Test fun `ordinary settings save cannot persist a failed enable into a rebuilt lock`() {
        val prefs = MapSharedPreferences().apply {
            seed("enabled", false)
            enqueueCommitResults(true, false, true)
            onCommitPublished = {
                onCommitPublished = null
                seedMemory("enabled", "corrupt")
            }
        }
        val settings = AppSettings(prefs, ModelSettingsLock())

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(true))
        assertEquals(AppSettingsSaveResult.Saved, settings.replace(AppSettingsDraft.Default))

        assertFalse(AppSettings(prefs.restartFromDisk(), ModelSettingsLock()).enabled)
    }

    @Test fun `pet anchor save cannot persist a failed enable into a rebuilt lock`() {
        val prefs = MapSharedPreferences(commitResult = false).apply { seed("enabled", false) }
        val settings = AppSettings(prefs, ModelSettingsLock())

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(true))
        settings.savePetAnchor(12, 34)

        assertFalse(AppSettings(prefs.restartFromDisk(), ModelSettingsLock()).enabled)
    }

    @Test fun `legacy migration cannot persist a failed enable into a rebuilt lock`() {
        val prefs = MapSharedPreferences(commitResult = false).apply { seed("enabled", false) }
        val lock = ModelSettingsLock()
        val settings = AppSettings(prefs, lock)
        val legacy = SharedPreferencesLegacySecrets(prefs, lock)

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(true))
        prefs.commitResult = true
        assertEquals(LegacyCommitResult.COMMITTED, legacy.compareAndCommitMigration(legacy.snapshot()))

        assertFalse(AppSettings(prefs.restartFromDisk(), ModelSettingsLock()).enabled)
    }

    @Test fun `enabled stays at its previous effective value while commit publishes in memory`() {
        val prefs = MapSharedPreferences().apply { seed("enabled", false) }
        val settings = AppSettings(prefs)
        var observedDuringCommit: Boolean? = null
        prefs.onCommitPublished = { observedDuringCommit = settings.enabled }

        assertEquals(CaptureEnabledWriteResult.Saved, settings.writeCaptureEnabled(true))

        assertEquals(false, observedDuringCommit)
        assertTrue(settings.enabled)
    }

    @Test fun `main reader never waits for an enabled commit holding the shared wipe lock`() {
        val prefs = MapSharedPreferences().apply { seed("enabled", false) }
        val settings = AppSettings(prefs, ModelSettingsLock())
        val commitEntered = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val readCompleted = CountDownLatch(1)
        val observed = AtomicReference<Boolean?>()
        val io = Executors.newSingleThreadExecutor { Thread(it, "settings-io") }
        val main = Executors.newSingleThreadExecutor { Thread(it, "settings-main") }
        prefs.onCommitPublished = {
            prefs.onCommitPublished = null
            commitEntered.countDown()
            check(releaseCommit.await(5, TimeUnit.SECONDS))
        }
        try {
            val write = io.submit<CaptureEnabledWriteResult> {
                settings.writeCaptureEnabled(true)
            }
            assertTrue(commitEntered.await(5, TimeUnit.SECONDS))

            main.execute {
                observed.set(settings.enabled)
                readCompleted.countDown()
            }

            assertTrue("enabled getter waited for disk commit", readCompleted.await(1, TimeUnit.SECONDS))
            assertEquals(false, observed.get())
            assertFalse(write.isDone)

            releaseCommit.countDown()
            assertEquals(CaptureEnabledWriteResult.Saved, write.get(5, TimeUnit.SECONDS))
            assertTrue(settings.enabled)
        } finally {
            releaseCommit.countDown()
            io.shutdownNow()
            main.shutdownNow()
        }
    }

    @Test fun `failed restore commit falls back to an apply that survives rebuild`() {
        val prefs = MapSharedPreferences().apply {
            seed("enabled", false)
            enqueueCommitResults(true, false)
            onCommitPublished = {
                onCommitPublished = null
                seedMemory("enabled", "corrupt")
            }
        }
        val settings = AppSettings(prefs)

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(true))

        assertEquals(false, prefs.all["enabled"])
        assertFalse(settings.enabled)
        prefs.flushPendingApplies()
        assertFalse(AppSettings(prefs.restartFromDisk(), ModelSettingsLock()).enabled)
    }

    @Test fun `enabled writer restores the previous map when commit throws after publishing`() {
        val prefs = MapSharedPreferences().apply {
            seed("enabled", false)
            enqueueCommitFailure(IllegalStateException("disk unavailable"))
        }
        val settings = AppSettings(prefs)

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(true))

        assertEquals(false, prefs.all["enabled"])
        assertFalse(AppSettings(prefs.restartFromDisk(), ModelSettingsLock()).enabled)
    }

    @Test fun `enabled writer cannot cross the shared wipe block`() {
        val prefs = MapSharedPreferences().apply { seed("secret_migration_version", 1) }
        val lock = ModelSettingsLock().apply { wipeBlocked = true }
        val settings = AppSettings(prefs, lock)

        assertEquals(CaptureEnabledWriteResult.Blocked, settings.writeCaptureEnabled(false))

        assertEquals(mapOf("secret_migration_version" to 1), prefs.all)
        assertEquals(0, prefs.commitCalls)
    }

    @Test fun `verified full wipe discards an uncertain enabled override before reconfigure`() {
        val prefs = MapSharedPreferences(commitResult = false).apply { seed("enabled", false) }
        val lock = ModelSettingsLock()
        val settings = AppSettings(prefs, lock)
        val legacy = SharedPreferencesLegacySecrets(prefs, lock)

        assertEquals(CaptureEnabledWriteResult.Failed, settings.writeCaptureEnabled(true))
        assertFalse(settings.enabled)
        assertEquals(false, prefs.all["enabled"])

        prefs.commitResult = true
        assertTrue(legacy.clearForWipe())
        assertTrue(settings.enabled)
        assertTrue(legacy.replaceAppSettingsForReconfigure(AppSettingsDraft.Default))

        assertTrue(settings.enabled)
    }

    @Test fun `ordinary replacement cannot cross the shared wipe block`() {
        val prefs = MapSharedPreferences().apply { seed("secret_migration_version", 1) }
        val lock = ModelSettingsLock().apply { wipeBlocked = true }
        val settings = AppSettings(prefs, lock)

        assertEquals(AppSettingsSaveResult.Failed, settings.replace(AppSettingsDraft.Default))

        assertEquals(mapOf("secret_migration_version" to 1), prefs.all)
        assertEquals(0, prefs.commitCalls)
    }

    @Test fun `pet anchor writer cannot cross the shared wipe block`() {
        val prefs = MapSharedPreferences().apply { seed("secret_migration_version", 1) }
        val lock = ModelSettingsLock().apply { wipeBlocked = true }
        val settings = AppSettings(prefs, lock)

        settings.savePetAnchor(12, 34)

        assertEquals(mapOf("secret_migration_version" to 1), prefs.all)
        assertEquals(0, prefs.applyCalls)
    }

    @Test fun `position store saves a foot anchor and migrates legacy bubble coordinates`() {
        val prefs = MapSharedPreferences().apply {
            seed("bubble_x", 100)
            seed("bubble_y", 200)
        }
        val settings = AppSettings(prefs)
        val store = AppSettingsPetPositionStore(settings, 64)

        assertEquals(PetAnchor(132, 260), store.load())
        store.save(PetAnchor(300, 400))

        assertEquals(PetAnchor(300, 400), store.load())
        assertEquals(300, settings.petAnchorX)
        assertEquals(400, settings.petAnchorY)
        assertEquals(300, prefs.all["pet_anchor_x"])
        assertEquals(400, prefs.all["pet_anchor_y"])
    }
}

private class NoFileAccessContext(
    private val prefs: SharedPreferences
) : ContextWrapper(null) {
    private val info = ApplicationInfo().apply { dataDir = "C:/app-data-without-io" }
    override fun getApplicationContext(): Context = this
    override fun getApplicationInfo(): ApplicationInfo = info
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    override fun getNoBackupFilesDir(): File =
        throw AssertionError("noBackupFilesDir must not be queried while constructing AppSettings")
}

internal class MapSharedPreferences(
    var commitResult: Boolean = true
) : SharedPreferences {
    private val values = LinkedHashMap<String, Any?>()
    private val durableValues = LinkedHashMap<String, Any?>()
    private val commitOutcomes = ArrayDeque<CommitOutcome>()
    private val pendingApplies = ArrayDeque<Map<String, Any?>>()
    var commitCalls = 0
        private set
    var applyCalls = 0
        private set
    var onCommitPublished: (() -> Unit)? = null

    fun seed(key: String, value: Any?) {
        seedInto(values, key, value)
        seedInto(durableValues, key, value)
    }

    fun seedMemory(key: String, value: Any?) {
        seedInto(values, key, value)
    }

    fun enqueueCommitResults(vararg results: Boolean) {
        results.forEach { commitOutcomes.addLast(CommitOutcome.Returned(it)) }
    }

    fun enqueueCommitFailure(failure: RuntimeException) {
        commitOutcomes.addLast(CommitOutcome.Threw(failure))
    }

    fun flushPendingApplies() {
        while (pendingApplies.isNotEmpty()) replaceDurable(pendingApplies.removeFirst())
    }

    fun restartFromDisk(): MapSharedPreferences = MapSharedPreferences().also { restarted ->
        durableValues.forEach { (key, value) -> restarted.seed(key, value) }
    }

    override fun getAll(): MutableMap<String, *> =
        LinkedHashMap(values.mapValues { copyValue(it.value) })

    override fun getString(key: String?, defValue: String?): String? =
        values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        ((values[key] as? Set<String>) ?: defValues)?.toMutableSet()

    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val updates = LinkedHashMap<String, Any?>()
        private val removals = LinkedHashSet<String>()
        private var clear = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = stage(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor =
            stage(key, values?.toSet())
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = stage(key, value)
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = stage(key, value)
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = stage(key, value)
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = stage(key, value)
        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) { updates.remove(key); removals += key }
        }
        override fun clear(): SharedPreferences.Editor = apply {
            clear = true; updates.clear(); removals.clear()
        }
        override fun commit(): Boolean {
            flushPendingApplies()
            commitCalls++
            publishMemory()
            val memorySnapshot = copyMap(values)
            val outcome = commitOutcomes.removeFirstOrNull()
                ?: CommitOutcome.Returned(commitResult)
            if (outcome is CommitOutcome.Returned && outcome.value) {
                replaceDurable(memorySnapshot)
            }
            onCommitPublished?.invoke()
            return when (outcome) {
                is CommitOutcome.Returned -> outcome.value
                is CommitOutcome.Threw -> throw outcome.failure
            }
        }
        override fun apply() {
            applyCalls++
            publishMemory()
            pendingApplies.addLast(copyMap(values))
        }

        private fun stage(key: String?, value: Any?): SharedPreferences.Editor = apply {
            if (key != null) { removals.remove(key); updates[key] = copyValue(value) }
        }

        private fun publishMemory() {
            if (clear) values.clear()
            removals.forEach(values::remove)
            updates.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = copyValue(value)
            }
        }
    }

    private fun seedInto(target: MutableMap<String, Any?>, key: String, value: Any?) {
        if (value == null) target.remove(key) else target[key] = copyValue(value)
    }

    private fun replaceDurable(snapshot: Map<String, Any?>) {
        durableValues.clear()
        snapshot.forEach { (key, value) -> durableValues[key] = copyValue(value) }
    }

    private fun copyMap(source: Map<String, Any?>): Map<String, Any?> =
        LinkedHashMap(source.mapValues { copyValue(it.value) })

    private fun copyValue(value: Any?): Any? = if (value is Set<*>) value.toSet() else value

    private sealed interface CommitOutcome {
        data class Returned(val value: Boolean) : CommitOutcome
        data class Threw(val failure: RuntimeException) : CommitOutcome
    }
}
