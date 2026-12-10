package com.jev.probe.pet.voice

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceSerialWorkerTest {
    @Test fun `native cleanup failure cannot escape worker or leave its thread running`() = runBlocking {
        withTimeout(5000) {
            val worker = VoiceSerialWorker()
            val escaped = AtomicReference<Throwable?>()
            val thread = worker.run {
                Thread.currentThread().also { current ->
                    current.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error -> escaped.set(error) }
                }
            }
            worker.close { throw IllegalStateException("Native release failed") }
            thread.join(4000)
            assertFalse("Worker dispatcher was not closed", thread.isAlive)
            assertNull("Cleanup error escaped into an uncaught coroutine exception", escaped.get())
        }
    }

    @Test fun `close waits for suspended operation cleanup before releasing native engine`() = runBlocking {
        withTimeout(5000) {
            val worker = VoiceSerialWorker()
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val order = CopyOnWriteArrayList<String>()
            val operation = async {
                worker.run {
                    entered.complete(Unit)
                    try { finish.await() } finally { order.add("stream") }
                }
            }
            entered.await()
            worker.close { order.add("engine"); released.complete(Unit) }
            assertFalse(released.isCompleted)
            finish.complete(Unit)
            operation.await()
            released.await()
            assertEquals(listOf("stream", "engine"), order)
        }
    }

    @Test fun `closed worker rejects new work and releases engine only once`() = runBlocking {
        withTimeout(5000) {
            val worker = VoiceSerialWorker()
            val released = CompletableDeferred<Unit>()
            var releases = 0
            worker.close { releases++; released.complete(Unit) }
            worker.close { releases++ }
            released.await()
            val attempted = async { worker.run { fail("Closed worker must reject operation") } }
            attempted.join()
            assertTrue(attempted.isCancelled)
            assertEquals(1, releases)
        }
    }
}
