package com.jev.probe.pet.probe

import com.jev.probe.probe.ProbeCaptureOperations
import com.jev.probe.probe.ProbeCaptureRunner
import com.jev.probe.probe.ProbeManualCaptureController
import com.jev.probe.probe.ProbeFrame
import com.jev.probe.probe.ProbeIdentity
import com.jev.probe.probe.ProbeObservation
import com.jev.probe.probe.ProbeObservedNode
import com.jev.probe.probe.ProbeOcrMetrics
import com.jev.probe.probe.ProbeFailureReason
import com.jev.probe.probe.ProbeReport
import com.jev.probe.probe.ProbeReportJson
import com.jev.probe.probe.ProbeShotResult
import com.jev.probe.probe.ProbeTreeInspector
import com.jev.probe.probe.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeCaptureRunnerTest {
    @Test fun node_exception_writes_one_internal_error_and_completes() {
        val fake = FakeOperations().apply { failAt = "observe" }
        var completions = 0
        ProbeCaptureRunner(fake).capture(TargetKind.WECHAT_CHAT) { completions++ }
        assertEquals(1, fake.reports.size)
        assertEquals(ProbeFailureReason.INTERNAL_ERROR, fake.reports.single().failureReason)
        assertEquals(1, completions)
    }

    @Test fun screenshot_exception_writes_one_internal_error_and_completes() {
        val fake = FakeOperations().apply { failAt = "screenshot" }
        var completions = 0
        ProbeCaptureRunner(fake).capture(TargetKind.WECHAT_CHAT) { completions++ }
        assertEquals(1, fake.reports.size)
        assertEquals(ProbeFailureReason.INTERNAL_ERROR, fake.reports.single().failureReason)
        assertEquals(1, completions)
    }

    @Test fun ocr_exception_closes_frame_writes_once_and_completes() {
        val fake = FakeOperations().apply { failAt = "ocr" }
        var completions = 0
        ProbeCaptureRunner(fake).capture(TargetKind.WECHAT_CHAT) { completions++ }
        assertEquals(1, fake.frame.closes)
        assertEquals(1, fake.reports.size)
        assertEquals(ProbeFailureReason.INTERNAL_ERROR, fake.reports.single().failureReason)
        assertEquals(1, completions)
    }

    @Test fun successful_capture_closes_frame_and_records_only_metrics() {
        val fake = FakeOperations()
        var completions = 0
        ProbeCaptureRunner(fake).capture(TargetKind.WECHAT_CHAT) { completions++ }
        assertEquals(1, fake.frame.closes)
        assertEquals(1, fake.reports.size)
        assertEquals(2, fake.reports.single().expectedOcrMatches)
        assertFalse(fake.reports.single().failureReason != null)
        assertEquals(1, completions)
    }

    @Test fun asynchronous_ocr_failure_writes_one_redacted_internal_error() {
        val fake = FakeOperations().apply { deferOcr = true }
        var completions = 0
        ProbeCaptureRunner(fake).capture(TargetKind.WECHAT_CHAT) { completions++ }
        assertEquals(0, fake.frame.closes)
        assertEquals(0, fake.reports.size)
        assertEquals(0, completions)
        fake.pendingOcr!!.invoke(Result.failure(IllegalStateException("private OCR content")))
        assertEquals(1, fake.frame.closes)
        assertEquals(1, fake.reports.size)
        assertEquals(ProbeFailureReason.INTERNAL_ERROR, fake.reports.single().failureReason)
        assertFalse(ProbeReportJson.encode(fake.reports.single()).contains("private OCR content"))
        assertEquals(1, completions)
    }

    @Test fun matching_header_on_wrong_package_does_not_claim_chat_title() {
        val fake = FakeOperations().apply {
            observedPackage = "com.unrelated.app"
            observedMetrics = ProbeTreeInspector.inspect(listOf(
                ProbeObservedNode("皮崽探针会话", null, null, isTitle = true)
            ))
        }
        ProbeCaptureRunner(fake).capture(TargetKind.WECHAT_CHAT) {}
        assertFalse(fake.reports.single().titleAvailable)
    }

    @Test fun destroy_during_screenshot_releases_busy_and_discards_late_frame_once() {
        val fake = FakeOperations().apply { deferScreenshot = true }
        val runner = ProbeCaptureRunner(fake)
        var completions = 0
        runner.capture(TargetKind.WECHAT_CHAT) { completions++ }
        runner.cancel()
        assertEquals(1, completions)
        assertEquals(1, fake.closeCalls)
        assertTrue(fake.reports.isEmpty())
        fake.pendingShot!!.invoke(ProbeShotResult.Captured(fake.frame))
        assertEquals(1, fake.frame.closes)
        assertEquals(1, completions)
        assertTrue(fake.reports.isEmpty())
    }

    @Test fun destroy_during_ocr_closes_owned_frame_and_ignores_late_completion() {
        val fake = FakeOperations().apply { deferOcr = true }
        val runner = ProbeCaptureRunner(fake)
        var completions = 0
        runner.capture(TargetKind.WECHAT_CHAT) { completions++ }
        runner.cancel()
        fake.pendingOcr!!.invoke(Result.success(ProbeOcrMetrics(3, 18, 2, 1)))
        assertEquals(1, fake.frame.closes)
        assertEquals(1, fake.closeCalls)
        assertEquals(1, completions)
        assertTrue(fake.reports.isEmpty())
    }

    @Test fun runner_cancel_releases_manual_controller_busy_state() {
        val fake = FakeOperations().apply { deferScreenshot = true }
        val runner = ProbeCaptureRunner(fake)
        var scheduled: (() -> Unit)? = null
        val controller = ProbeManualCaptureController(
            schedule = { _, action -> scheduled = action },
            capture = { target, done -> runner.capture(target, done) }
        )
        assertTrue(controller.request(TargetKind.WECHAT_CHAT))
        scheduled!!.invoke()
        assertFalse(controller.request(TargetKind.SYSTEM_SETTINGS))
        runner.cancel()
        assertTrue(controller.request(TargetKind.SYSTEM_SETTINGS))
    }

    private class FakeFrame : ProbeFrame {
        var closes = 0
        override fun close() { closes++ }
    }

    private class FakeOperations : ProbeCaptureOperations {
        override val identity = ProbeIdentity("A", "test.Service", false, "Test", "Model", 35)
        val frame = FakeFrame()
        val reports = mutableListOf<ProbeReport>()
        var failAt: String? = null
        var deferOcr = false
        var deferScreenshot = false
        var pendingShot: ((ProbeShotResult) -> Unit)? = null
        var closeCalls = 0
        var pendingOcr: ((Result<ProbeOcrMetrics>) -> Unit)? = null
        var observedPackage = "com.tencent.mm"
        var observedMetrics = ProbeTreeInspector.inspect(emptyList())

        override fun observe(target: TargetKind): ProbeObservation {
            if (failAt == "observe") error("private screen content")
            return ProbeObservation(observedPackage, true, observedMetrics)
        }

        override fun screenshot(callback: (ProbeShotResult) -> Unit) {
            if (failAt == "screenshot") error("private screenshot content")
            if (deferScreenshot) { pendingShot = callback; return }
            callback(ProbeShotResult.Captured(frame))
        }

        override fun close() { closeCalls++ }

        override fun recognize(frame: ProbeFrame, callback: (Result<ProbeOcrMetrics>) -> Unit) {
            if (failAt == "ocr") error("private OCR content")
            if (deferOcr) { pendingOcr = callback; return }
            callback(Result.success(ProbeOcrMetrics(3, 18, 2, 1)))
        }

        override fun write(report: ProbeReport) { reports += report }
    }
}
