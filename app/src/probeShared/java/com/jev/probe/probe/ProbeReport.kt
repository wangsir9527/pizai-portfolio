package com.jev.probe.probe

enum class TargetKind { WECHAT_CHAT, SYSTEM_SETTINGS, WECHAT_WINDOWS }

enum class ProbeFailureReason { NO_ROOT, NODE_LIMIT_REACHED, SCREENSHOT_FAILED, OCR_EMPTY, INTERNAL_ERROR,
    TARGET_MISMATCH, WINDOW_ENUMERATION_FAILED, WINDOW_LIMIT_REACHED, PARTIAL_WINDOW_ACCESS }

enum class ProbeWindowFailure { NO_ROOT, TARGET_MISMATCH, READ_FAILED, NODE_LIMIT_REACHED }

/** Window titles, package strings and node text deliberately have no fields here. */
data class ProbeWindowResult(
    val windowId: Int? = null,
    val type: Int? = null,
    val layer: Int? = null,
    val active: Boolean? = null,
    val focused: Boolean? = null,
    val rootPresent: Boolean = false,
    val targetPackageMatched: Boolean = false,
    val metrics: ProbeTreeMetrics? = null,
    val failureReason: ProbeWindowFailure? = null,
    val attemptedNodeCount: Int = metrics?.nodeCount ?: 0
)

data class ProbeWindowScan(
    val activeRoot: ProbeWindowResult? = null,
    val listedWindowCount: Int? = null,
    val windowLimitReached: Boolean = false,
    val enumerationFailed: Boolean = false,
    val windows: List<ProbeWindowResult> = emptyList(),
    val foregroundFailure: ProbeWindowFailure? = null
)

/** This schema has no field capable of holding observed chat or OCR text. */
data class ProbeReport(
    val schemaVersion: Int = 1,
    val group: String,
    val serviceClassName: String,
    val isAccessibilityTool: Boolean,
    val capturedAtEpochMs: Long,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidApi: Int,
    val targetPackage: String,
    val targetKind: TargetKind,
    val rootPresent: Boolean,
    val nodeCount: Int,
    val textNodeCount: Int,
    val expectedNodeMatches: Int,
    val expectedMessageCount: Int,
    val titleAvailable: Boolean,
    val inputAvailable: Boolean,
    val nodeSideCorrect: Int,
    val screenshotSucceeded: Boolean,
    val screenshotFailureCode: Int?,
    val ocrDurationMs: Long?,
    val expectedOcrMatches: Int,
    val ocrSideCorrect: Int,
    val failureReason: ProbeFailureReason?,
    val windowScan: ProbeWindowScan? = null
)
