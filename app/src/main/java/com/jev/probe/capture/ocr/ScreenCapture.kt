package com.jev.probe.capture.ocr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class ScreenCapture(
    private val driver: ScreenshotDriver,
    private val leaseFactory: OverlayVisibilityLeaseFactory,
    private val clock: MonotonicClock,
    private val hideSettleMs: Long = 120,
    private val timeoutMs: Long = 3_000,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val mutex = Mutex()
    private var lastAttemptAt = Long.MIN_VALUE
    private var failStreak = 0

    suspend fun capture(): ScreenshotResult = withContext(mainDispatcher) {
        mutex.withLock {
            val now = clock.elapsedRealtime()
            if (lastAttemptAt != Long.MIN_VALUE && now - lastAttemptAt < requiredInterval()) {
                return@withLock ScreenshotResult.Failed(CODE_THROTTLED, humanMessage(CODE_THROTTLED))
            }
            lastAttemptAt = now
            val lease = IdempotentOverlayVisibilityLease(leaseFactory.acquire())
            try {
                delay(hideSettleMs)
                val result = withTimeout(timeoutMs) { driver.capture() }
                record(result)
                result
            } catch (_: TimeoutCancellationException) {
                ScreenshotResult.Failed(CODE_TIMEOUT, humanMessage(CODE_TIMEOUT)).also(::record)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                ScreenshotResult.Failed(CODE_INTERNAL, humanMessage(CODE_INTERNAL)).also(::record)
            } finally {
                lease.close()
            }
        }
    }

    private fun record(result: ScreenshotResult) {
        failStreak = if (result is ScreenshotResult.Ok) 0 else (failStreak + 1).coerceAtMost(6)
    }

    private fun requiredInterval(): Long = if (failStreak == 0) 1_000 else
        (1_000L shl (failStreak - 1)).coerceAtMost(30_000)

    companion object {
        const val CODE_THROTTLED = -1
        const val CODE_TIMEOUT = -2
        const val CODE_INTERNAL = 1

        fun humanMessage(code: Int): String = when (code) {
            CODE_THROTTLED -> "截屏太频繁"
            CODE_TIMEOUT -> "截屏超时"
            2 -> "请在设置里重新开启无障碍服务的截屏权限"
            3 -> "截屏太频繁，请稍后重试"
            6 -> "当前窗口受保护，无法截屏"
            else -> "截屏失败，请稍后重试"
        }
    }

}
