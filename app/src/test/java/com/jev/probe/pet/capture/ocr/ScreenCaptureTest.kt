package com.jev.probe.pet.capture.ocr

import com.jev.probe.capture.ocr.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenCaptureTest {
    @Test fun closes_visibility_lease_once_on_timeout_and_late_result() = runTest {
        val lease = CountingLease()
        val driver = ControllableScreenshotDriver()
        val capture = ScreenCapture(driver, OverlayVisibilityLeaseFactory { lease }, MonotonicClock { testScheduler.currentTime }, mainDispatcher = StandardTestDispatcher(testScheduler))

        val deferred = async { capture.capture() }
        advanceTimeBy(3_121)
        runCurrent()
        assertTrue(deferred.await() is ScreenshotResult.Failed)
        driver.complete(ScreenshotResult.Failed(1, "ignored late result"))
        assertEquals(1, lease.closeCount)
    }

    @Test fun closes_visibility_lease_once_when_driver_fails() = runTest {
        val lease = CountingLease()
        val driver = ControllableScreenshotDriver()
        val capture = ScreenCapture(driver, OverlayVisibilityLeaseFactory { lease }, MonotonicClock { testScheduler.currentTime }, mainDispatcher = StandardTestDispatcher(testScheduler))
        val deferred = async { capture.capture() }
        advanceTimeBy(120)
        runCurrent()
        driver.complete(ScreenshotResult.Failed(6, "受保护窗口"))
        assertTrue(deferred.await() is ScreenshotResult.Failed)
        assertEquals(1, lease.closeCount)
    }

    @Test fun cancellation_always_restores_visibility() = runTest {
        val lease = CountingLease()
        val driver = ControllableScreenshotDriver()
        val capture = ScreenCapture(driver, OverlayVisibilityLeaseFactory { lease }, MonotonicClock { testScheduler.currentTime }, mainDispatcher = StandardTestDispatcher(testScheduler))
        val deferred = async { capture.capture() }
        advanceTimeBy(120)
        runCurrent()
        deferred.cancel()
        runCurrent()
        assertEquals(1, lease.closeCount)
    }

    @Test fun throttled_request_never_acquires_a_second_lease() = runTest {
        val lease = CountingLease()
        var acquireCount = 0
        val driver = ControllableScreenshotDriver()
        val capture = ScreenCapture(driver, OverlayVisibilityLeaseFactory {
            acquireCount++; lease
        }, MonotonicClock { testScheduler.currentTime },
            mainDispatcher = StandardTestDispatcher(testScheduler))
        val first = async { capture.capture() }
        advanceTimeBy(120); runCurrent()
        driver.complete(ScreenshotResult.Failed(6, "受保护窗口"))
        first.await()
        assertEquals(ScreenCapture.CODE_THROTTLED, (capture.capture() as ScreenshotResult.Failed).code)
        assertEquals(1, acquireCount)
        assertEquals(1, lease.closeCount)
    }

    @Test fun synchronous_driver_exception_closes_acquired_lease_once() = runTest {
        val lease = CountingLease()
        val capture = ScreenCapture(ScreenshotDriver { error("driver failed synchronously") },
            OverlayVisibilityLeaseFactory { lease }, MonotonicClock { testScheduler.currentTime },
            mainDispatcher = StandardTestDispatcher(testScheduler))
        val deferred = async { capture.capture() }
        advanceTimeBy(120); runCurrent()
        assertEquals(ScreenCapture.CODE_INTERNAL, (deferred.await() as ScreenshotResult.Failed).code)
        assertEquals(1, lease.closeCount)
    }

    private class CountingLease : OverlayVisibilityLease {
        var closeCount = 0
        override fun close() { closeCount++ }
    }

    private class ControllableScreenshotDriver : ScreenshotDriver {
        val result = CompletableDeferred<ScreenshotResult>()
        override suspend fun capture(): ScreenshotResult = result.await()
        fun complete(value: ScreenshotResult) { result.complete(value) }
    }
}
