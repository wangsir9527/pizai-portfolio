package com.jev.probe.pet.overlay

/** Main-confined dedup seam between Android layout/insets signals and pure geometry. */
class OverlayBoundsWatcher(private val bounds: AvailableBoundsProvider,
    private val reflow: () -> Unit) : AutoCloseable {
    private var last: AvailableBounds? = null
    private var closed = false

    fun prime() { if (!closed) last = bounds.current() }

    fun signal() {
        if (closed) return
        val next = bounds.current()
        if (next == last) return
        last = next // commit before callback: updateViewLayout can synchronously reenter.
        reflow()
    }

    override fun close() { closed = true }
}
