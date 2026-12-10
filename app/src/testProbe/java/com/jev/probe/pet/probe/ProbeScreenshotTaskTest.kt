package com.jev.probe.pet.probe

import com.jev.probe.probe.ProbeFrame
import com.jev.probe.probe.ProbeScreenshotTask
import com.jev.probe.probe.ProbeShotResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProbeScreenshotTaskTest {
    @Test fun close_during_suspend_capture_restores_lease_without_callback() = runTest {
        var leaseCloses = 0
        var callbacks = 0
        val task = ProbeScreenshotTask(this) {
            try { awaitCancellation() }
            finally { leaseCloses++ }
        }
        task.start { callbacks++ }
        runCurrent()
        task.close()
        advanceUntilIdle()
        assertEquals(1, leaseCloses)
        assertEquals(0, callbacks)
    }

    @Test fun noncancellable_late_frame_is_closed_without_delivery() = runTest {
        val gate = CompletableDeferred<Unit>()
        val frame = Frame()
        var callbacks = 0
        val task = ProbeScreenshotTask(this) {
            withContext(NonCancellable) { gate.await() }
            ProbeShotResult.Captured(frame)
        }
        task.start { callbacks++ }
        runCurrent()
        task.close()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, frame.closes)
        assertEquals(0, callbacks)
    }

    @Test fun delivered_frame_has_one_owner_and_close_does_not_redeliver() = runTest {
        val frame = Frame()
        var callbacks = 0
        val task = ProbeScreenshotTask(this) { ProbeShotResult.Captured(frame) }
        task.start { result -> callbacks++; (result as ProbeShotResult.Captured).frame.close() }
        advanceUntilIdle()
        task.close()
        assertEquals(1, callbacks)
        assertEquals(1, frame.closes)
    }

    private class Frame : ProbeFrame {
        var closes = 0
        override fun close() { closes++ }
    }
}
