package com.jev.probe.pet.capture

import com.jev.probe.capture.*
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.capture.pipeline.*
import com.jev.probe.capture.ocr.OcrCaptureIntent
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.core.Analysis
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureScanLoopTest {
    @Test fun closing_during_non_cancellable_root_acquisition_releases_late_root() = runTest {
        val window = WindowIdentity("com.tencent.mm", 7)
        val gate = CompletableDeferred<Unit>()
        var releases = 0
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loop = CaptureScanLoop(this, dispatcher, dispatcher,
            acquire = { _: CaptureSignal -> withContext(NonCancellable) { gate.await() }; "late" },
            extract = { _: String, _ -> null }, release = { _: String -> releases++ },
            deliver = { _, _ -> fail("cancelled scan must not publish") })
        loop.offer(CaptureSignal(window, 1, 1))
        runCurrent()
        loop.close()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, releases)
    }

    @Test fun null_root_closes_pending_scan_and_discards_deferred_old_judgment() = runTest {
        val window = WindowIdentity("com.tencent.mm", 7)
        var root: String? = "甲"
        var request: AnalysisRequest? = null
        var currentToken: AnalysisToken? = null
        var analyses = 0
        val renders = mutableListOf<AnalysisUpdate>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settings = object : ChatCaptureSettings {
            override val enabled = true
            override val canPresentResults = true
            override val autoAnalyze = true
            override val ocrFallback = false
            override val ocrAutoAnalyze = false
            override val relationship = "friend"
            override fun hasKey() = true
            override fun isAllowed(title: String?) = true
        }
        val actions = object : ChatCaptureActions {
            override fun advanceTo(envelope: ChatSnapshotEnvelope) { currentToken = null }
            override fun invalidateAnalysis() { currentToken = null }
            override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken {
                analyses++
                val next = AnalysisToken(envelope.conversationId, envelope.generationId, "request")
                currentToken = next
                request = AnalysisRequest(next, envelope, relationship)
                return next
            }
            override fun isCurrentToken(token: AnalysisToken) = token == currentToken
            override fun submitOcr(intent: OcrCaptureIntent) = Unit
            override fun cancelOcr() = Unit
        }
        val ui = object : ChatCaptureUi {
            override fun reset() = Unit
            override fun idle(snapshot: ChatSnapshot?) = Unit
            override fun render(update: AnalysisUpdate) { renders += update }
            override fun hide() = Unit
            override fun park() = Unit
            override fun error(message: String) = Unit
            override fun isShowing() = true
        }
        val flow = ChatCaptureFlow(this, ChatSnapshotPipeline(ConversationIdSource { "conversation" }),
            settings, actions, ui, currentWindow = { window })
        val loop = CaptureScanLoop(this, dispatcher, dispatcher,
            acquire = { _ -> root },
            extract = { title, _ -> ChatSnapshot(title, listOf(Msg("other", "hello"))) },
            release = { _: String -> }, deliver = flow::onExtracted)
        loop.offer(flow.onWindow(window, AccessibilityEventDecision.CAPTURE)!!)
        runCurrent()
        advanceTimeBy(800); runCurrent()
        val old = request!!
        root = null
        loop.offer(flow.onWindow(window, AccessibilityEventDecision.CAPTURE)!!)
        flow.onAnalysis(AnalysisUpdate.JudgmentReady(old,
            Analysis(null, null, null, null, null, null, null, emptyList(), 1)))
        runCurrent()
        assertNull(flow.currentEnvelope())
        assertTrue(renders.isEmpty())
        root = "乙"
        loop.offer(flow.onWindow(window, AccessibilityEventDecision.CAPTURE)!!)
        runCurrent()
        assertEquals("乙", flow.currentEnvelope()?.snapshot?.title)
        root = null
        loop.offer(flow.onWindow(window, AccessibilityEventDecision.CAPTURE)!!)
        runCurrent()
        advanceTimeBy(800); runCurrent()
        assertEquals(1, analyses)
        loop.close()
    }

    @Test fun null_root_is_delivered_to_flow_and_later_capture_recovers() = runTest {
        val window = WindowIdentity("com.tencent.mm", 7)
        var root: String? = null
        var released = 0
        val seen = mutableListOf<ChatSnapshot?>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loop = CaptureScanLoop(this, dispatcher, dispatcher,
            acquire = { _ -> root }, extract = { value, _ -> ChatSnapshot(value, listOf(Msg("other", "hello"))) },
            release = { released++ }, deliver = { _, snapshot -> seen += snapshot })
        loop.offer(CaptureSignal(window, 1, 1))
        runCurrent()
        assertEquals(listOf(null), seen)
        root = "甲"
        loop.offer(CaptureSignal(window, 1, 2))
        runCurrent()
        assertEquals("甲", seen.last()?.title)
        assertEquals(1, released)
        loop.close()
    }
}
