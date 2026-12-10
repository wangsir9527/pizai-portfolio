package com.jev.probe.probe

import com.jev.probe.capture.ocr.ScreenCapture
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Owns a screenshot frame until one callback accepts it, or closes it on cancellation. */
class ProbeScreenshotTask(
    private val scope: CoroutineScope,
    private val capture: suspend () -> ProbeShotResult
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private var active: Job? = null

    fun start(callback: (ProbeShotResult) -> Unit) {
        if (closed.get() || active?.isActive == true) return
        active = scope.launch {
            val shot = try { capture() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Throwable) { ProbeShotResult.Failed(ScreenCapture.CODE_INTERNAL) }
            var transferred = false
            try {
                currentCoroutineContext().ensureActive()
                if (!closed.get()) {
                    transferred = true
                    try { callback(shot) } catch (_: Throwable) { /* The callback now owns the frame. */ }
                }
            } finally {
                if (!transferred && shot is ProbeShotResult.Captured) shot.frame.close()
            }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) active?.cancel()
    }
}
