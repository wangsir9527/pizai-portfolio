package com.jev.probe.pet.capture.ocr

import com.jev.probe.capture.ocr.CallbackResourceTransfer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CallbackResourceTransferTest {
    @Test fun cancellation_after_conversion_releases_copied_result_and_buffer_once() = runTest {
        var bridge: CallbackResourceTransfer<Buffer, Copy>? = null
        var releases = 0
        val waiting = async {
            suspendCancellableCoroutine<Copy> { continuation ->
                bridge = CallbackResourceTransfer(continuation) { releases++ }
            }
        }
        runCurrent()
        val frame = Buffer()
        bridge!!.success(frame) { Copy() }
        waiting.cancel()
        runCurrent()
        assertEquals(1, frame.closes)
        assertEquals(1, releases)
    }

    @Test fun duplicate_and_late_buffers_are_each_closed_without_second_result() = runTest {
        var bridge: CallbackResourceTransfer<Buffer, Copy>? = null
        var releases = 0
        val waiting = async {
            suspendCancellableCoroutine<Copy> { continuation ->
                bridge = CallbackResourceTransfer(continuation) { releases++ }
            }
        }
        runCurrent()
        val first = Buffer()
        val duplicate = Buffer()
        bridge!!.success(first) { Copy() }
        bridge!!.success(duplicate) { Copy() }
        runCurrent()
        waiting.await()
        assertEquals(1, first.closes)
        assertEquals(1, duplicate.closes)
        assertEquals(0, releases)
    }

    @Test fun conversion_throw_closes_frame_and_can_deliver_failure() = runTest {
        var bridge: CallbackResourceTransfer<Buffer, Copy>? = null
        val waiting = async {
            suspendCancellableCoroutine<Copy> { continuation ->
                bridge = CallbackResourceTransfer(continuation) { }
            }
        }
        runCurrent()
        val frame = Buffer()
        try {
            bridge!!.success(frame) { throw IllegalStateException("conversion failed") }
        } catch (_: IllegalStateException) {
            bridge!!.failure(Copy())
        }
        runCurrent()
        waiting.await()
        assertEquals(1, frame.closes)
    }

    @Test fun cancelled_before_late_callback_closes_frame_without_converting() = runTest {
        var bridge: CallbackResourceTransfer<Buffer, Copy>? = null
        val waiting = async {
            suspendCancellableCoroutine<Copy> { continuation ->
                bridge = CallbackResourceTransfer(continuation) { }
            }
        }
        runCurrent()
        waiting.cancel()
        val frame = Buffer()
        var conversions = 0
        bridge!!.success(frame) { conversions++; Copy() }
        assertEquals(1, frame.closes)
        assertEquals(0, conversions)
    }

    private class Buffer : AutoCloseable {
        var closes = 0
        override fun close() { closes++ }
    }
    private class Copy
}
