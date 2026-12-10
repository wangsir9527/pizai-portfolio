package com.jev.probe.pet.overlay

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpriteEnvelopeTest {
    @Test fun one_envelope_contains_alpha_of_all_44_character_and_action_frames() {
        val sprites = File("src/main/res/drawable-nodpi").listFiles()!!.filter {
            it.name.startsWith("pet_base_") || it.name.startsWith("pet_emotion_") ||
                it.name.startsWith("pet_action_")
        }
        assertEquals(44, sprites.size)
        var left = 512; var top = 512; var right = 0; var bottom = 0
        sprites.forEach { file ->
            val bounds = PngTestReader.read(file.readBytes()).alphaBounds
            left = minOf(left, bounds.left); top = minOf(top, bounds.top)
            right = maxOf(right, bounds.right); bottom = maxOf(bottom, bounds.bottom)
        }
        assertEquals(SourceEnvelope(52, 8, 461, 480), SourceEnvelope(left, top, right, bottom))
        assertEquals(SourceEnvelope(left, top, right, bottom), SpriteEnvelope.content)
        assertEquals(28, SpriteEnvelope.safeMarginPx)
        assertEquals(480, SpriteEnvelope.baselinePx)
        assertTrue(top < SpriteEnvelope.safeMarginPx) // jump rises above ordinary safe margin.
    }

    @Test fun matrix_fills_fixed_viewport_and_moves_source_baseline_to_foot() {
        val transform = SpriteEnvelope.transform(64, 64)
        assertEquals(transform.scaleX, transform.scaleY, 0.0001f)
        assertEquals(4.27f, transform.x(52f), 0.05f)
        assertEquals(59.73f, transform.x(461f), 0.05f)
        assertEquals(0f, transform.y(8f), 0.01f)
        assertEquals(64f, transform.y(480f), 0.01f)
        assertEquals(32f, transform.x(256f), 0.1f)
        assertEquals(1f, SpriteEnvelope.footYRatio, 0.001f)
        // Uniform fit keeps approved proportions while reducing each idle side gap below 9px.
        assertTrue(transform.x(82f) < 9f)
        assertTrue(64f - transform.x(430f) < 9f)
        assertTrue(transform.x(430f) - transform.x(82f) > 47f)
    }

}
