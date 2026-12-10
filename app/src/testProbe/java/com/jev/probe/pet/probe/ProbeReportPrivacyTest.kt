package com.jev.probe.pet.probe

import com.jev.probe.probe.ProbeFixture
import com.jev.probe.probe.ProbeObservedNode
import com.jev.probe.probe.ProbeReport
import com.jev.probe.probe.ProbeReportJson
import com.jev.probe.probe.ProbeReportWriter
import com.jev.probe.probe.ProbeTreeInspector
import com.jev.probe.probe.ProbeTreeMetrics
import com.jev.probe.probe.TargetKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ProbeReportPrivacyTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun report_never_serializes_node_or_ocr_text() {
        val secret = "真实姓名-账号-13800000000"
        val metrics = ProbeTreeInspector.inspect(listOf(
            ProbeObservedNode(text = secret, contentDescription = secret, side = null),
            ProbeObservedNode(text = "探针甲一号", contentDescription = null, side = "other")
        ))
        val json = ProbeReportJson.encode(ProbeReportFixtures.from(metrics))
        assertFalse(json.contains(secret))
        ProbeFixture.expectedMessages.forEach { assertFalse(json.contains(it.text)) }
        assertFalse(json.contains("contentDescription"))
    }

    @Test fun writer_keeps_report_inside_private_report_directory() {
        val report = ProbeReportFixtures.from(ProbeTreeInspector.inspect(emptyList()))
        val file = ProbeReportWriter(temporaryFolder.root).write(report)
        assertTrue(file.isFile)
        assertTrue(file.canonicalPath.startsWith(temporaryFolder.root.canonicalPath))
        assertFalse(file.readText().contains("探针甲一号"))
    }
}

object ProbeReportFixtures {
    fun from(metrics: ProbeTreeMetrics) = ProbeReport(
        group = "A", serviceClassName = "com.jev.probe.probe.PlainAccessibilityService",
        isAccessibilityTool = false, capturedAtEpochMs = 1L,
        deviceManufacturer = "Test", deviceModel = "Test", androidApi = 35,
        targetPackage = "com.tencent.mm", targetKind = TargetKind.WECHAT_CHAT,
        rootPresent = true, nodeCount = metrics.nodeCount, textNodeCount = metrics.textNodeCount,
        expectedNodeMatches = metrics.expectedNodeMatches, expectedMessageCount = 3,
        titleAvailable = metrics.titleAvailable, inputAvailable = metrics.inputAvailable,
        nodeSideCorrect = metrics.nodeSideCorrect, screenshotSucceeded = false,
        screenshotFailureCode = null, ocrDurationMs = null, expectedOcrMatches = 0,
        ocrSideCorrect = 0, failureReason = null
    )
}
