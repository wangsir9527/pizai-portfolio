package com.jev.probe.pet.sound

import android.media.AudioAttributes
import com.jev.probe.R

/** Fixed local candidates; listening approval is pending and settings default off. */
object PetSoundCatalog {
    data class Clip(val rawRes: Int, val durationMs: Long)
    val attributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()
    }
    fun clip(sound: PetSoundId): Clip = when (sound) {
        PetSoundId.GREETING -> Clip(R.raw.pet_meow_greeting, 380)
        PetSoundId.AFFECTION -> Clip(R.raw.pet_meow_affection, 1010)
        PetSoundId.PROTEST -> Clip(R.raw.pet_meow_protest, 680)
    }
}
