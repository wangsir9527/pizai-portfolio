package com.jev.probe.pet.voice

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared by the two local capture engines, not by TTS or model preparation. */
class VoiceCaptureGate {
    private val safe = AtomicBoolean(true)
    private val capture = Mutex()
    val isSafe: Boolean get() = safe.get()

    suspend fun <T> runCapture(operation: suspend () -> T): T = capture.withLock {
        currentCoroutineContext().ensureActive()
        if (!isSafe) throw VoiceException(VoiceProblem.AUDIO_BUSY)
        // The lock is held across suspension and all worker finally blocks, in either direction.
        operation()
    }

    fun releaseFailed(vararg resources: Any?) {
        safe.set(false)
        // Sherpa's finalizer can retry a failed native delete. Keep unknown pointers alive rather
        // than let GC destroy an engine before its failed stream. Recovery is process restart.
        val retained = resources.filterNotNull()
        if (retained.isNotEmpty()) quarantined.add(retained)
    }

    companion object {
        val shared = VoiceCaptureGate()
        private val quarantined = ConcurrentLinkedQueue<List<Any>>()
    }
}
