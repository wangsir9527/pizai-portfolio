package com.jev.probe.settings

import android.content.Context
import android.content.ContextWrapper
import org.robolectric.RuntimeEnvironment
import com.jev.probe.pet.sound.*
import com.jev.probe.security.SharedPreferencesLegacySecrets
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import com.jev.probe.SettingsActivity
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class PetSoundPersistenceTest {
    private val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true, proactiveAllowed = true)
    private val enabled = PetSoundSettings(true, true, false, 15)
    private class Engine : PetSoundEngine {
        var plays = 0
        override fun ready(sound: PetSoundId) = true
        override fun play(sound: PetSoundId, volume: Float): Boolean { plays++; return true }
        override fun stop() = Unit
        override fun close() = Unit
    }
    private fun request(id: String, trigger: PetSoundTrigger = PetSoundTrigger.PROACTIVE) =
        PetSoundRequest(id, PetSoundId.GREETING, trigger)
    private fun player(settings: AppSettings, engine: Engine, epoch: Long, day: String) =
        PetSoundPlayer(engine, settings.soundBudgetStore, { epoch }, { day }, { safe })

    @Test fun activityDraftPreservesSoundAlongsideFixedPosition() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = AppSettings(context)
        settings.replace(AppSettingsDraft.Default.copy(petSound = enabled, petFixedPosition = true))
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("appSettings").apply { isAccessible = true }.set(activity, settings)
        val draft = SettingsActivity::class.java.getDeclaredMethod("currentAppDraft").apply { isAccessible = true }
            .invoke(activity) as AppSettingsDraft
        assertEquals(enabled, draft.petSound)
        assertTrue(draft.petFixedPosition)
    }

    @Test fun contextWrappersShareOneApplicationSessionAndRetiredTokensStayInvalidAfterReacquire() {
        val context: Context = RuntimeEnvironment.getApplication()
        val session = PetSoundSession.get(context)
        assertSame(session, PetSoundSession.get(ContextWrapper(context)))
        val service = session.acquire(safe.copy(visible = false))
        val activity = PetSoundSession.get(ContextWrapper(context)).acquire(safe)
        assertEquals(PetSoundResult.CLOSED, session.request(service, request("old-service")))
        assertFalse(session.release(service)); assertTrue(session.release(activity))
        val restarted = session.acquire(safe)
        assertEquals(PetSoundResult.CLOSED, session.request(activity, request("retired-activity")))
        assertTrue(session.release(restarted))
    }

    // Catches omission from putDraft/current getters and actual Android prefs serialization.
    @Test fun soundSettingsSurviveSaveAndReopenWithNormalizedVolume() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(AppSettings.PREFS_NAME, 0).edit().clear().commit()
        val settings = AppSettings(context)
        assertEquals(PetSoundSettings(), settings.petSound)
        val sound = PetSoundSettings(true, true, true, 15)
        assertEquals(AppSettingsSaveResult.Saved, settings.replace(AppSettingsDraft.Default.copy(petSound = sound)))
        assertEquals(sound, AppSettings(context).petSound)
        settings.replace(AppSettingsDraft.Default.copy(petSound = enabled.copy(volumePercent = 200)))
        assertEquals(100, AppSettings(context).petSound.volumePercent)
        settings.replace(AppSettingsDraft.Default.copy(petSound = enabled.copy(volumePercent = -1)))
        assertEquals(0, AppSettings(context).petSound.volumePercent)
    }

    @Test fun ordinarySaveKeepsDurableBudgetAcrossPlayerAndProcessRebuild() {
        val prefs = MapSharedPreferences()
        val settings = AppSettings(prefs)
        val engine = Engine()
        for (i in 0..2) assertEquals(PetSoundResult.STARTED,
            player(settings, engine, 100_000L + i * 1_800_000L, "2026-10-10").request(request("$i"), enabled))
        settings.replace(AppSettingsDraft.Default.copy(petSound = enabled))
        val reopenedPrefs = prefs.restartFromDisk()
        val reopened = AppSettings(reopenedPrefs)
        assertEquals(PetSoundResult.BUDGET,
            player(reopened, engine, 5_500_000, "2026-10-10").request(request("fourth"), enabled))
        assertEquals(3, engine.plays)
        assertEquals(PetSoundResult.STARTED,
            player(reopened, engine, 7_300_000, "2026-10-11").request(request("midnight"), enabled))
        assertEquals(PetSoundResult.SUPPRESSED,
            player(AppSettings(reopenedPrefs.restartFromDisk()), engine, 7_299_999, "2026-10-10")
                .request(request("rollback"), enabled))
    }

    @Test fun previewAndInteractionShareDurableCooldown() {
        val prefs = MapSharedPreferences()
        val engine = Engine()
        assertEquals(PetSoundResult.STARTED, player(AppSettings(prefs), engine, 100_000, "2026-10-10")
            .request(request("preview", PetSoundTrigger.PREVIEW), enabled))
        assertEquals(PetSoundResult.COOLDOWN, player(AppSettings(prefs.restartFromDisk()), engine, 104_999, "2026-10-10")
            .request(request("touch", PetSoundTrigger.INTERACTION), enabled))
        assertEquals(1, engine.plays)
    }

    @Test fun partialWrongTypeCorruptAndFutureBudgetsNeverGrantFreshAllowance() {
        val cases = listOf(
            mapOf("pet_sound_budget_day" to "2026-10-10"),
            mapOf("pet_sound_budget_day" to 42),
            budgetMap("bad", 0, 0L, 0L), budgetMap("2026-10-11", 1, 100L, 0L),
            budgetMap("2026-10-10", -1, 0L, 0L), budgetMap("2026-10-10", 1, 0L, 0L),
            budgetMap("2026-10-10", 0, 0L, 100_001L),
            mapOf("pet_sound_budget_schema_future" to 2),
            budgetMap("", 1, 100L, 0L), budgetMap("2026-10-10", 0, 0L, 0L) + ("pet_sound_budget_count" to "0")
        )
        cases.forEach { data ->
            val prefs = MapSharedPreferences().apply { data.forEach { (k, v) -> seed(k, v) } }
            val engine = Engine()
            val result = player(AppSettings(prefs), engine, 100_000, "2026-10-10").request(request("bad"), enabled)
            assertTrue("invalid budget granted $result for $data", result == PetSoundResult.SUPPRESSED || result == PetSoundResult.FAILED)
            assertEquals(0, engine.plays)
            assertEquals(0, prefs.commitCalls)
        }
    }

    @Test fun failedBudgetCommitAndWipeBlockNeverPlayOrReportSaved() {
        val prefs = MapSharedPreferences(commitResult = false)
        val lock = ModelSettingsLock()
        val settings = AppSettings(prefs, lock)
        val engine = Engine()
        assertEquals(PetSoundResult.FAILED, player(settings, engine, 100_000, "2026-10-10").request(request("fail"), enabled))
        assertEquals(0, engine.plays)
        prefs.enqueueCommitFailure(IllegalStateException("private failure"))
        assertEquals(PetSoundResult.FAILED, player(settings, engine, 2_000_000, "2026-10-10")
            .request(request("exception"), enabled))
        assertEquals(0, engine.plays)
        prefs.commitResult = true
        lock.wipeBlocked = true
        val before = prefs.all
        assertEquals(AppSettingsSaveResult.Failed, settings.replace(AppSettingsDraft.Default.copy(petSound = enabled)))
        assertEquals(AppSettingsSaveResult.Failed, settings.writePetSoundMuted(true))
        assertFalse(settings.soundBudgetStore.save(PetSoundBudget("2026-10-10", 1, 100_000, 0)))
        assertEquals(before, prefs.all)
    }

    @Test fun muteWritesOnlyItsFieldAndPreservesLatestSoundOrdinaryAndModelData() {
        val prefs = MapSharedPreferences().apply {
            seed("judge_key", "preserve-secret"); seed("judge_base_url", "https://keep.invalid")
        }
        val settings = AppSettings(prefs)
        settings.replace(AppSettingsDraft.Default.copy(relationship = "朋友", petFixedPosition = true,
            petSound = PetSoundSettings(true, true, false, 71)))
        assertEquals(AppSettingsSaveResult.Saved, settings.writePetSoundMuted(true))
        val rebuilt = AppSettings(prefs.restartFromDisk())
        assertEquals(PetSoundSettings(true, true, true, 71), rebuilt.petSound)
        assertEquals("朋友", rebuilt.relationship); assertTrue(rebuilt.petFixedPosition)
        assertEquals("preserve-secret", prefs.all["judge_key"])
        assertEquals("https://keep.invalid", prefs.all["judge_base_url"])
        prefs.commitResult = false
        assertEquals(AppSettingsSaveResult.Failed, settings.writePetSoundMuted(false))
        assertEquals("preserve-secret", prefs.all["judge_key"])
    }

    @Test fun strictReconfigureRequiresSoundFieldsAndRejectsBudgetResidueAndWipeClearsAll() {
        val prefs = MapSharedPreferences()
        val legacy = SharedPreferencesLegacySecrets(prefs, ModelSettingsLock())
        val draft = AppSettingsDraft.Default.copy(petSound = enabled, petFixedPosition = true)
        assertTrue(legacy.clearForWipe())
        assertTrue(legacy.replaceAppSettingsForReconfigure(draft))
        assertTrue(legacy.isConfiguredAfterWipe(draft))
        prefs.edit().remove("pet_sound_interaction").commit()
        assertFalse(legacy.isConfiguredAfterWipe(draft))
        assertTrue(legacy.clearForWipe())
        assertTrue(legacy.replaceAppSettingsForReconfigure(draft))
        prefs.seed("pet_sound_budget_day", "2026-10-10")
        assertFalse(legacy.isConfiguredAfterWipe(draft))
        assertTrue(legacy.clearForWipe()); assertTrue(legacy.isClearedForWipe())
        assertEquals(PetSoundSettings(), AppSettings(prefs).petSound)
        assertEquals(PetSoundBudget(), AppSettings(prefs).soundBudgetStore.load())
    }

    private fun budgetMap(day: String, count: Int, proactive: Long, interaction: Long): Map<String, Any> = mapOf(
        "pet_sound_budget_day" to day, "pet_sound_budget_count" to count,
        "pet_sound_budget_proactive_epoch" to proactive, "pet_sound_budget_interaction_epoch" to interaction)
}
