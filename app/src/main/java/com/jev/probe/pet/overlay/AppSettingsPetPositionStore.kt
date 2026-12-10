package com.jev.probe.pet.overlay

import com.jev.probe.settings.AppSettings

class AppSettingsPetPositionStore(
    private val settings: AppSettings,
    private val spriteSizePx: Int
) : PetPositionStore {
    override fun load(): PetAnchor? {
        val x = settings.petAnchorX
        val y = settings.petAnchorY
        return if (x != null && y != null) PetAnchor(x, y)
            else migrateLegacy(settings.bubbleX, settings.bubbleY, spriteSizePx)
    }

    override fun save(anchor: PetAnchor) {
        settings.savePetAnchor(anchor.x, anchor.y)
    }

    companion object {
        // One-time migration from the old uncropped 512px canvas; not the new viewport foot ratio.
        fun migrateLegacy(x: Int, y: Int, size: Int): PetAnchor? =
            if (x < 0 || y < 0) null else PetAnchor(x + size / 2, y + (size * 0.9375f).toInt())
    }
}
