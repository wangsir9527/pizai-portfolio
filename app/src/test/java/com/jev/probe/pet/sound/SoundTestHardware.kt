package com.jev.probe.pet.sound

import android.content.Context
import android.os.SystemClock
import com.jev.probe.settings.AppSettings

/** Only the hardware boundary is replaced; session, player, policy and prefs stay real. */
internal class SoundTestHardware(context: Context, settings: AppSettings = AppSettings(context)) {
    class Engine : PetSoundEngine {
        val plays = mutableListOf<Pair<PetSoundId, Float>>()
        var audible = false
        var loaded = true
        var acceptsPlay = true
        override fun ready(sound: PetSoundId) = loaded
        override fun play(sound: PetSoundId, volume: Float): Boolean {
            audible = acceptsPlay
            if (acceptsPlay) plays += sound to volume
            return acceptsPlay
        }
        override fun stop() { audible = false }
        override fun close() { audible = false }
    }
    val engines = mutableListOf<Engine>()
    val plays get() = engines.flatMap { it.plays }
    val audible get() = engines.any { it.audible }
    val session = PetSoundSession(settings, { _, _ ->
        val engine = Engine(); engines += engine
        PetSoundResources(engine, object : PetSoundAudioMonitor {
            override fun snapshot(host: PetSoundEnvironment) = host
            override fun close() = Unit
        })
    }, { 100_000L + SystemClock.uptimeMillis() }, { "2026-10-10" })
    init {
        @Suppress("UNCHECKED_CAST")
        val registry = PetSoundSession::class.java.getDeclaredField("sessions").apply { isAccessible = true }
            .get(null) as MutableMap<Context, PetSoundSession>
        registry[context.applicationContext] = session
    }
}
