package com.jev.probe.capture.ocr

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.coroutines.resume

/** Owns every callback frame, including duplicate and late frames. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CallbackResourceTransfer<F : AutoCloseable, R : Any>(
    private val continuation: CancellableContinuation<R>,
    private val releaseResult: (R) -> Unit
) {
    private val delivered = AtomicBoolean(false)

    init { continuation.invokeOnCancellation { delivered.set(true) } }

    fun success(frame: F, convert: (F) -> R) {
        var result: R? = null
        var handedOff = false
        val released = AtomicBoolean(false)
        fun release() {
            if (released.compareAndSet(false, true)) result?.let(releaseResult)
        }
        try {
            if (delivered.get()) return
            result = convert(frame)
            if (!delivered.compareAndSet(false, true)) return
            continuation.resume(result) { release() }
            handedOff = true
        } finally {
            if (!handedOff) release()
            frame.close()
        }
    }

    fun failure(result: R) {
        if (delivered.compareAndSet(false, true)) continuation.resume(result)
    }
}
