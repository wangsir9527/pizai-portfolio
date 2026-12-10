package com.jev.probe.pet.overlay

import com.jev.probe.R
import com.jev.probe.pet.core.BubbleStyle

/** Only separately reviewed frames may be used for walking; no standing fallback. */
object PetAmbientCatalog {
    private fun spec(loop: Boolean = false, vararg frames: Pair<Int, Long>) =
        AnimationSpec(frames.map { AnimationFrame(it.first, it.second) }, loop, BubbleStyle.NORMAL)

    val standLeft = R.drawable.pet_ambient_stand_left
    val standRight = R.drawable.pet_ambient_stand_right
    fun animation(pose: AmbientPose): AnimationSpec = when (pose) {
        AmbientPose.STAND -> spec(false, R.drawable.pet_emotion_idle to 2500L)
        AmbientPose.TURN_LEFT -> spec(false, R.drawable.pet_emotion_idle to 120L, standLeft to 120L)
        AmbientPose.TURN_RIGHT -> spec(false, R.drawable.pet_emotion_idle to 120L, standRight to 120L)
        AmbientPose.WALK_LEFT -> spec(true,
            R.drawable.pet_ambient_walk_left_01 to 150L, R.drawable.pet_ambient_walk_left_02 to 150L,
            R.drawable.pet_ambient_walk_left_03 to 150L, R.drawable.pet_ambient_walk_left_04 to 150L)
        AmbientPose.WALK_RIGHT -> spec(true,
            R.drawable.pet_ambient_walk_right_01 to 150L, R.drawable.pet_ambient_walk_right_02 to 150L,
            R.drawable.pet_ambient_walk_right_03 to 150L, R.drawable.pet_ambient_walk_right_04 to 150L)
        AmbientPose.BLINK -> spec(false, R.drawable.pet_emotion_idle to 120L,
            R.drawable.pet_ambient_idle_closed to 120L, R.drawable.pet_emotion_idle to 120L)
        AmbientPose.TAIL -> spec(false, R.drawable.pet_emotion_idle to 120L,
            R.drawable.pet_ambient_idle_tail to 240L, R.drawable.pet_emotion_idle to 120L)
    }
}
