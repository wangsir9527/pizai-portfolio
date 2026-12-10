package com.jev.probe.pet.capture.ocr

import android.graphics.Rect
import com.jev.probe.capture.ocr.*
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.core.BubbleRect
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OcrCaptureCoordinatorTest {
    @Test fun active_a_then_pending_b_and_c_emits_only_c() = runTest {
        val worker = ControllableWorker()
        val emitted = mutableListOf<OcrCaptureOutcome>()
        val coordinator = coordinator(worker, emitted) { _, _ -> true }
        coordinator.submit(intent("A")); runCurrent()
        coordinator.submit(intent("B"))
        coordinator.submit(intent("C"))
        worker.complete("A", snapshot("old")); runCurrent()
        worker.complete("C", snapshot("current")); advanceUntilIdle()
        assertEquals(listOf("C"), emitted.filterIsInstance<OcrCaptureOutcome.Completed>().map { it.request.signature })
        assertEquals(listOf("A", "C"), worker.started)
    }

    @Test fun timeout_of_never_completing_a_starts_latest_c() = runTest {
        val worker = ControllableWorker()
        val emitted = mutableListOf<OcrCaptureOutcome>()
        val coordinator = coordinator(worker, emitted) { _, _ -> true }
        coordinator.submit(intent("A")); runCurrent()
        coordinator.submit(intent("B"))
        coordinator.submit(intent("C"))
        advanceTimeBy(15_001); runCurrent()
        assertEquals(listOf("A", "C"), worker.started)
        worker.complete("C", snapshot("current")); advanceUntilIdle()
        assertEquals(listOf("C"), emitted.filterIsInstance<OcrCaptureOutcome.Completed>().map { it.request.signature })
    }

    @Test fun changed_window_drops_late_success_and_failure() = runTest {
        val worker = ControllableWorker()
        val emitted = mutableListOf<OcrCaptureOutcome>()
        var current = WindowIdentity("com.tencent.mm", 7)
        val coordinator = coordinator(worker, emitted) { window, _ -> window == current }
        coordinator.submit(intent("A")); runCurrent()
        current = WindowIdentity("com.tencent.mobileqq", 8)
        worker.complete("A", snapshot("old")); advanceUntilIdle()
        assertTrue(emitted.isEmpty())
        coordinator.submit(intent("B", current)); runCurrent()
        worker.fail("B"); advanceUntilIdle()
        assertEquals(1, emitted.filterIsInstance<OcrCaptureOutcome.Failed>().size)
    }

    @Test fun same_window_with_new_epoch_drops_previous_result() = runTest {
        val worker = ControllableWorker()
        val emitted = mutableListOf<OcrCaptureOutcome>()
        var epoch = 1L
        val coordinator = coordinator(worker, emitted) { _, requestedEpoch -> requestedEpoch == epoch }
        coordinator.submit(intent("A")); runCurrent()
        epoch = 2L
        worker.complete("A", snapshot("old")); advanceUntilIdle()
        assertTrue(emitted.isEmpty())
    }

    @Test fun empty_rect_success_allows_new_event_while_active_duplicate_is_coalesced() = runTest {
        val worker = ControllableWorker()
        val emitted = mutableListOf<OcrCaptureOutcome>()
        val coordinator = coordinator(worker, emitted) { _, _ -> true }
        coordinator.submit(intent("A")); runCurrent()
        coordinator.submit(intent("A")); runCurrent()
        assertEquals(listOf("A"), worker.started)
        worker.fail("A"); runCurrent()
        coordinator.submit(intent("A")); runCurrent()
        assertEquals(listOf("A", "A"), worker.started)
        worker.complete("A", snapshot("ok")); runCurrent()
        coordinator.submit(intent("A")); runCurrent()
        assertEquals(3, worker.started.size)
        worker.complete("A", snapshot("new")); runCurrent()
        coordinator.submit(intent("A", manual = true)); runCurrent()
        assertEquals(4, worker.started.size)
    }

    @Test fun rect_success_is_still_deduplicated() = runTest {
        val worker = ControllableWorker()
        val coordinator = coordinator(worker, mutableListOf()) { _, _ -> true }
        val intent = OcrCaptureIntent(WindowIdentity("com.ss.android.lark", 7), 1, "小王",
            listOf(BubbleRect(Rect().apply { left = 1; right = 10; bottom = 10 }, "other")), false, "rect")
        coordinator.submit(intent); runCurrent()
        worker.complete("rect", snapshot("ok")); runCurrent()
        coordinator.submit(intent); runCurrent()
        assertEquals(1, worker.started.size)
    }

    private fun kotlinx.coroutines.test.TestScope.coordinator(
        worker: OcrCaptureWorker,
        emitted: MutableList<OcrCaptureOutcome>,
        isCurrent: (WindowIdentity, Long) -> Boolean
    ): OcrCaptureCoordinator {
        var id = 0
        return OcrCaptureCoordinator(this, StandardTestDispatcher(testScheduler), worker,
            OcrRequestIdSource { "ocr-${++id}" }, isCurrent, emitted::add)
    }

    private fun intent(signature: String, window: WindowIdentity = WindowIdentity("com.tencent.mm", 7), manual: Boolean = false) =
        OcrCaptureIntent(window, 1, "小王", emptyList(), manual, signature)
    private fun snapshot(text: String) = ChatSnapshot("小王", listOf(Msg("other", text)))

    private class ControllableWorker : OcrCaptureWorker {
        val started = mutableListOf<String>()
        private val pending = mutableMapOf<String, ArrayDeque<CompletableDeferred<OcrCaptureOutcome>>>()
        override suspend fun capture(request: OcrCaptureRequest): OcrCaptureOutcome {
            started += request.signature
            val deferred = CompletableDeferred<OcrCaptureOutcome>()
            pending.getOrPut(request.signature) { ArrayDeque() }.addLast(deferred)
            startedRequests.getOrPut(request.signature) { ArrayDeque() }.addLast(request)
            return deferred.await()
        }
        fun complete(signature: String, snapshot: ChatSnapshot) {
            val request = requests(signature)
            request.first.complete(OcrCaptureOutcome.Completed(request.second, snapshot))
        }
        fun fail(signature: String) {
            val request = requests(signature)
            request.first.complete(OcrCaptureOutcome.Failed(request.second, "TEST", "重试", true))
        }
        private val startedRequests = mutableMapOf<String, ArrayDeque<OcrCaptureRequest>>()
        private fun requests(signature: String): Pair<CompletableDeferred<OcrCaptureOutcome>, OcrCaptureRequest> =
            pending.getValue(signature).removeFirst() to startedRequests.getValue(signature).removeFirst()
    }
}
