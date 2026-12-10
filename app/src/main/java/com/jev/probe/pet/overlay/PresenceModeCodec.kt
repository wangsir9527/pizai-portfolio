package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode

object PresenceModeCodec {
    fun encode(mode: PresenceMode): String = mode.name
    fun decode(raw: String?): PresenceMode = when (raw) {
        PresenceMode.ACTIVE.name -> PresenceMode.ACTIVE
        PresenceMode.LOW_DISTURBANCE.name -> PresenceMode.LOW_DISTURBANCE
        else -> PresenceMode.LOW_DISTURBANCE
    }
}
