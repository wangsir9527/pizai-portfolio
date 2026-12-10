package com.jev.probe.pet.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** Each request has its own identity so a delayed loss cannot stop a later voice turn. */
internal class VoiceAudioFocus(context: Context, private val onInterruption: () -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private var epoch = 0L
    private var held = false

    @Synchronized fun acquire(): Boolean {
        release()
        val token = ++epoch
        val candidate = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener({ change ->
                val interrupted = synchronized(this) {
                    if (token != epoch || !held || change == AudioManager.AUDIOFOCUS_GAIN) false
                    else { held = false; true }
                }
                if (interrupted) onInterruption()
            }, Handler(Looper.getMainLooper()))
            .build()
        request = candidate
        held = true
        val granted = manager.requestAudioFocus(candidate) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) { held = false; request = null }
        return granted
    }

    @Synchronized fun release() {
        epoch++
        held = false
        request?.let { manager.abandonAudioFocusRequest(it) }
        request = null
    }
}
