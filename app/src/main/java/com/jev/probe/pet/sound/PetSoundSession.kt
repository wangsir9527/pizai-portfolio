package com.jev.probe.pet.sound

import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsSaveResult
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.jev.probe.pet.overlay.FrameScheduler
import com.jev.probe.pet.overlay.ScheduledFrame
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal interface PetSoundAudioMonitor : AutoCloseable {
    fun snapshot(host: PetSoundEnvironment): PetSoundEnvironment
}
internal data class PetSoundResources(val engine: PetSoundEngine, val monitor: PetSoundAudioMonitor)

class PetSoundSession internal constructor(
    private val settings: AppSettings,
    private val factory: (() -> PetSoundEnvironment, () -> Unit) -> PetSoundResources,
    private val nowEpochMs: () -> Long,
    private val localDay: (() -> String)? = null
) {
    class OwnerToken internal constructor()
    private data class ActiveResources(val hardware: PetSoundResources, val player: PetSoundPlayer) {
        fun close() {
            player.close()
            runCatching { hardware.monitor.close() }.onFailure { reportPetAudioFailure(PetAudioFailure.UNREGISTER) }
        }
    }
    private data class State(val life: Long = 0, val owner: OwnerToken? = null,
        val host: PetSoundEnvironment = SILENT_HOST, val resources: ActiveResources? = null)
    private val operations = ReentrantLock()
    @Volatile private var state = State()
    private var creating = false
    // Kept outside State: releasing the last hardware owner must not erase a failed mute.
    @Volatile private var quietUntilSaved = false

    /** A new owner retires the previous token; callers must reacquire after a preview. */
    fun acquire(host: PetSoundEnvironment): OwnerToken = operations.withLock {
        val token = OwnerToken()
        val previous = state
        // Publish ownership before calling foreign code: a synchronous stop/factory
        // callback may acquire or release another owner and must win over this one.
        state = previous.copy(owner = token, host = host)
        previous.resources?.player?.stop()
        ensureResources()
        token
    }

    /** Service recovery never steals an Activity's visible preview. */
    fun acquireIfIdle(host: PetSoundEnvironment): OwnerToken? = operations.withLock {
        if (state.owner == null) acquire(host) else null
    }

    fun request(owner: OwnerToken, request: PetSoundRequest): PetSoundResult =
        requestWithVolume(owner, request, null)

    private fun requestWithVolume(owner: OwnerToken, request: PetSoundRequest, previewVolume: Int?): PetSoundResult = operations.withLock {
        if (state.owner !== owner) return@withLock PetSoundResult.CLOSED
        if (quietUntilSaved) return@withLock PetSoundResult.DISABLED
        val player = state.resources?.player ?: return@withLock PetSoundResult.NOT_READY
        val saved = settings.petSound
        val sound = if (previewVolume == null) saved else saved.copy(volumePercent = previewVolume.coerceIn(0, 100))
        if (state.owner !== owner) return@withLock PetSoundResult.CLOSED
        if (quietUntilSaved) return@withLock PetSoundResult.DISABLED
        player.request(request, sound)
    }

    fun preview(owner: OwnerToken, id: String, sound: PetSoundId, volumePercent: Int): PetSoundResult =
        requestWithVolume(owner, PetSoundRequest(id, sound, PetSoundTrigger.PREVIEW), volumePercent)

    /** Explicit user-wide mute, unlike token-scoped lifecycle stop/release. Stop before disk IO. */
    fun setMuted(muted: Boolean): AppSettingsSaveResult = operations.withLock {
        quietUntilSaved = true
        state.resources?.player?.stop()
        settings.writePetSoundMuted(muted).also {
            if (it == AppSettingsSaveResult.Saved) quietUntilSaved = false
        }
    }

    /** Called only after the ordinary sound draft was actually saved. Never queues playback. */
    fun onSettingsSaved() = operations.withLock {
        state.resources?.player?.stop()
        quietUntilSaved = false
    }

    fun updateEnvironment(owner: OwnerToken, host: PetSoundEnvironment): Boolean = operations.withLock {
        val previous = state
        if (previous.owner !== owner) return@withLock false
        // Budget commits synchronously notify the shared scene observer. An identical
        // host snapshot must not invalidate the very reservation that caused it.
        // Hardware changes have their own monitor callback and admission-time query.
        if (previous.host == host) return@withLock true
        state = previous.copy(host = host)
        previous.resources?.player?.onEnvironmentChanged()
        true
    }

    /** Lifecycle stop never targets a new owner. */
    fun stop(owner: OwnerToken): Boolean = operations.withLock {
        if (state.owner !== owner) return@withLock false
        state.resources?.player?.stop()
        true
    }

    fun release(owner: OwnerToken): Boolean = operations.withLock {
        val previous = state
        if (previous.owner !== owner) return@withLock false
        state = State(life = previous.life + 1)
        previous.resources?.close()
        true
    }

    private fun ensureResources() {
        // A synchronous constructor callback may replace the owner or retire this
        // lifecycle. Do not recursively create resources or publish a retired pair.
        while (!creating && state.owner != null && state.resources == null) {
            val life = state.life
            val monitor = AtomicReference<PetSoundAudioMonitor?>()
            val environment = {
                val before = state
                if (before.life != life || before.owner == null) SILENT_HOST
                else {
                    val snapshot = monitor.get()?.snapshot(before.host) ?: SILENT_HOST
                    val after = state
                    if (!quietUntilSaved && after.life == life && after.owner === before.owner && after.host == before.host)
                        snapshot else SILENT_HOST
                }
            }
            creating = true
            val resources = try {
                val hardware = factory(environment) {
                    // Never take operations from an audio/engine callback. Its captured
                    // player can be closed concurrently, but cannot affect a new lifecycle.
                    val current = state
                    if (current.life == life) current.resources?.player?.onEnvironmentChanged()
                }
                monitor.set(hardware.monitor)
                ActiveResources(hardware, PetSoundPlayer(hardware.engine, settings.soundBudgetStore,
                    nowEpochMs, { localDay?.invoke() ?: Instant.ofEpochMilli(nowEpochMs())
                        .atZone(BUDGET_ZONE).toLocalDate().toString() }, environment))
            } catch (_: Exception) {
                reportPetAudioFailure(PetAudioFailure.CREATE)
                null
            } finally { creating = false }
            if (resources == null) return
            if (state.life == life && state.owner != null) state = state.copy(resources = resources)
            else resources.close()
        }
    }

    companion object {
        private val BUDGET_ZONE = ZoneId.of("Asia/Shanghai")
        private val SILENT_HOST = PetSoundEnvironment(false, false, false, false, false,
            false, false, false, false, false, false)
        private val sessions = mutableMapOf<Context, PetSoundSession>()

        /** Application-scoped registry; Activity/service objects never own hardware. */
        fun get(context: Context): PetSoundSession {
            val app = context.applicationContext ?: context
            return synchronized(sessions) {
                sessions.getOrPut(app) {
                    val handler = Handler(Looper.getMainLooper())
                    val scheduler = FrameScheduler { delay, block ->
                        val runnable = Runnable(block)
                        check(handler.postDelayed(runnable, delay))
                        ScheduledFrame { handler.removeCallbacks(runnable) }
                    }
                    PetSoundSession(AppSettings(app), { environment, changed ->
                        val audio = AndroidPetAudioState(app, changed)
                        try {
                            val engine = AndroidPetSoundEngine(app, environment, scheduler)
                            PetSoundResources(engine, object : PetSoundAudioMonitor {
                                override fun snapshot(host: PetSoundEnvironment) = audio.snapshot(host)
                                override fun close() = audio.close()
                            })
                        } catch (error: Exception) {
                            audio.close()
                            throw error
                        }
                    }, System::currentTimeMillis)
                }
            }
        }
    }
}
