package com.jev.probe.pet.sound

import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.overlay.*
import com.jev.probe.settings.AppSettings
import java.util.UUID

/** Scene/host wiring only; admission, cooldown and durable budget stay in the player. */
class PetSoundCoordinator(
    private val host: PetOverlayHost,
    private val session: PetSoundSession,
    private val settings: AppSettings,
    private val scheduler: FrameScheduler
) : AutoCloseable {
    private var scene: PetActivityContext? = null
    private var owner: PetSoundSession.OwnerToken? = null
    private var pending: ScheduledFrame? = null
    private var generation = 0L
    private var closed = false
    private val previousListener = host.onSoundAvailabilityChanged
    private val listener: () -> Unit = { previousListener?.invoke(); refresh() }

    init { host.onSoundAvailabilityChanged = listener }

    fun update(context: PetActivityContext) {
        if (closed) return
        scene = context
        refresh()
    }

    private fun environment(): PetSoundEnvironment {
        val context = scene
        return PetSoundEnvironment(context != null, true, true, true, false, true,
            context?.unlocked == true, host.canPlaySound,
            settings.enabled && context?.permitted == true,
            context?.mode == PresenceMode.ACTIVE, context?.scene == PetScene.HOME,
            host.canPlayProactiveSound && context?.input == PetInputState.CLEAR && context.interactive == false)
    }

    private fun refresh() {
        if (closed) return
        val env = environment()
        owner?.let { if (!session.updateEnvironment(it, env)) owner = null }
        if (owner == null && env.visible && env.permitted && env.unlocked)
            owner = session.acquireIfIdle(env)
        if (!eligible()) cancelWait() else schedule()
    }

    fun interact(sound: PetSoundId) {
        if (closed) return
        refresh()
        owner?.let { session.request(it, PetSoundRequest(UUID.randomUUID().toString(), sound, PetSoundTrigger.INTERACTION)) }
    }

    private fun eligible(): Boolean {
        val env = environment()
        val sound = settings.petSound
        return !closed && owner != null && sound.proactive && !sound.muted && sound.volumePercent > 0 &&
            env.visible && env.permitted && env.unlocked && env.activeMode && env.home &&
            env.proactiveAllowed
    }

    private fun schedule() {
        if (pending != null) return // Repeated window/host events must not postpone the same wait.
        val mine = generation
        pending = scheduler.schedule(1_800_000L) wait@{
            if (closed || generation != mine) return@wait
            pending = null
            val env = environment()
            owner?.let { if (!session.updateEnvironment(it, env)) owner = null }
            if (eligible()) owner?.let {
                session.request(it, PetSoundRequest(UUID.randomUUID().toString(), PetSoundId.GREETING, PetSoundTrigger.PROACTIVE))
            }
            if (eligible()) schedule()
        }
    }

    private fun cancelWait() { generation++; pending?.cancel(); pending = null }

    override fun close() {
        if (closed) return
        closed = true
        cancelWait()
        if (host.onSoundAvailabilityChanged === listener) host.onSoundAvailabilityChanged = previousListener
        owner?.let(session::release)
        owner = null
    }
}
