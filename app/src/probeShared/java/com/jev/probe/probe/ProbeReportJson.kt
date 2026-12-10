package com.jev.probe.probe

import org.json.JSONObject
import org.json.JSONArray

object ProbeReportJson {
    fun encode(report: ProbeReport): String = JSONObject().apply {
        put("schemaVersion", report.schemaVersion)
        put("group", report.group)
        put("serviceClassName", report.serviceClassName)
        put("isAccessibilityTool", report.isAccessibilityTool)
        put("capturedAtEpochMs", report.capturedAtEpochMs)
        put("deviceManufacturer", report.deviceManufacturer)
        put("deviceModel", report.deviceModel)
        put("androidApi", report.androidApi)
        put("targetPackage", report.targetPackage)
        put("targetKind", report.targetKind.name)
        put("rootPresent", report.rootPresent)
        put("nodeCount", report.nodeCount)
        put("textNodeCount", report.textNodeCount)
        put("expectedNodeMatches", report.expectedNodeMatches)
        put("expectedMessageCount", report.expectedMessageCount)
        put("titleAvailable", report.titleAvailable)
        put("inputAvailable", report.inputAvailable)
        put("nodeSideCorrect", report.nodeSideCorrect)
        put("screenshotSucceeded", report.screenshotSucceeded)
        put("screenshotFailureCode", report.screenshotFailureCode ?: JSONObject.NULL)
        put("ocrDurationMs", report.ocrDurationMs ?: JSONObject.NULL)
        put("expectedOcrMatches", report.expectedOcrMatches)
        put("ocrSideCorrect", report.ocrSideCorrect)
        put("failureReason", report.failureReason?.name ?: JSONObject.NULL)
        if (report.targetKind == TargetKind.WECHAT_WINDOWS) {
            put("captureMode", "WINDOW_NODES_ONLY")
            put("windowScan", report.windowScan?.let { scan -> JSONObject().apply {
                put("activeRoot", scan.activeRoot?.let(::windowJson) ?: JSONObject.NULL)
                put("listedWindowCount", scan.listedWindowCount ?: JSONObject.NULL)
                put("windowLimitReached", scan.windowLimitReached)
                put("enumerationFailed", scan.enumerationFailed)
                put("foregroundFailure", scan.foregroundFailure?.name ?: JSONObject.NULL)
                put("windows", JSONArray().apply { scan.windows.forEach { put(windowJson(it)) } })
            } } ?: JSONObject.NULL)
        }
    }.toString()

    private fun windowJson(window: ProbeWindowResult) = JSONObject().apply {
        put("windowId", window.windowId ?: JSONObject.NULL)
        put("type", window.type ?: JSONObject.NULL)
        put("layer", window.layer ?: JSONObject.NULL)
        put("active", window.active ?: JSONObject.NULL)
        put("focused", window.focused ?: JSONObject.NULL)
        put("rootPresent", window.rootPresent)
        put("targetPackageMatched", window.targetPackageMatched)
        put("failureReason", window.failureReason?.name ?: JSONObject.NULL)
        put("attemptedNodeCount", window.attemptedNodeCount)
        put("metrics", window.metrics?.let { metrics -> JSONObject().apply {
            put("nodeCount", metrics.nodeCount)
            put("textNodeCount", metrics.textNodeCount)
            put("expectedNodeMatches", metrics.expectedNodeMatches)
            put("nodeSideCorrect", metrics.nodeSideCorrect)
            put("titleAvailable", metrics.titleAvailable)
            put("inputAvailable", metrics.inputAvailable)
            put("nodeLimitReached", metrics.nodeLimitReached)
            put("excludedNodeCount", metrics.excludedNodeCount)
        } } ?: JSONObject.NULL)
    }
}
