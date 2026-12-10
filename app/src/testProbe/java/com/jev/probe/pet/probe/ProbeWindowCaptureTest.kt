package com.jev.probe.pet.probe

import com.jev.probe.probe.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProbeWindowCaptureTest {
    @Test fun window_scan_writes_comparison_without_requesting_screenshot_or_ocr() {
        val operations = WindowOperations()
        var completions = 0
        ProbeCaptureRunner(operations).capture(TargetKind.WECHAT_WINDOWS) { completions++ }

        assertFalse("The new entry must never request a screenshot", operations.screenshotRequested)
        assertEquals(1, completions)
        val report = operations.reports.single()
        assertEquals(2, report.schemaVersion)
        assertEquals(0, report.expectedNodeMatches)
        assertEquals(3, report.windowScan!!.windows[1].metrics!!.expectedNodeMatches)
        val json = JSONObject(ProbeReportJson.encode(report))
        assertEquals("WINDOW_NODES_ONLY", json.getString("captureMode"))
        assertEquals(2, json.getJSONObject("windowScan").getJSONArray("windows").length())
        assertFalse(report.screenshotSucceeded)
        assertNull(report.ocrDurationMs)
    }

    @Test fun enumeration_failure_is_reported_not_misrepresented_as_all_windows_empty() {
        val operations = WindowOperations().apply {
            scan = scan.copy(windows = emptyList(), listedWindowCount = null, enumerationFailed = true)
        }
        ProbeCaptureRunner(operations).capture(TargetKind.WECHAT_WINDOWS) {}
        assertEquals("A failed enumeration must still complete its report", 1, operations.reports.size)
        assertEquals(ProbeFailureReason.WINDOW_ENUMERATION_FAILED, operations.reports.single().failureReason)
    }

    @Test fun wrong_foreground_target_is_not_a_valid_negative_wechat_result() {
        val operations = WindowOperations().apply {
            scan = ProbeWindowScan(activeRoot = ProbeWindowResult(rootPresent = true,
                targetPackageMatched = false, failureReason = ProbeWindowFailure.TARGET_MISMATCH))
        }
        ProbeCaptureRunner(operations).capture(TargetKind.WECHAT_WINDOWS) {}
        assertEquals("Wrong foreground must be reported, not silently discarded", 1, operations.reports.size)
        assertEquals(ProbeFailureReason.TARGET_MISMATCH, operations.reports.single().failureReason)
        assertNull(operations.reports.single().windowScan!!.listedWindowCount)
    }

    @Test fun window_report_never_serializes_observed_text_titles_or_exception_messages() {
        val secret = "私人内容不得保存-13800000000"
        val metrics = ProbeTreeInspector.inspect(listOf(
            ProbeObservedNode(secret, secret, null), ProbeObservedNode("探针甲一号", null, null)))
        val operations = WindowOperations().apply {
            scan = scan.copy(windows = listOf(ProbeWindowResult(windowId = 7,
                rootPresent = true, targetPackageMatched = true, metrics = metrics)))
        }
        ProbeCaptureRunner(operations).capture(TargetKind.WECHAT_WINDOWS) {}
        assertEquals("Nodes-only capture must write one metrics report", 1, operations.reports.size)
        val json = ProbeReportJson.encode(operations.reports.single())
        assertTrue(JSONObject(json).has("windowScan"))
        assertFalse(json.contains(secret))
        assertFalse(json.contains("探针甲一号"))
        assertFalse(json.contains("contentDescription"))
    }

    private class WindowOperations : ProbeCaptureOperations {
        override val identity = ProbeIdentity("D", "test.Service", true, "Test", "Model", 35)
        private val empty = ProbeTreeMetrics(1, 0, 0, 0, false, false, false)
        var scan = ProbeWindowScan(
            activeRoot = ProbeWindowResult(windowId = 7, rootPresent = true,
                targetPackageMatched = true, metrics = empty),
            listedWindowCount = 2,
            windows = listOf(
                ProbeWindowResult(windowId = 7, rootPresent = true, targetPackageMatched = true, metrics = empty),
                ProbeWindowResult(windowId = 8, rootPresent = true, targetPackageMatched = true,
                    metrics = ProbeTreeMetrics(4, 3, 3, 0, false, false, false))))
        val reports = mutableListOf<ProbeReport>()
        var screenshotRequested = false
        override fun observe(target: TargetKind) = ProbeObservation("com.tencent.mm", true, empty)
        override fun observeWindows() = scan
        override fun screenshot(callback: (ProbeShotResult) -> Unit) { screenshotRequested = true }
        override fun recognize(frame: ProbeFrame, callback: (Result<ProbeOcrMetrics>) -> Unit) = error("OCR forbidden")
        override fun write(report: ProbeReport) { reports += report }
    }
}
