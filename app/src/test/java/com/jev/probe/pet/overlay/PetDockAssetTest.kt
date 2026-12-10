package com.jev.probe.pet.overlay

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PetDockAssetTest {
    @Test fun both_sides_have_real_open_and_closed_rgba_frames_ready_for_runtime() {
        for (side in listOf("left", "right")) for (eye in listOf("open", "closed")) {
            val file = File("src/main/res/drawable-nodpi/pet_dock_${side}_${eye}.png")
            assertTrue("Missing reviewed docking frame: $file", file.isFile)
            val bytes = file.readBytes()
            assertEquals(file.name, 6, bytes[25].toInt())
            val image = PngTestReader.read(bytes)
            assertEquals(file.name, 512, image.width)
            assertEquals(file.name, 512, image.height)
            assertEquals(file.name, listOf(0, 0, 0, 0), image.cornerAlpha)
            assertTrue(file.name, image.alphaBounds.top >= 24)
            assertTrue(file.name, image.alphaBounds.bottom <= 488)
        }
    }
}
