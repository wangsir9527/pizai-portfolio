package com.jev.probe.probe

import java.util.concurrent.atomic.AtomicBoolean

/** In-process UI request; the delay lets the user return to the target window. */
class ProbeManualCaptureController(
    private val schedule: (Long, () -> Unit) -> Unit,
    private val capture: (TargetKind, () -> Unit) -> Unit
) {
    private val busy = AtomicBoolean(false)

    fun request(target: TargetKind): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        try {
            schedule(DELAY_MS) {
                try {
                    capture(target) { busy.set(false) }
                } catch (_: Throwable) {
                    busy.set(false)
                }
            }
        } catch (_: Throwable) {
            busy.set(false)
            return false
        }
        return true
    }

    fun cancel() { busy.set(false) }

    companion object { const val DELAY_MS = 8_000L }
}
