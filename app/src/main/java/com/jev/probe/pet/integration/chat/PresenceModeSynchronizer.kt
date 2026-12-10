package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.PresenceMode

/** Mirrors the preference to runtime only when its effective value changes. */
internal class PresenceModeSynchronizer(
    private val read: () -> PresenceMode,
    private val submit: (PresenceMode) -> Unit,
    private val onObserved: (PresenceMode) -> Unit = {},
    private val onObservationFailure: (String) -> Unit = {}
) {
    private var acknowledged: PresenceMode? = null
    private var desired: PresenceMode? = null
    private var inFlight: PresenceMode? = null

    @Synchronized
    fun acknowledge(mode: PresenceMode) { acknowledged = mode }

    fun sync(): PresenceMode {
        val current = read()
        val (observed, next) = synchronized(this) {
            val changed = current != desired
            desired = current
            changed to nextSubmission()
        }
        next?.let(submit)
        if (observed) try {
            onObserved(current)
        } catch (error: Exception) {
            onObservationFailure(error.javaClass.simpleName)
        }
        return current
    }

    /** A failed admission remains desired but is retried only by a later [sync] boundary. */
    fun complete(mode: PresenceMode, accepted: Boolean) {
        val next = synchronized(this) {
            if (inFlight != mode) return
            inFlight = null
            if (accepted) {
                acknowledged = mode
                nextSubmission()
            } else null
        }
        next?.let(submit)
    }

    private fun nextSubmission(): PresenceMode? {
        val target = desired
        if (inFlight != null || target == null || target == acknowledged) return null
        inFlight = target
        return target
    }
}
