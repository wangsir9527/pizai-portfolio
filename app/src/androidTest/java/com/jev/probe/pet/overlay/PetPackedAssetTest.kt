package com.jev.probe.pet.overlay

import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.jev.probe.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetPackedAssetTest {
    private val drawables = listOf(
        "pet_action_jump_01" to R.drawable.pet_action_jump_01,
        "pet_action_jump_02" to R.drawable.pet_action_jump_02,
        "pet_action_jump_03" to R.drawable.pet_action_jump_03,
        "pet_action_jump_04" to R.drawable.pet_action_jump_04,
        "pet_action_look_left_01" to R.drawable.pet_action_look_left_01,
        "pet_action_look_left_02" to R.drawable.pet_action_look_left_02,
        "pet_action_look_left_03" to R.drawable.pet_action_look_left_03,
        "pet_action_look_left_04" to R.drawable.pet_action_look_left_04,
        "pet_action_look_right_01" to R.drawable.pet_action_look_right_01,
        "pet_action_look_right_02" to R.drawable.pet_action_look_right_02,
        "pet_action_look_right_03" to R.drawable.pet_action_look_right_03,
        "pet_action_look_right_04" to R.drawable.pet_action_look_right_04,
        "pet_action_sleep_01" to R.drawable.pet_action_sleep_01,
        "pet_action_sleep_02" to R.drawable.pet_action_sleep_02,
        "pet_action_sleep_03" to R.drawable.pet_action_sleep_03,
        "pet_action_sleep_04" to R.drawable.pet_action_sleep_04,
        "pet_action_think_01" to R.drawable.pet_action_think_01,
        "pet_action_think_02" to R.drawable.pet_action_think_02,
        "pet_action_think_03" to R.drawable.pet_action_think_03,
        "pet_action_think_04" to R.drawable.pet_action_think_04,
        "pet_action_wave_01" to R.drawable.pet_action_wave_01,
        "pet_action_wave_02" to R.drawable.pet_action_wave_02,
        "pet_action_wave_03" to R.drawable.pet_action_wave_03,
        "pet_action_wave_04" to R.drawable.pet_action_wave_04,
        "pet_base_back" to R.drawable.pet_base_back,
        "pet_base_front" to R.drawable.pet_base_front,
        "pet_base_left" to R.drawable.pet_base_left,
        "pet_base_right" to R.drawable.pet_base_right,
        "pet_bubble_danger" to R.drawable.pet_bubble_danger,
        "pet_bubble_idea" to R.drawable.pet_bubble_idea,
        "pet_bubble_normal" to R.drawable.pet_bubble_normal,
        "pet_bubble_positive" to R.drawable.pet_bubble_positive,
        "pet_bubble_warning" to R.drawable.pet_bubble_warning,
        "pet_effect_bulb" to R.drawable.pet_effect_bulb,
        "pet_effect_exclamation" to R.drawable.pet_effect_exclamation,
        "pet_effect_heart" to R.drawable.pet_effect_heart,
        "pet_effect_question" to R.drawable.pet_effect_question,
        "pet_effect_sparkle" to R.drawable.pet_effect_sparkle,
        "pet_effect_sweat" to R.drawable.pet_effect_sweat,
        "pet_effect_zzz" to R.drawable.pet_effect_zzz,
        "pet_emotion_angry" to R.drawable.pet_emotion_angry,
        "pet_emotion_cheer" to R.drawable.pet_emotion_cheer,
        "pet_emotion_confused" to R.drawable.pet_emotion_confused,
        "pet_emotion_gossip" to R.drawable.pet_emotion_gossip,
        "pet_emotion_happy" to R.drawable.pet_emotion_happy,
        "pet_emotion_idle" to R.drawable.pet_emotion_idle,
        "pet_emotion_love" to R.drawable.pet_emotion_love,
        "pet_emotion_notice" to R.drawable.pet_emotion_notice,
        "pet_emotion_proud" to R.drawable.pet_emotion_proud,
        "pet_emotion_puzzled" to R.drawable.pet_emotion_puzzled,
        "pet_emotion_sad" to R.drawable.pet_emotion_sad,
        "pet_emotion_shy" to R.drawable.pet_emotion_shy,
        "pet_emotion_sleep" to R.drawable.pet_emotion_sleep,
        "pet_emotion_surprised" to R.drawable.pet_emotion_surprised,
        "pet_emotion_thinking" to R.drawable.pet_emotion_thinking,
        "pet_emotion_warning" to R.drawable.pet_emotion_warning,
    )

    @Test fun all_56_packed_drawables_decode_with_expected_geometry_and_transparent_corners() {
        assertEquals(56, drawables.size)
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        drawables.forEach { (name, id) ->
            val bitmap = BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply {
                inScaled = false
            })
            assertNotNull(name, bitmap)
            try {
                assertEquals(name, 512, bitmap.width)
                assertEquals(name, if (name.startsWith("pet_bubble_")) 256 else 512, bitmap.height)
                assertTrue(name, bitmap.hasAlpha())
                assertEquals(name, 0, bitmap.getPixel(0, 0).ushr(24))
                assertEquals(name, 0, bitmap.getPixel(bitmap.width - 1, 0).ushr(24))
                assertEquals(name, 0, bitmap.getPixel(0, bitmap.height - 1).ushr(24))
                assertEquals(name, 0, bitmap.getPixel(bitmap.width - 1, bitmap.height - 1).ushr(24))
            } finally {
                bitmap.recycle()
            }
        }
    }
}
