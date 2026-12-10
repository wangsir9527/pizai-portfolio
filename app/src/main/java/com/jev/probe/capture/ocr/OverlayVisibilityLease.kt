package com.jev.probe.capture.ocr

import java.util.concurrent.atomic.AtomicBoolean

fun interface OverlayVisibilityLease : AutoCloseable {
    override fun close()
}

fun interface OverlayVisibilityLeaseFactory {
    fun acquire(): OverlayVisibilityLease
}

internal class IdempotentOverlayVisibilityLease(private val delegate: OverlayVisibilityLease) : OverlayVisibilityLease {
    private val closed = AtomicBoolean(false)
    override fun close() {
        if (closed.compareAndSet(false, true)) delegate.close()
    }
}
