package com.jev.probe.settings

import com.jev.probe.jev.ApiException
import com.jev.probe.jev.ApiFailureReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SettingsUiSafetyTest {
    @Test fun `connection feedback exposes route status and safe reason but never upstream text`() {
        val text = SettingsConnectionFeedback.failure(
            SettingsTestRoute.REPLY,
            ApiException("回复接口", 401, ApiFailureReason.HTTP_STATUS))

        assertTrue(text.contains("回复接口"))
        assertTrue(text.contains("HTTP 401"))
        assertTrue(text.contains("鉴权未通过"))
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("internal.example"))
        assertFalse(text.contains("private-body"))
    }

    @Test fun `unknown exceptions use a fixed transport reason without exception message`() {
        val text = SettingsConnectionFeedback.failure(
            SettingsTestRoute.JUDGE, IllegalStateException("key=secret at /internal/path"))

        assertEquals("判断接口失败 · 状态不可用 · 网络或连接异常", text)
    }

    @Test fun `cancelled settings task never invokes feedback`() = runTest {
        val started = CompletableDeferred<Unit>()
        var callbacks = 0
        val job = launch {
            runSettingsTask(
                task = { started.complete(Unit); awaitCancellation() },
                onComplete = { callbacks++ })
        }
        started.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(0, callbacks)
    }

    @Test fun `settings task checks cancellation again before feedback`() = runTest {
        var callbacks = 0
        val job = launch {
            runSettingsTask(
                task = {
                    currentCoroutineContext()[Job]!!.cancel()
                    "late-success"
                },
                onComplete = { callbacks++ })
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(0, callbacks)
    }
}
