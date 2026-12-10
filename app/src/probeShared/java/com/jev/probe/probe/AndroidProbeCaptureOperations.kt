package com.jev.probe.probe

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.jev.probe.R
import com.jev.probe.capture.ocr.MlKitOcr
import com.jev.probe.capture.ocr.AccessibilityScreenshotDriver
import com.jev.probe.capture.ocr.MonotonicClock
import com.jev.probe.capture.ocr.OverlayVisibilityLease
import com.jev.probe.capture.ocr.OverlayVisibilityLeaseFactory
import com.jev.probe.capture.ocr.ScreenCapture
import com.jev.probe.capture.ocr.ScreenshotResult
import java.util.ArrayDeque
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Android-only reads. Raw node/OCR strings stay inside one in-memory call. */
internal class AndroidProbeCaptureOperations(
    private val service: AccessibilityProbeService,
    private val writer: ProbeReportWriter
) : ProbeCaptureOperations {
    override val identity = ProbeIdentity(
        group = service.getString(R.string.probe_group),
        serviceClassName = service.getString(R.string.probe_service_class),
        isAccessibilityTool = service.resources.getBoolean(R.bool.probe_is_accessibility_tool),
        deviceManufacturer = Build.MANUFACTURER,
        deviceModel = Build.MODEL,
        androidApi = Build.VERSION.SDK_INT
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenCapture = ScreenCapture(
        AccessibilityScreenshotDriver(service),
        OverlayVisibilityLeaseFactory { OverlayVisibilityLease {} },
        MonotonicClock { SystemClock.elapsedRealtime() }
    )
    private val screenshotTask = ProbeScreenshotTask(scope) {
        when (val result = screenCapture.capture()) {
            is ScreenshotResult.Failed -> ProbeShotResult.Failed(result.code)
            is ScreenshotResult.Ok -> ProbeShotResult.Captured(AndroidFrame(
                result.bitmap, result.scaleX, result.scaleY, result.originX, result.originY))
        }
    }
    private val ocr = MlKitOcr()

    override fun observeWindows(): ProbeWindowScan {
        val budget = NodeBudget(ProbeTreeInspector.MAX_NODES)
        val active = try { inspectWindow(service.rootInActiveWindow, budget = budget) }
            catch (_: Exception) { ProbeWindowResult(failureReason = ProbeWindowFailure.READ_FAILED) }
        // Do not scan another application's foreground or any non-target node text.
        if (!active.targetPackageMatched) return ProbeWindowScan(activeRoot = active)
        val windows = try { service.windows.orEmpty() }
            catch (_: Exception) { return ProbeWindowScan(activeRoot = active, enumerationFailed = true) }
        val results = ArrayList<ProbeWindowResult>()
        try {
            windows.take(MAX_WINDOWS).forEach { window ->
                var id: Int? = null
                var type: Int? = null
                var layer: Int? = null
                var isActive: Boolean? = null
                var focused: Boolean? = null
                val result = try {
                    id = window.id; type = window.type; layer = window.layer
                    isActive = window.isActive; focused = window.isFocused
                    inspectWindow(window.root, id, type, layer, isActive, focused, budget)
                } catch (_: Exception) {
                    ProbeWindowResult(id, type, layer, isActive, focused, failureReason = ProbeWindowFailure.READ_FAILED)
                }
                results += result
            }
            return ProbeWindowScan(active, windows.size, windows.size > MAX_WINDOWS, false, results,
                verifyForeground(active.windowId))
        } finally {
            if (Build.VERSION.SDK_INT < 33) windows.forEach {
                @Suppress("DEPRECATION")
                runCatching { it.recycle() }
            }
        }
    }

    /** Revalidate only package/id metadata; a changed foreground cannot be a valid negative result. */
    private fun verifyForeground(expectedId: Int?): ProbeWindowFailure? {
        val root = try { service.rootInActiveWindow }
            catch (_: Exception) { return ProbeWindowFailure.READ_FAILED }
            ?: return ProbeWindowFailure.NO_ROOT
        return try {
            if (root.packageName?.toString() != "com.tencent.mm" || root.windowId != expectedId)
                ProbeWindowFailure.TARGET_MISMATCH else null
        } catch (_: Exception) { ProbeWindowFailure.READ_FAILED }
        finally { releaseNode(root) }
    }

    private fun inspectWindow(root: AccessibilityNodeInfo?, id: Int? = null, type: Int? = null,
        layer: Int? = null, active: Boolean? = null, focused: Boolean? = null,
        budget: NodeBudget): ProbeWindowResult {
        if (root == null) return ProbeWindowResult(id, type, layer, active, focused,
            failureReason = ProbeWindowFailure.NO_ROOT)
        var transferred = false
        var matched = false
        var windowId = id
        val remainingBefore = budget.remaining
        try {
            if (windowId == null) windowId = root.windowId
            matched = root.packageName?.toString() == "com.tencent.mm"
            if (!matched) return ProbeWindowResult(windowId, type, layer, active, focused,
                rootPresent = true, failureReason = ProbeWindowFailure.TARGET_MISMATCH)
            transferred = true
            val metrics = inspectRoot(root, TargetKind.WECHAT_WINDOWS, budget)
            return ProbeWindowResult(windowId, type, layer, active, focused, true, true, metrics,
                if (metrics.nodeLimitReached) ProbeWindowFailure.NODE_LIMIT_REACHED else null)
        } catch (_: Exception) {
            return ProbeWindowResult(windowId, type, layer, active, focused, true, matched,
                failureReason = ProbeWindowFailure.READ_FAILED,
                attemptedNodeCount = remainingBefore - budget.remaining)
        } finally {
            if (!transferred) releaseNode(root)
        }
    }

    override fun observe(target: TargetKind): ProbeObservation {
        val root = service.rootInActiveWindow
            ?: return ProbeObservation("", false, ProbeTreeInspector.inspect(emptyList(), targetKind = target))
        val targetPackage = try { root.packageName?.toString().orEmpty() }
            catch (error: Exception) { releaseNode(root); throw error }
        return ProbeObservation(targetPackage, true, inspectRoot(root, target, NodeBudget(ProbeTreeInspector.MAX_NODES)))
    }

    private fun inspectRoot(root: AccessibilityNodeInfo, target: TargetKind, budget: NodeBudget): ProbeTreeMetrics {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val nodes = ArrayList<ProbeObservedNode>()
        queue.add(root)
        var current: AccessibilityNodeInfo? = null
        var truncated = false
        var excluded = 0
        try {
            val width = service.resources.displayMetrics.widthPixels
            val titleBottom = (service.resources.displayMetrics.heightPixels * 0.2f).toInt()
            while (queue.isNotEmpty() && budget.remaining > 0) {
                current = queue.removeFirst()
                val node = current
                // Consume before reading: failures and excluded roots do not refund the shared allowance.
                budget.remaining--
                if (target == TargetKind.WECHAT_WINDOWS && node.packageName?.toString() != "com.tencent.mm") {
                    excluded++
                    nodes.add(ProbeObservedNode(null, null, null))
                    releaseNode(node)
                    current = null
                    continue
                }
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                nodes.add(ProbeObservedNode(
                    text = node.text?.toString(),
                    contentDescription = node.contentDescription?.toString(),
                    side = ProbeCaptureRunner.sideOf(bounds.left, bounds.right, width),
                    isTitle = bounds.top in 0 until titleBottom,
                    isInput = node.isEditable
                ))
                for (index in 0 until node.childCount) {
                    if (queue.size >= budget.remaining) {
                        truncated = true
                        break
                    }
                    val child = node.getChild(index)
                    check(target != TargetKind.WECHAT_WINDOWS || child != null) { "Probe child unavailable" }
                    child?.let(queue::addLast)
                }
                releaseNode(node)
                current = null
            }
            return ProbeTreeInspector.inspect(nodes, truncated || queue.isNotEmpty(), target)
                .copy(excludedNodeCount = excluded)
        } finally {
            current?.let(::releaseNode)
            queue.forEach(::releaseNode)
        }
    }

    private class NodeBudget(var remaining: Int)

    override fun screenshot(callback: (ProbeShotResult) -> Unit) {
        screenshotTask.start(callback)
    }

    override fun close() {
        screenshotTask.close()
        scope.cancel()
    }

    override fun recognize(frame: ProbeFrame, callback: (Result<ProbeOcrMetrics>) -> Unit) {
        val shot = frame as AndroidFrame
        ocr.scaleX = shot.scaleX
        ocr.scaleY = shot.scaleY
        ocr.originX = shot.originX
        ocr.originY = shot.originY
        val started = SystemClock.elapsedRealtime()
        ocr.recognizeResult(shot.bitmap, null) { recognition ->
            val result = recognition.mapCatching { lines ->
                val width = service.resources.displayMetrics.widthPixels
                val metrics = ProbeTreeInspector.inspect(lines.map { line ->
                    ProbeObservedNode(line.text, null,
                        ProbeCaptureRunner.sideOf(line.bounds.left, line.bounds.right, width))
                })
                ProbeOcrMetrics(lines.size, SystemClock.elapsedRealtime() - started,
                    metrics.expectedNodeMatches, metrics.nodeSideCorrect)
            }
            callback(result)
        }
    }

    override fun write(report: ProbeReport) {
        try {
            writer.write(report)
            Log.i("JEVPROBE", "group=${report.group} target=${report.targetKind} nodes=${report.nodeCount} textNodes=${report.textNodeCount} expected=${report.expectedNodeMatches} screenshot=${report.screenshotSucceeded} ocrMs=${report.ocrDurationMs}")
            Log.i("JEVPROBE", "capture_complete group=${report.group} target=${report.targetKind} count=1")
        } catch (e: Exception) {
            Log.e("JEVPROBE", "report_write_failed type=${e.javaClass.simpleName}")
            throw e
        }
    }

    private fun releaseNode(node: AccessibilityNodeInfo) {
        // recycle() releases the node pool through API 32; on 33+ the API is deprecated and a no-op.
        if (Build.VERSION.SDK_INT < 33) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    private class AndroidFrame(
        val bitmap: Bitmap,
        val scaleX: Float,
        val scaleY: Float,
        val originX: Int,
        val originY: Int
    ) : ProbeFrame {
        override fun close() {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    companion object { private const val MAX_WINDOWS = 16 }
}
