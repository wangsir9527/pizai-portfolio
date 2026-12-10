package com.jev.probe.capture

import com.jev.probe.capture.input.FillRequest
import com.jev.probe.capture.ocr.OcrCaptureIntent
import com.jev.probe.capture.ocr.OcrCaptureOutcome
import com.jev.probe.capture.pipeline.*
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.core.ChatSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class CaptureSignal(val window: WindowIdentity, val windowEpoch: Long, val captureSequence: Long)

interface ChatCaptureSettings {
    val enabled: Boolean
    val canPresentResults: Boolean
    val autoAnalyze: Boolean
    val ocrFallback: Boolean
    val ocrAutoAnalyze: Boolean
    val relationship: String
    fun hasKey(): Boolean
    fun isAllowed(title: String?): Boolean
}

interface ChatCaptureActions {
    fun advanceTo(envelope: ChatSnapshotEnvelope)
    fun invalidateAnalysis()
    fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken?
    fun isCurrentToken(token: AnalysisToken): Boolean
    fun submitOcr(intent: OcrCaptureIntent)
    fun cancelOcr()
}

interface ChatCaptureUi {
    fun reset()
    fun idle(snapshot: ChatSnapshot?)
    fun render(update: AnalysisUpdate)
    fun hide()
    fun park()
    fun error(message: String)
    fun isShowing(): Boolean
}

/** Main-confined gate shared by extraction, OCR, analysis, and fill. */
class ChatCaptureFlow(
    private val scope: CoroutineScope,
    private val pipeline: ChatSnapshotPipeline,
    private val settings: ChatCaptureSettings,
    private val actions: ChatCaptureActions,
    private val ui: ChatCaptureUi,
    private val observer: ChatPipelineObserver = ChatPipelineObserver.None,
    private val currentWindow: () -> WindowIdentity?,
    private val debounceMs: Long = 800L
) {
    private var window: WindowIdentity? = null
    private var epoch = 0L
    private var envelope: ChatSnapshotEnvelope? = null
    private var mode: AccessibilityEventDecision? = null
    private var capturePending = false
    private var captureSequence = 0L
    private var awaitingScanAnalysis: ChatSnapshotEnvelope? = null
    private var blocked: String? = null
    private var ocrSignature: String? = null
    private var ocrSourceSignature: String? = null
    private var manualWindow: WindowIdentity? = null
    private var deferredOcr: OcrCaptureOutcome? = null
    private val deferredUpdates = ArrayDeque<AnalysisUpdate>()
    private var debounce: Job? = null
    private var closed = false

    fun currentEnvelope(): ChatSnapshotEnvelope? = envelope
    fun currentEpoch(): Long = epoch
    fun currentWindowIdentity(): WindowIdentity? = window

    fun onWindow(next: WindowIdentity?, decision: AccessibilityEventDecision): CaptureSignal? {
        if (closed || decision == AccessibilityEventDecision.IGNORE) return null
        val effective = if (settings.enabled) decision else AccessibilityEventDecision.HIDE_OVERLAY
        if (effective == AccessibilityEventDecision.PARK_IDLE && next == window && next == manualWindow) return null
        if (effective != AccessibilityEventDecision.CAPTURE || next == null) {
            val target = if (effective == AccessibilityEventDecision.CAPTURE) AccessibilityEventDecision.PARK_IDLE else effective
            val contextChanged = mode != target || window != next || envelope != null || capturePending
            if (contextChanged) {
                invalidate()
                window = next
                mode = target
            }
            if (target == AccessibilityEventDecision.HIDE_OVERLAY) ui.hide() else parkIfNeeded(contextChanged)
            return null
        }
        if (window != next || mode != AccessibilityEventDecision.CAPTURE) {
            invalidate()
            window = next
            mode = AccessibilityEventDecision.CAPTURE
        }
        capturePending = true
        return CaptureSignal(next, epoch, ++captureSequence)
    }

    fun onExtracted(signal: CaptureSignal, snapshot: ChatSnapshot?) {
        if (!accepts(signal.window, signal.windowEpoch) || signal.captureSequence != captureSequence) return
        capturePending = false
        if (snapshot == null || !settings.isAllowed(snapshot.title)) {
            val reason = if (snapshot == null) "not-chat" else "denied"
            val contextChanged = blocked != reason || envelope != null || ocrSignature != null
            if (contextChanged) invalidate()
            blocked = reason
            if (snapshot == null) parkIfNeeded(contextChanged) else ui.hide()
            return
        }
        when (val result = pipeline.observe(signal.window, epoch, snapshot)) {
            is ChatSnapshotDecision.Accepted -> accept(result.envelope)
            is ChatSnapshotDecision.Duplicate -> {
                blocked = null
                if (!ui.isShowing()) ui.idle(result.envelope.snapshot)
                flushDeferred()
                flushDeferredOcr()
                if (awaitingScanAnalysis == result.envelope) {
                    awaitingScanAnalysis = null
                    manualAnalyze()
                }
            }
            is ChatSnapshotDecision.NeedsOcr -> {
                if (snapshot.bubbleRects.isNotEmpty() && ocrSourceSignature == result.signature && envelope != null) {
                    flushDeferred()
                    flushDeferredOcr()
                    return
                }
                if (blocked != "ocr" || ocrSignature != result.signature) {
                    invalidate()
                    blocked = "ocr"
                    ocrSignature = result.signature
                    ui.reset()
                    ui.idle(snapshot)
                    if (settings.ocrFallback) actions.submitOcr(OcrCaptureIntent(signal.window, epoch,
                        snapshot.title, snapshot.bubbleRects, false, result.signature))
                } else {
                    flushDeferredOcr()
                }
            }
            is ChatSnapshotDecision.UnconfirmedTitle -> {
                val contextChanged = blocked != "title" || envelope != null
                if (contextChanged) invalidate()
                blocked = "title"
                parkIfNeeded(contextChanged)
            }
        }
    }

    fun onOcr(outcome: OcrCaptureOutcome) {
        val request = outcome.request
        if (!accepts(request.window, request.windowEpoch)) return
        if (capturePending) { deferredOcr = outcome; return }
        if (outcome is OcrCaptureOutcome.Failed) {
            ocrSignature = null
            if (request.manual || outcome.failureReason != "SCREENSHOT_-1") {
                ui.error(outcome.userMessage)
            }
            return
        }
        outcome as OcrCaptureOutcome.Completed
        if (outcome.snapshot.messages.isEmpty()) return
        when (val result = pipeline.observe(request.window, epoch, outcome.snapshot)) {
            is ChatSnapshotDecision.Accepted -> accept(result.envelope, settings.ocrAutoAnalyze, request.manual, request.signature)
            is ChatSnapshotDecision.Duplicate -> if (!ui.isShowing()) ui.idle(result.envelope.snapshot)
            else -> Unit
        }
    }

    fun manualOcr(next: WindowIdentity, title: String?) {
        if (closed || !settings.enabled || currentWindow() != next) return
        invalidate()
        window = next
        mode = AccessibilityEventDecision.CAPTURE
        blocked = "ocr"
        manualWindow = next
        ui.reset()
        ui.idle(null)
        actions.submitOcr(OcrCaptureIntent(next, epoch, title, emptyList(), true, "manual:$epoch"))
    }

    fun manualAnalyze() {
        // A tap can race with navigation or permission loss; feedback must not reopen an old panel.
        if (closed || !settings.enabled || currentWindow() != window) return
        if (capturePending) {
            if (settings.canPresentResults) ui.error("正在读取当前聊天，请稍后再点分析。")
            return
        }
        val current = envelope
        if (current == null) {
            if (settings.canPresentResults)
                ui.error("尚未读到当前聊天文字。请先打开具体聊天；若页面限制读取，当前无法直接分析。")
            return
        }
        if (!accepts(current.windowIdentity, current.windowEpoch)) return
        debounce?.cancel()
        if (!settings.canPresentResults) {
            withholdAnalysis(current)
            return
        }
        if (!settings.hasKey()) {
            actions.invalidateAnalysis()
            actions.advanceTo(current)
            ui.error("未设置判断接口密钥，去设置里填")
            return
        }
        actions.analyze(current, settings.relationship)
    }

    fun onAnalysis(update: AnalysisUpdate) {
        val request = update.request
        if (closed || envelope != request.envelope ||
            !accepts(request.envelope.windowIdentity, request.envelope.windowEpoch)) return
        if (!settings.canPresentResults) {
            withholdAnalysis(request.envelope)
            return
        }
        if (!actions.isCurrentToken(request.token)) return
        if (capturePending) {
            if (deferredUpdates.size == 6) deferredUpdates.removeFirst()
            deferredUpdates.addLast(update)
            return
        }
        ui.render(update)
        observer.onAnalysis(update)
    }

    fun isCurrentFill(request: FillRequest): Boolean = !closed && !capturePending && settings.enabled &&
        envelope?.windowIdentity == request.window && envelope?.windowEpoch == request.windowEpoch &&
        actions.isCurrentToken(request.token) && currentWindow() == request.window

    fun isCurrentWindow(candidate: WindowIdentity, candidateEpoch: Long): Boolean =
        accepts(candidate, candidateEpoch)

    fun close() {
        if (closed) return
        closed = true
        invalidate()
    }

    private fun accept(next: ChatSnapshotEnvelope, triggerAuto: Boolean = true,
                       forceManual: Boolean = false, sourceSignature: String? = null) {
        blocked = null
        ocrSignature = null
        ocrSourceSignature = sourceSignature
        deferredOcr = null
        deferredUpdates.clear()
        awaitingScanAnalysis = null
        debounce?.cancel()
        actions.cancelOcr()
        envelope = next
        actions.advanceTo(next)
        observer.onSnapshot(next)
        ui.reset()
        ui.idle(next.snapshot)
        if (forceManual) { manualAnalyze(); return }
        if (next.snapshot.latestFrom == "other" && settings.autoAnalyze && triggerAuto) {
            debounce = scope.launch {
                delay(if (next.snapshot.note != null) 0 else debounceMs)
                if (envelope == next && accepts(next.windowIdentity, next.windowEpoch)) {
                    if (capturePending) awaitingScanAnalysis = next else manualAnalyze()
                }
            }
        }
    }

    private fun flushDeferred() {
        val pending = deferredUpdates.toList()
        deferredUpdates.clear()
        pending.forEach(::onAnalysis)
    }

    private fun flushDeferredOcr() {
        val outcome = deferredOcr ?: return
        deferredOcr = null
        onOcr(outcome)
    }

    /** Keeps the accepted snapshot available for a future explicit trigger without retaining results. */
    private fun withholdAnalysis(current: ChatSnapshotEnvelope) {
        debounce?.cancel()
        debounce = null
        awaitingScanAnalysis = null
        deferredUpdates.clear()
        actions.invalidateAnalysis()
        actions.advanceTo(current)
    }

    private fun accepts(candidate: WindowIdentity, candidateEpoch: Long): Boolean =
        !closed && settings.enabled && window == candidate && epoch == candidateEpoch &&
            currentWindow() == candidate

    private fun parkIfNeeded(contextChanged: Boolean) {
        // Parking clears the panel, so stable background events must preserve a user-opened one.
        // Permission loss still removes windows, and a failed attach still gets another attempt.
        if (contextChanged || !settings.canPresentResults || !ui.isShowing()) ui.park()
    }

    private fun invalidate() {
        epoch++
        observer.onNavigationInvalidated(epoch)
        debounce?.cancel()
        debounce = null
        actions.invalidateAnalysis()
        actions.cancelOcr()
        envelope = null
        capturePending = false
        blocked = null
        ocrSignature = null
        ocrSourceSignature = null
        manualWindow = null
        deferredOcr = null
        deferredUpdates.clear()
        awaitingScanAnalysis = null
        ui.reset()
    }
}
