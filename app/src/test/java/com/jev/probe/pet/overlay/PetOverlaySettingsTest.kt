package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.assertEquals
import org.junit.Test

class PetOverlaySettingsTest {
    @Test fun codec_accepts_only_frozen_modes_and_defaults_safely() {
        assertEquals(PresenceMode.LOW_DISTURBANCE, PresenceModeCodec.decode(null))
        assertEquals(PresenceMode.LOW_DISTURBANCE, PresenceModeCodec.decode("future"))
        PresenceMode.entries.forEach { mode ->
            assertEquals(mode.name, PresenceModeCodec.encode(mode))
            assertEquals(mode, PresenceModeCodec.decode(PresenceModeCodec.encode(mode)))
        }
    }

    @Test fun legacy_top_left_is_converted_to_foot_anchor() {
        assertEquals(PetAnchor(132, 260), AppSettingsPetPositionStore.migrateLegacy(100, 200, 64))
        assertEquals(null, AppSettingsPetPositionStore.migrateLegacy(-1, -1, 64))
    }
}
