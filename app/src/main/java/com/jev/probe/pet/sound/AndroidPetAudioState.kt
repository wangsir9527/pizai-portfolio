package com.jev.probe.pet.sound

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.app.KeyguardManager
import android.app.NotificationManager
import android.media.AudioManager
import android.media.AudioAttributes
import android.os.Build
import android.os.PowerManager
import android.util.Log

enum class PetAudioFailure {
    STATE_QUERY, OBSERVE, UNREGISTER, CREATE, LISTENER, LOAD, LOAD_STATUS,
    PLAY, PLAY_REJECTED, STOP, RELEASE, SCHEDULE, ENVIRONMENT, MONITOR_SUPPRESSED
}
internal fun reportPetAudioFailure(reason: PetAudioFailure) {
    Log.w("PetSound", "stage=audio result=silent reason=${reason.name}")
}

/** Queries the same attributes as SoundPool, merging caller-owned visibility/permission. */
class AndroidPetAudioState(
    context: Context,
    private val onChanged: () -> Unit = {},
    private val report: (PetAudioFailure) -> Unit = ::reportPetAudioFailure
) : AutoCloseable {
    private val context = context.applicationContext
    private val attributes: AudioAttributes = PetSoundCatalog.attributes
    @Volatile private var closed = false
    private var observationKnown = true
    private var receiverAttempted = false
    private var modeAudio: AudioManager? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { notifyChanged() }
    }
    // Avoid instantiating the API31 listener on minSdk30; bounded engine queries
    // still detect mode changes there even without a mode callback.
    private val modeListener = if (Build.VERSION.SDK_INT >= 31)
        AudioManager.OnModeChangedListener { notifyChanged() } else null

    init {
        try {
            val filter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            receiverAttempted = true
            if (Build.VERSION.SDK_INT >= 33) {
                this.context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                this.context.registerReceiver(receiver, filter)
            }
            if (Build.VERSION.SDK_INT >= 31) {
                modeAudio = requireNotNull(this.context.getSystemService(AudioManager::class.java))
                modeAudio?.addOnModeChangedListener(this.context.mainExecutor, requireNotNull(modeListener))
            }
        } catch (_: Exception) {
            observationKnown = false
            report(PetAudioFailure.OBSERVE)
        }
    }

    private fun notifyChanged() {
        // Never hold the state-query lock while entering the player: a monitor may
        // already own the engine lock and be querying this state on another thread.
        if (!closed) onChanged()
    }

    @Synchronized
    fun snapshot(host: PetSoundEnvironment): PetSoundEnvironment {
        if (closed || !observationKnown) return host.copy(known = false)
        return try {
            val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
            val notification = requireNotNull(context.getSystemService(NotificationManager::class.java))
            val power = requireNotNull(context.getSystemService(PowerManager::class.java))
            val keyguard = requireNotNull(context.getSystemService(KeyguardManager::class.java))
            // AOSP uses SYSTEM, but OEM product strategies may change this mapping.
            // Never hardcode MUSIC or exclude true music activity to accommodate ourselves.
            val stream = attributes.volumeControlStream
            require(stream >= 0)
            val volume = audio.getStreamVolume(stream)
            require(volume >= 0)
            val ringer = audio.ringerMode
            require(ringer in AudioManager.RINGER_MODE_SILENT..AudioManager.RINGER_MODE_NORMAL)
            val filter = notification.currentInterruptionFilter
            require(filter in NotificationManager.INTERRUPTION_FILTER_ALL..NotificationManager.INTERRUPTION_FILTER_ALARMS)
            val mode = audio.mode
            require(mode >= AudioManager.MODE_NORMAL)
            val media = audio.isMusicActive
            val audible = volume > 0 && !audio.isStreamMute(stream)
            val interactive = power.isInteractive
            val unlocked = !keyguard.isKeyguardLocked
            host.copy(known = host.known && !closed,
                ringerNormal = host.ringerNormal && ringer == AudioManager.RINGER_MODE_NORMAL,
                dndAllowsAll = host.dndAllowsAll && filter == NotificationManager.INTERRUPTION_FILTER_ALL,
                audioModeNormal = host.audioModeNormal && mode == AudioManager.MODE_NORMAL,
                externalMediaActive = host.externalMediaActive || media,
                streamAudible = host.streamAudible && audible,
                unlocked = host.unlocked && unlocked,
                visible = host.visible && interactive)
        } catch (_: Exception) {
            report(PetAudioFailure.STATE_QUERY)
            host.copy(known = false)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (receiverAttempted) {
            try { context.unregisterReceiver(receiver) }
            catch (_: Exception) { report(PetAudioFailure.UNREGISTER) }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try { modeAudio?.removeOnModeChangedListener(requireNotNull(modeListener)) }
            catch (_: Exception) { report(PetAudioFailure.UNREGISTER) }
        }
        modeAudio = null
    }
}
