package com.jev.probe.pet.overlay

import androidx.annotation.DrawableRes
import com.jev.probe.R
import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.pet.core.PetAnimation

enum class BasePose { FRONT, LEFT, RIGHT, BACK }
enum class PetEmotion { IDLE, HAPPY, THINKING, NOTICE, SURPRISED, CONFUSED, SHY, CHEER,
    PUZZLED, ANGRY, SAD, WARNING, PROUD, SLEEP, LOVE, GOSSIP }
enum class PetEffect { HEART, QUESTION, EXCLAMATION, SPARKLE, SWEAT, ZZZ, BULB }

data class SpriteAsset(@DrawableRes val drawableRes: Int, val anchorX: Float = 0.5f,
    val anchorY: Float = 0.9375f)
data class EmotionAsset(@DrawableRes val drawableRes: Int, val durationMs: Long, val loop: Boolean,
    val bubbleStyle: BubbleStyle, val anchorX: Float = 0.5f, val anchorY: Float = 0.9375f)
data class AnimationFrame(@DrawableRes val drawableRes: Int, val durationMs: Long)
data class AnimationSpec(val frames: List<AnimationFrame>, val loop: Boolean,
    val bubbleStyle: BubbleStyle, val anchorX: Float = 0.5f, val anchorY: Float = 0.9375f)

/** The only product mapping from reviewed source art to compiled drawable IDs. */
object PetAnimationCatalog {
    val dockAssets = mapOf(
        DockSide.LEFT to listOf(R.drawable.pet_dock_left_open, R.drawable.pet_dock_left_closed),
        DockSide.RIGHT to listOf(R.drawable.pet_dock_right_open, R.drawable.pet_dock_right_closed)
    )

    fun dockBlink(side: DockSide) = dockAssets.getValue(side).let { frames ->
        AnimationSpec(listOf(AnimationFrame(frames[0], 8000), AnimationFrame(frames[1], 120)),
            true, BubbleStyle.NORMAL)
    }
    val baseAssets = mapOf(
        BasePose.FRONT to SpriteAsset(R.drawable.pet_base_front),
        BasePose.LEFT to SpriteAsset(R.drawable.pet_base_left),
        BasePose.RIGHT to SpriteAsset(R.drawable.pet_base_right),
        BasePose.BACK to SpriteAsset(R.drawable.pet_base_back)
    )
    val emotionAssets = mapOf(
        PetEmotion.IDLE to EmotionAsset(R.drawable.pet_emotion_idle, 2500, true, BubbleStyle.NORMAL),
        PetEmotion.HAPPY to EmotionAsset(R.drawable.pet_emotion_happy, 1200, false, BubbleStyle.POSITIVE),
        PetEmotion.THINKING to EmotionAsset(R.drawable.pet_emotion_thinking, 1800, true, BubbleStyle.IDEA),
        PetEmotion.NOTICE to EmotionAsset(R.drawable.pet_emotion_notice, 900, false, BubbleStyle.NORMAL),
        PetEmotion.SURPRISED to EmotionAsset(R.drawable.pet_emotion_surprised, 900, false, BubbleStyle.WARNING),
        PetEmotion.CONFUSED to EmotionAsset(R.drawable.pet_emotion_confused, 1500, false, BubbleStyle.IDEA),
        PetEmotion.SHY to EmotionAsset(R.drawable.pet_emotion_shy, 1300, false, BubbleStyle.NORMAL),
        PetEmotion.CHEER to EmotionAsset(R.drawable.pet_emotion_cheer, 1000, false, BubbleStyle.POSITIVE),
        PetEmotion.PUZZLED to EmotionAsset(R.drawable.pet_emotion_puzzled, 1600, false, BubbleStyle.IDEA),
        PetEmotion.ANGRY to EmotionAsset(R.drawable.pet_emotion_angry, 1100, false, BubbleStyle.WARNING),
        PetEmotion.SAD to EmotionAsset(R.drawable.pet_emotion_sad, 1600, false, BubbleStyle.NORMAL),
        PetEmotion.WARNING to EmotionAsset(R.drawable.pet_emotion_warning, 1600, false, BubbleStyle.DANGER),
        PetEmotion.PROUD to EmotionAsset(R.drawable.pet_emotion_proud, 1300, false, BubbleStyle.POSITIVE),
        PetEmotion.SLEEP to EmotionAsset(R.drawable.pet_emotion_sleep, 3000, true, BubbleStyle.NORMAL),
        PetEmotion.LOVE to EmotionAsset(R.drawable.pet_emotion_love, 1600, false, BubbleStyle.POSITIVE),
        PetEmotion.GOSSIP to EmotionAsset(R.drawable.pet_emotion_gossip, 1600, false, BubbleStyle.NORMAL)
    )
    val effectAssets = mapOf(
        PetEffect.HEART to SpriteAsset(R.drawable.pet_effect_heart, 0.5f, 0.5f),
        PetEffect.QUESTION to SpriteAsset(R.drawable.pet_effect_question, 0.5f, 0.5f),
        PetEffect.EXCLAMATION to SpriteAsset(R.drawable.pet_effect_exclamation, 0.5f, 0.5f),
        PetEffect.SPARKLE to SpriteAsset(R.drawable.pet_effect_sparkle, 0.5f, 0.5f),
        PetEffect.SWEAT to SpriteAsset(R.drawable.pet_effect_sweat, 0.5f, 0.5f),
        PetEffect.ZZZ to SpriteAsset(R.drawable.pet_effect_zzz, 0.5f, 0.5f),
        PetEffect.BULB to SpriteAsset(R.drawable.pet_effect_bulb, 0.5f, 0.5f)
    )
    val bubbleAssets = mapOf(
        BubbleStyle.NORMAL to R.drawable.pet_bubble_normal,
        BubbleStyle.POSITIVE to R.drawable.pet_bubble_positive,
        BubbleStyle.IDEA to R.drawable.pet_bubble_idea,
        BubbleStyle.WARNING to R.drawable.pet_bubble_warning,
        BubbleStyle.DANGER to R.drawable.pet_bubble_danger
    )
    fun bubbleAsset(style: BubbleStyle): Int = bubbleAssets.getValue(
        if (style == BubbleStyle.GENTLE) BubbleStyle.POSITIVE else style)

    val actionAssets = mapOf(
        PetAnimation.THINKING to AnimationSpec(listOf(
            AnimationFrame(R.drawable.pet_action_think_01, 160),
            AnimationFrame(R.drawable.pet_action_think_02, 180),
            AnimationFrame(R.drawable.pet_action_think_03, 700),
            AnimationFrame(R.drawable.pet_action_think_04, 260)), true, BubbleStyle.IDEA),
        PetAnimation.WAVE to AnimationSpec(listOf(
            AnimationFrame(R.drawable.pet_action_wave_01, 120),
            AnimationFrame(R.drawable.pet_action_wave_02, 120),
            AnimationFrame(R.drawable.pet_action_wave_03, 180),
            AnimationFrame(R.drawable.pet_action_wave_04, 240)), false, BubbleStyle.POSITIVE),
        PetAnimation.JUMP to AnimationSpec(listOf(
            AnimationFrame(R.drawable.pet_action_jump_01, 160),
            AnimationFrame(R.drawable.pet_action_jump_02, 120),
            AnimationFrame(R.drawable.pet_action_jump_03, 220),
            AnimationFrame(R.drawable.pet_action_jump_04, 180)), false, BubbleStyle.POSITIVE),
        PetAnimation.LOOK_LEFT to AnimationSpec(listOf(
            AnimationFrame(R.drawable.pet_action_look_left_01, 120),
            AnimationFrame(R.drawable.pet_action_look_left_02, 140),
            AnimationFrame(R.drawable.pet_action_look_left_03, 500),
            AnimationFrame(R.drawable.pet_action_look_left_04, 180)), false, BubbleStyle.NORMAL),
        PetAnimation.LOOK_RIGHT to AnimationSpec(listOf(
            AnimationFrame(R.drawable.pet_action_look_right_01, 120),
            AnimationFrame(R.drawable.pet_action_look_right_02, 140),
            AnimationFrame(R.drawable.pet_action_look_right_03, 500),
            AnimationFrame(R.drawable.pet_action_look_right_04, 180)), false, BubbleStyle.NORMAL),
        PetAnimation.SLEEPING to AnimationSpec(listOf(
            AnimationFrame(R.drawable.pet_action_sleep_01, 500),
            AnimationFrame(R.drawable.pet_action_sleep_02, 550),
            AnimationFrame(R.drawable.pet_action_sleep_03, 1100),
            AnimationFrame(R.drawable.pet_action_sleep_04, 1100)), true, BubbleStyle.NORMAL)
    )

    val allAnchoredSprites: List<SpriteAsset> = baseAssets.values +
        emotionAssets.values.map { SpriteAsset(it.drawableRes, it.anchorX, it.anchorY) } +
        actionAssets.values.flatMap { spec -> spec.frames.map { SpriteAsset(it.drawableRes, spec.anchorX, spec.anchorY) } }
    val allDrawableResources: List<Int> = allAnchoredSprites.map { it.drawableRes } +
        effectAssets.values.map { it.drawableRes } + bubbleAssets.values + dockAssets.values.flatten()

    fun animation(animation: PetAnimation): AnimationSpec = actionAssets[animation] ?: run {
        val emotion = when (animation) {
            PetAnimation.IDLE -> PetEmotion.IDLE
            PetAnimation.CURIOUS -> PetEmotion.NOTICE
            PetAnimation.MISCHIEVOUS -> PetEmotion.GOSSIP
            PetAnimation.PROUD -> PetEmotion.PROUD
            PetAnimation.CONCERNED -> PetEmotion.WARNING
            PetAnimation.HAPPY -> PetEmotion.HAPPY
            PetAnimation.SURPRISED -> PetEmotion.SURPRISED
            PetAnimation.CONFUSED -> PetEmotion.CONFUSED
            PetAnimation.SHY -> PetEmotion.SHY
            PetAnimation.CHEER -> PetEmotion.CHEER
            PetAnimation.PUZZLED -> PetEmotion.PUZZLED
            PetAnimation.ANGRY -> PetEmotion.ANGRY
            PetAnimation.SAD -> PetEmotion.SAD
            PetAnimation.LOVE -> PetEmotion.LOVE
            PetAnimation.THINKING_POSE -> PetEmotion.THINKING
            PetAnimation.SLEEP_POSE -> PetEmotion.SLEEP
            PetAnimation.THINKING, PetAnimation.SLEEPING, PetAnimation.WAVE,
            PetAnimation.JUMP, PetAnimation.LOOK_LEFT, PetAnimation.LOOK_RIGHT ->
                error("Action mapping missing for $animation")
        }
        emotionAssets.getValue(emotion).let {
            AnimationSpec(listOf(AnimationFrame(it.drawableRes, it.durationMs)), false, it.bubbleStyle)
        }
    }
}
