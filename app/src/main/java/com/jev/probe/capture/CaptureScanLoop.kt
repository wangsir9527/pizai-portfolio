package com.jev.probe.capture

import com.jev.probe.core.ChatSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Serial, conflated extraction. The acquired root is owned until extraction completes. */
class CaptureScanLoop<R : Any>(
    scope: CoroutineScope,
    captureDispatcher: CoroutineDispatcher,
    private val mainDispatcher: CoroutineDispatcher,
    private val acquire: suspend (CaptureSignal) -> R?,
    private val extract: suspend (R, CaptureSignal) -> ChatSnapshot?,
    private val release: (R) -> Unit,
    private val deliver: (CaptureSignal, ChatSnapshot?) -> Unit
) : AutoCloseable {
    private val channel = Channel<CaptureSignal>(Channel.CONFLATED)
    private val job: Job = scope.launch(captureDispatcher) {
        for (signal in channel) {
            val lease = RootLease(release)
            val snapshot = try {
                val root = try { withContext(mainDispatcher) { acquire(signal)?.also(lease::hold) } }
                    catch (_: Exception) { null }
                if (root == null) null else try { extract(root, signal) }
                    catch (_: Exception) { null }
            } finally { lease.close() }
            withContext(mainDispatcher) { deliver(signal, snapshot) }
        }
    }

    fun offer(signal: CaptureSignal) { channel.trySend(signal) }

    override fun close() {
        channel.close()
        job.cancel()
    }
}

private class RootLease<R : Any>(private val release: (R) -> Unit) : AutoCloseable {
    private var root: R? = null
    private var closed = false

    @Synchronized fun hold(value: R) {
        if (closed) release(value) else root = value
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        root?.let(release)
        root = null
    }
}
