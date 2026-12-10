package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetAnimationCatalogTest {
    @Test fun all_reviewed_slots_have_one_statically_referenced_drawable() {
        assertEquals(4, PetAnimationCatalog.baseAssets.size)
        assertEquals(16, PetAnimationCatalog.emotionAssets.size)
        assertEquals(7, PetAnimationCatalog.effectAssets.size)
        assertEquals(5, PetAnimationCatalog.bubbleAssets.size)
        assertEquals(6, PetAnimationCatalog.actionAssets.size)
        assertEquals(24, PetAnimationCatalog.actionAssets.values.sumOf { it.frames.size })
        assertEquals(60, PetAnimationCatalog.allDrawableResources.size)
        assertEquals(60, PetAnimationCatalog.allDrawableResources.toSet().size)
        assertTrue(PetAnimationCatalog.allAnchoredSprites.all { it.anchorX == 0.5f && it.anchorY == 0.9375f })
        assertTrue(PetAnimationCatalog.effectAssets.values.all { it.anchorX == 0.5f && it.anchorY == 0.5f })
    }

    @Test fun six_actions_are_reachable_from_actual_runtime_enum_with_reviewed_timing() {
        val expected = mapOf(
            PetAnimation.THINKING to listOf(160L, 180L, 700L, 260L),
            PetAnimation.WAVE to listOf(120L, 120L, 180L, 240L),
            PetAnimation.JUMP to listOf(160L, 120L, 220L, 180L),
            PetAnimation.LOOK_LEFT to listOf(120L, 140L, 500L, 180L),
            PetAnimation.LOOK_RIGHT to listOf(120L, 140L, 500L, 180L),
            PetAnimation.SLEEPING to listOf(500L, 550L, 1100L, 1100L)
        )
        assertEquals(expected.keys, PetAnimationCatalog.actionAssets.keys)
        expected.forEach { (animation, durations) ->
            assertEquals(animation.name, durations, PetAnimationCatalog.animation(animation).frames.map { it.durationMs })
        }
        assertTrue(PetAnimationCatalog.animation(PetAnimation.THINKING).loop)
        assertTrue(PetAnimationCatalog.animation(PetAnimation.SLEEPING).loop)
        assertTrue(listOf(PetAnimation.WAVE, PetAnimation.JUMP, PetAnimation.LOOK_LEFT, PetAnimation.LOOK_RIGHT)
            .all { !PetAnimationCatalog.animation(it).loop })
        assertEquals(BubbleStyle.IDEA, PetAnimationCatalog.animation(PetAnimation.THINKING).bubbleStyle)
        assertEquals(BubbleStyle.POSITIVE, PetAnimationCatalog.animation(PetAnimation.WAVE).bubbleStyle)
        assertEquals(BubbleStyle.POSITIVE, PetAnimationCatalog.animation(PetAnimation.JUMP).bubbleStyle)
        assertEquals(BubbleStyle.NORMAL, PetAnimationCatalog.animation(PetAnimation.LOOK_LEFT).bubbleStyle)
    }

    @Test fun every_runtime_animation_maps_exhaustively_to_action_or_reviewed_static_emotion() {
        val static = mapOf(
            PetAnimation.IDLE to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.IDLE).drawableRes,
            PetAnimation.CURIOUS to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.NOTICE).drawableRes,
            PetAnimation.MISCHIEVOUS to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.GOSSIP).drawableRes,
            PetAnimation.PROUD to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.PROUD).drawableRes,
            PetAnimation.CONCERNED to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.WARNING).drawableRes,
            PetAnimation.HAPPY to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.HAPPY).drawableRes,
            PetAnimation.SURPRISED to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.SURPRISED).drawableRes,
            PetAnimation.CONFUSED to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.CONFUSED).drawableRes,
            PetAnimation.SHY to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.SHY).drawableRes,
            PetAnimation.CHEER to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.CHEER).drawableRes,
            PetAnimation.PUZZLED to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.PUZZLED).drawableRes,
            PetAnimation.ANGRY to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.ANGRY).drawableRes,
            PetAnimation.SAD to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.SAD).drawableRes,
            PetAnimation.LOVE to PetAnimationCatalog.emotionAssets.getValue(PetEmotion.LOVE).drawableRes,
            PetAnimation.valueOf("THINKING_POSE") to R.drawable.pet_emotion_thinking,
            PetAnimation.valueOf("SLEEP_POSE") to R.drawable.pet_emotion_sleep
        )
        assertEquals(16, static.size)
        assertEquals(PetAnimation.values().size, static.size + PetAnimationCatalog.actionAssets.size)
        assertEquals(PetEmotion.entries.toSet(), PetAnimationCatalog.emotionAssets.keys)
        static.forEach { (animation, drawable) ->
            assertEquals(listOf(drawable), PetAnimationCatalog.animation(animation).frames.map { it.drawableRes })
        }
        assertEquals(22, PetAnimation.entries.size)
        assertEquals(listOf(R.drawable.pet_action_think_01, R.drawable.pet_action_think_02,
            R.drawable.pet_action_think_03, R.drawable.pet_action_think_04),
            PetAnimationCatalog.animation(PetAnimation.THINKING).frames.map { it.drawableRes })
        assertEquals(listOf(R.drawable.pet_action_sleep_01, R.drawable.pet_action_sleep_02,
            R.drawable.pet_action_sleep_03, R.drawable.pet_action_sleep_04),
            PetAnimationCatalog.animation(PetAnimation.SLEEPING).frames.map { it.drawableRes })
    }
}
