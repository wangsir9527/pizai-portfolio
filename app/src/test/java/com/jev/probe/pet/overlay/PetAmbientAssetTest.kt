package com.jev.probe.pet.overlay

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class PetAmbientAssetTest {
    @Test fun runtimeContainsTheReviewedIndependentRgbaFrames() {
        val source = File("../art/pizai-natural-motion-v1/frames")
        val names = listOf("idle_closed", "idle_tail", "stand_left", "stand_right") +
            listOf("left", "right").flatMap { side -> (1..4).map { "walk_${side}_0$it" } }
        for (name in names) {
            val file = File("src/main/res/drawable-nodpi/pet_ambient_$name.png")
            assertTrue("Missing reviewed ambient frame: $file", file.isFile)
            val bytes = file.readBytes()
            assertArrayEquals(file.name, File(source, file.name).readBytes(), bytes)
            val png = PngTestReader.read(bytes)
            assertEquals(file.name, 512, png.width)
            assertEquals(file.name, 512, png.height)
            assertEquals(file.name, listOf(0, 0, 0, 0), png.cornerAlpha)
            assertTrue(file.name, png.alphaBounds.left >= 52 && png.alphaBounds.right <= 461)
            assertTrue(file.name, png.alphaBounds.bottom in 478..482)
        }
        for (side in listOf("left", "right")) {
            val hashes = (1..4).map { index ->
                MessageDigest.getInstance("SHA-256").digest(File(source,
                    "pet_ambient_walk_${side}_0$index.png").readBytes()).toList()
            }
            assertEquals("Four separately drawn steps for $side", 4, hashes.toSet().size)
        }
    }
}
