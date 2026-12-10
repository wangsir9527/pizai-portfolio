package com.jev.probe.settings

import com.jev.probe.security.SharedPreferencesLegacySecrets
import org.junit.Assert.*
import org.junit.Test

class PetFixedPositionSettingsTest {
    @Test fun fixedPositionPersistsWithoutReplacingSecretsAndWipeRestoresDefault() {
        val prefs = MapSharedPreferences().apply { seed("judge_key", "keep-secret") }
        val lock = ModelSettingsLock()
        val settings = AppSettings(prefs, lock)
        assertFalse(settings.petFixedPosition)
        assertEquals(AppSettingsSaveResult.Saved,
            settings.replace(AppSettingsDraft.Default.copy(petFixedPosition = true)))
        assertTrue(AppSettings(prefs.restartFromDisk(), ModelSettingsLock()).petFixedPosition)
        assertEquals("keep-secret", prefs.all["judge_key"])
        val legacy = SharedPreferencesLegacySecrets(prefs, lock)
        assertTrue(legacy.clearForWipe())
        assertFalse(settings.petFixedPosition)
        assertTrue(legacy.replaceAppSettingsForReconfigure(
            AppSettingsDraft.Default.copy(petFixedPosition = true)))
        assertTrue(legacy.isConfiguredAfterWipe(AppSettingsDraft.Default.copy(petFixedPosition = true)))
        prefs.seed("pet_fixed_position", false)
        assertFalse(legacy.isConfiguredAfterWipe(AppSettingsDraft.Default.copy(petFixedPosition = true)))
    }
}
