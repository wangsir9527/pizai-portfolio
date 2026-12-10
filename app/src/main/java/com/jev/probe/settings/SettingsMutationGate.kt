package com.jev.probe.settings

/** Serializes settings writers and fences callbacks from obsolete UI generations. */
internal class SettingsMutationGate(
    private val onBusyChanged: (Boolean) -> Unit = {}
) {
    private var active = true
    private var generation = 0L
    private var current: Long? = null

    val isBusy: Boolean
        get() = current != null

    fun begin(): Long? {
        if (!active || current != null) return null
        val ticket = ++generation
        current = ticket
        onBusyChanged(true)
        return ticket
    }

    fun complete(ticket: Long, feedback: () -> Unit): Boolean {
        if (!active || current != ticket) return false
        current = null
        onBusyChanged(false)
        feedback()
        return true
    }

    fun ifCurrent(ticket: Long, action: () -> Unit): Boolean {
        if (!active || current != ticket) return false
        action()
        return true
    }

    fun cancel(ticket: Long): Boolean = complete(ticket) {}

    fun invalidate() {
        if (!active) return
        active = false
        generation++
        val wasBusy = current != null
        current = null
        if (wasBusy) onBusyChanged(false)
    }
}
