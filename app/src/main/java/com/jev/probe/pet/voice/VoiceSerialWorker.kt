package com.jev.probe.pet.voice

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A single dispatcher alone is not serial across suspension; the lock also protects native lifetime. */
internal class VoiceSerialWorker {
    private val dispatcher = Executors.newSingleThreadExecutor { task -> Thread(task, "pizai-asr") }.asCoroutineDispatcher()
    private val cleanup = CoroutineScope(SupervisorJob() + dispatcher)
    private val lifetime = Mutex()
    private val closed = AtomicBoolean()

    suspend fun <T> run(operation: suspend () -> T): T {
        checkOpen()
        return withContext(dispatcher) { lifetime.withLock { checkOpen(); operation() } }
    }

    fun close(release: () -> Unit) {
        if (!closed.compareAndSet(false, true)) return
        cleanup.launch {
            try { lifetime.withLock { voiceCleanup(release) } }
            finally { dispatcher.close(); cleanup.cancel() }
        }
    }

    private fun checkOpen() { if (closed.get()) throw CancellationException("Voice worker closed") }
}
