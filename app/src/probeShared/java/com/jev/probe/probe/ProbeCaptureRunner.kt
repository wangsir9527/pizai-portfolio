package com.jev.probe.probe

import java.util.concurrent.atomic.AtomicBoolean

data class ProbeIdentity(
    val group: String,
    val serviceClassName: String,
    val isAccessibilityTool: Boolean,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidApi: Int
)

data class ProbeObservation(
    val targetPackage: String,
    val rootPresent: Boolean,
    val metrics: ProbeTreeMetrics
)

interface ProbeFrame { fun close() }

sealed interface ProbeShotResult {
    data class Captured(val frame: ProbeFrame) : ProbeShotResult
    data class Failed(val code: Int) : ProbeShotResult
}

data class ProbeOcrMetrics(
    val lineCount: Int,
    val durationMs: Long,
    val expectedMatches: Int,
    val sideCorrect: Int
)

/** The Android adapter never passes observed text into this orchestration layer. */
interface ProbeCaptureOperations {
    val identity: ProbeIdentity
    fun observe(target: TargetKind): ProbeObservation
    fun observeWindows(): ProbeWindowScan = throw UnsupportedOperationException()
    fun screenshot(callback: (ProbeShotResult) -> Unit)
    fun recognize(frame: ProbeFrame, callback: (Result<ProbeOcrMetrics>) -> Unit)
    fun write(report: ProbeReport)
    fun close() = Unit
}

/** One manual request produces at most one report and always completes. */
class ProbeCaptureRunner(private val operations: ProbeCaptureOperations) {
    constructor(service: AccessibilityProbeService, writer: ProbeReportWriter) :
        this(AndroidProbeCaptureOperations(service, writer))

    private var activeCancel: (() -> Unit)? = null

    fun cancel() {
        activeCancel?.invoke()
        activeCancel = null
        operations.close()
    }

    fun capture(targetKind: TargetKind, onComplete: () -> Unit) {
        val completed = AtomicBoolean(false)
        var closeFrame: (() -> Unit)? = null
        activeCancel = {
            if (completed.compareAndSet(false, true)) {
                closeFrame?.invoke()
                onComplete()
            }
        }
        val fallback = report(targetKind, null).copy(
            schemaVersion = if (targetKind == TargetKind.WECHAT_WINDOWS) 2 else 1,
            failureReason = ProbeFailureReason.INTERNAL_ERROR)

        fun finish(result: ProbeReport) {
            if (!completed.compareAndSet(false, true)) return
            try {
                operations.write(result)
            } catch (_: Throwable) {
                // Disk failure cannot be converted into a second report; completion still releases busy.
            } finally {
                activeCancel = null
                onComplete()
            }
        }

        try {
            // This branch must finish before either legacy screenshot or OCR is reachable.
            if (targetKind == TargetKind.WECHAT_WINDOWS) {
                finish(windowReport(operations.observeWindows()))
                return
            }
            val observation = operations.observe(targetKind)
            val base = report(targetKind, observation)
            operations.screenshot { shot ->
                try {
                    when (shot) {
                        is ProbeShotResult.Failed -> finish(base.copy(
                            screenshotFailureCode = shot.code,
                            failureReason = base.failureReason ?: ProbeFailureReason.SCREENSHOT_FAILED
                        ))
                        is ProbeShotResult.Captured -> {
                            val frame = shot.frame
                            val closed = AtomicBoolean(false)
                            fun closeOnce(): Boolean = if (!closed.compareAndSet(false, true)) true
                                else runCatching { frame.close() }.isSuccess
                            closeFrame = { closeOnce() }
                            if (completed.get()) {
                                closeOnce()
                            } else {
                                try {
                                    operations.recognize(frame) { outcome ->
                                        val result = try {
                                            val metrics = outcome.getOrThrow()
                                            base.copy(
                                                screenshotSucceeded = true,
                                                ocrDurationMs = metrics.durationMs,
                                                expectedOcrMatches = metrics.expectedMatches,
                                                ocrSideCorrect = metrics.sideCorrect,
                                                failureReason = base.failureReason ?: if (metrics.lineCount == 0)
                                                    ProbeFailureReason.OCR_EMPTY else null
                                            )
                                        } catch (_: Throwable) {
                                            base.copy(screenshotSucceeded = true,
                                                failureReason = ProbeFailureReason.INTERNAL_ERROR)
                                        }
                                        finish(if (closeOnce()) result else result.copy(failureReason = ProbeFailureReason.INTERNAL_ERROR))
                                    }
                                } catch (_: Throwable) {
                                    closeOnce()
                                    finish(base.copy(screenshotSucceeded = true,
                                        failureReason = ProbeFailureReason.INTERNAL_ERROR))
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                    finish(base.copy(failureReason = ProbeFailureReason.INTERNAL_ERROR))
                }
            }
        } catch (_: Throwable) {
            finish(fallback)
        }
    }

    private fun windowReport(scan: ProbeWindowScan): ProbeReport {
        val active = scan.activeRoot
        val observation = ProbeObservation(
            if (active?.targetPackageMatched == true) "com.tencent.mm" else "",
            active?.rootPresent == true,
            active?.metrics ?: ProbeTreeInspector.inspect(emptyList()))
        return report(TargetKind.WECHAT_WINDOWS, observation).copy(
            schemaVersion = 2, windowScan = scan,
            failureReason = when {
                active == null || active.failureReason == ProbeWindowFailure.READ_FAILED -> ProbeFailureReason.INTERNAL_ERROR
                !active.rootPresent -> ProbeFailureReason.NO_ROOT
                !active.targetPackageMatched -> ProbeFailureReason.TARGET_MISMATCH
                scan.enumerationFailed -> ProbeFailureReason.WINDOW_ENUMERATION_FAILED
                scan.foregroundFailure == ProbeWindowFailure.TARGET_MISMATCH -> ProbeFailureReason.TARGET_MISMATCH
                scan.foregroundFailure == ProbeWindowFailure.NO_ROOT -> ProbeFailureReason.NO_ROOT
                scan.foregroundFailure != null -> ProbeFailureReason.INTERNAL_ERROR
                scan.windowLimitReached -> ProbeFailureReason.WINDOW_LIMIT_REACHED
                active.metrics?.nodeLimitReached == true || scan.windows.any { it.metrics?.nodeLimitReached == true } ->
                    ProbeFailureReason.NODE_LIMIT_REACHED
                active.metrics?.excludedNodeCount?.let { it > 0 } == true || scan.windows.any {
                    it.failureReason == ProbeWindowFailure.READ_FAILED || it.failureReason == ProbeWindowFailure.NO_ROOT ||
                        (it.metrics?.excludedNodeCount ?: 0) > 0 } ->
                    ProbeFailureReason.PARTIAL_WINDOW_ACCESS
                else -> null
            })
    }

    private fun report(targetKind: TargetKind, observation: ProbeObservation?): ProbeReport {
        val identity = operations.identity
        val metrics = observation?.metrics ?: ProbeTreeInspector.inspect(emptyList(), targetKind = targetKind)
        return ProbeReport(
            group = identity.group,
            serviceClassName = identity.serviceClassName,
            isAccessibilityTool = identity.isAccessibilityTool,
            capturedAtEpochMs = System.currentTimeMillis(),
            deviceManufacturer = identity.deviceManufacturer,
            deviceModel = identity.deviceModel,
            androidApi = identity.androidApi,
            targetPackage = observation?.targetPackage.orEmpty(),
            targetKind = targetKind,
            rootPresent = observation?.rootPresent ?: false,
            nodeCount = metrics.nodeCount,
            textNodeCount = metrics.textNodeCount,
            expectedNodeMatches = metrics.expectedNodeMatches,
            expectedMessageCount = ProbeFixture.expectedMessages.size,
            titleAvailable = metrics.titleAvailable && when (targetKind) {
                TargetKind.WECHAT_CHAT, TargetKind.WECHAT_WINDOWS -> observation?.targetPackage == "com.tencent.mm"
                TargetKind.SYSTEM_SETTINGS -> observation?.targetPackage == "com.android.settings"
            },
            inputAvailable = metrics.inputAvailable,
            nodeSideCorrect = metrics.nodeSideCorrect,
            screenshotSucceeded = false,
            screenshotFailureCode = null,
            ocrDurationMs = null,
            expectedOcrMatches = 0,
            ocrSideCorrect = 0,
            failureReason = when {
                observation == null -> ProbeFailureReason.INTERNAL_ERROR
                !observation.rootPresent -> ProbeFailureReason.NO_ROOT
                metrics.nodeLimitReached -> ProbeFailureReason.NODE_LIMIT_REACHED
                else -> null
            }
        )
    }

    companion object {
        fun sideOf(left: Int, right: Int, screenWidth: Int): String? = when {
            screenWidth <= 0 -> null
            right <= screenWidth / 2 -> "other"
            left >= screenWidth / 2 -> "me"
            else -> null
        }
    }
}
