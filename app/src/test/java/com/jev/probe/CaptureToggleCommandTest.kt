package com.jev.probe

import com.jev.probe.capture.CaptureEnablement
import com.jev.probe.capture.CaptureEnablementResult
import com.jev.probe.capture.CaptureRuntimeFence
import com.jev.probe.settings.CaptureEnabledWriteResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureToggleCommandTest {
    @Test
    fun cancelled_non_cancellable_toggle_finishes_but_a_late_generation_never_publishes() =
        runBlocking {
            val main = Executors.newSingleThreadExecutor { Thread(it, "toggle-main") }
                .asCoroutineDispatcher()
            val io = Executors.newSingleThreadExecutor { Thread(it, "toggle-io") }
                .asCoroutineDispatcher()
            val scope = CoroutineScope(SupervisorJob() + main)
            val writeEntered = CountDownLatch(1)
            val releaseWrite = CountDownLatch(1)
            val generation = AtomicLong(1L)
            val enabled = AtomicBoolean(false)
            val published = AtomicReference<CaptureEnablementResult?>()
            try {
                val fence = CaptureRuntimeFence<Session>(
                    stopAndJoin = {},
                    processScope = scope
                )
                val registration = withContext(main) {
                    fence.registerService(Any(), enabled = enabled::get) { Session }
                }
                withContext(main) { fence.completeStartupAndStart(registration) }
                val controller = CaptureEnablement(
                    persistEnabled = { value ->
                        writeEntered.countDown()
                        check(releaseWrite.await(5, TimeUnit.SECONDS))
                        enabled.set(value)
                        CaptureEnabledWriteResult.Saved
                    },
                    captureFence = fence,
                    stopKeepAlive = {},
                    ioDispatcher = io
                )

                val command = scope.launch {
                    executeCurrentCaptureToggle(
                        generation = 1L,
                        currentGeneration = generation::get,
                        setEnabled = { controller.setEnabled(true) },
                        publish = published::set
                    )
                }
                assertTrue(writeEntered.await(5, TimeUnit.SECONDS))

                generation.incrementAndGet()
                command.cancel()
                releaseWrite.countDown()
                command.join()

                assertTrue(enabled.get())
                assertEquals(Session, fence.current)
                assertNull(published.get())
            } finally {
                releaseWrite.countDown()
                scope.cancel()
                main.close()
                io.close()
            }
        }

    private data object Session
}
