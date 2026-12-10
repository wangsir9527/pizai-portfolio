package com.jev.probe.pet.capture

import com.jev.probe.capture.*
import com.jev.probe.capture.ocr.OcrCaptureIntent
import com.jev.probe.capture.ocr.OcrCaptureOutcome
import com.jev.probe.capture.ocr.OcrCaptureCoordinator
import com.jev.probe.capture.ocr.OcrCaptureWorker
import com.jev.probe.capture.ocr.OcrRequestIdSource
import com.jev.probe.capture.input.FillRequest
import com.jev.probe.capture.pipeline.*
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import com.jev.probe.core.kb.ChatContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatCaptureFlowTest {
    private val a = WindowIdentity("com.tencent.mm", 7)
    private val b = WindowIdentity("com.tencent.mobileqq", 9)

    @Test fun manual_analysis_without_readable_chat_explains_the_missing_input_without_requesting_model_or_ocr() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, null)
        h.settings.hasKeyState = false
        h.ui.events.clear()

        h.flow.manualAnalyze()

        assertTrue(h.ui.events.any { it.startsWith("error:") && it.contains("未读到") })
        assertTrue(h.ui.events.none { it.contains("密钥") })
        assertEquals(0, h.actions.analyzeCalls)
        assertNull(h.actions.ocr)
    }

    @Test fun manual_analysis_during_capture_explains_the_wait_without_reusing_the_previous_chat() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "me"))
        h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)
        h.ui.events.clear()

        h.flow.manualAnalyze()

        assertTrue(h.ui.events.any { it.startsWith("error:") && it.contains("正在读取") })
        assertEquals(0, h.actions.analyzeCalls)
        assertNull(h.actions.ocr)
    }

    @Test fun manual_analysis_never_shows_missing_input_feedback_after_permission_loss_disabling_or_close() = runTest {
        for (state in listOf("overlay", "disabled", "closed")) {
            val h = Harness(this)
            h.root = a
            h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, null)
            when (state) {
                "overlay" -> h.settings.canPresentResultsState = false
                "disabled" -> h.settings.enabledState = false
                "closed" -> h.flow.close()
            }
            h.ui.events.clear()

            h.flow.manualAnalyze()

            assertTrue("No feedback is allowed after $state", h.ui.events.isEmpty())
            assertEquals(0, h.actions.analyzeCalls)
        }
    }

    @Test fun navigation_before_the_next_event_drops_manual_feedback_for_the_old_window() = runTest {
        for (pending in listOf(false, true)) {
            val h = Harness(this)
            h.root = a
            val signal = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
            if (!pending) h.flow.onExtracted(signal, null)
            h.root = b
            h.ui.events.clear()

            h.flow.manualAnalyze()

            assertTrue(h.ui.events.isEmpty())
            assertEquals(0, h.actions.analyzeCalls)
        }
    }

    @Test fun navigation_invalidates_non_cancellable_a_result_and_resets_b() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        val old = h.actions.request!!
        h.root = b
        h.flow.onExtracted(h.flow.onWindow(b, AccessibilityEventDecision.CAPTURE)!!, chat("乙", "me"))
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(old, judgment()))
        h.flow.onAnalysis(AnalysisUpdate.RepliesReady(old, emptyList()))
        assertTrue(h.ui.events.contains("reset:乙"))
        assertFalse(h.ui.events.any { it.startsWith("render:") && it.contains("JudgmentReady") })
        assertTrue(h.actions.invalidations > 0)
    }

    @Test fun real_analysis_coordinator_cannot_publish_uncancellable_a_after_b_is_current() = runTest {
        var root: WindowIdentity? = a
        var sequence = 0
        val gate = CompletableDeferred<Unit>()
        val ui = Ui()
        val updates = mutableListOf<AnalysisUpdate>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        lateinit var flow: ChatCaptureFlow
        lateinit var coordinator: ConversationAnalysisCoordinator
        lateinit var ocr: OcrCaptureCoordinator
        val actions = object : ChatCaptureActions {
            override fun advanceTo(envelope: ChatSnapshotEnvelope) = coordinator.advanceTo(envelope)
            override fun invalidateAnalysis() = coordinator.invalidate()
            override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String) = coordinator.analyze(envelope, relationship)
            override fun isCurrentToken(token: AnalysisToken) = coordinator.isCurrent(token)
            override fun submitOcr(intent: OcrCaptureIntent) = ocr.submit(intent)
            override fun cancelOcr() = ocr.cancel()
        }
        coordinator = ConversationAnalysisCoordinator(this, dispatcher,
            object : ConversationAnalysisGateway {
                override suspend fun judge(request: AnalysisRequest, context: ChatContext?): com.jev.probe.core.Analysis {
                    if (request.envelope.windowIdentity == a) withContext(NonCancellable) { gate.await() }
                    return judgment()
                }
                override suspend fun draftAndRank(request: AnalysisRequest, context: ChatContext?) = emptyList<com.jev.probe.core.RankedReply>()
            }, AnalysisContextProvider { null }, RequestIdSource { "r-${++sequence}" },
            object : ChatPipelineObserver { override fun onAnalysis(update: AnalysisUpdate) { flow.onAnalysis(update) } })
        ocr = OcrCaptureCoordinator(this, dispatcher,
            OcrCaptureWorker { request -> OcrCaptureOutcome.Completed(request, chat("OCR", "other")) },
            OcrRequestIdSource { "ocr" }, { w, e -> flow.isCurrentWindow(w, e) }, { flow.onOcr(it) })
        flow = ChatCaptureFlow(this, ChatSnapshotPipeline(ConversationIdSource { "c-${++sequence}" }),
            Settings(), actions, ui,
            object : ChatPipelineObserver { override fun onAnalysis(update: AnalysisUpdate) { updates += update } },
            { root })
        flow.onExtracted(flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        root = b
        flow.onExtracted(flow.onWindow(b, AccessibilityEventDecision.CAPTURE)!!, chat("乙", "me"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(updates.none { it is AnalysisUpdate.JudgmentReady || it is AnalysisUpdate.RepliesReady })
        assertEquals("乙", flow.currentEnvelope()?.snapshot?.title)
    }

    @Test fun leaving_disabling_or_rejection_invalidates_pending_work() = runTest {
        for (decision in listOf(AccessibilityEventDecision.HIDE_OVERLAY, AccessibilityEventDecision.PARK_IDLE)) {
            val h = Harness(this)
            h.root = a
            h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
            h.root = null
            h.flow.onWindow(null, decision)
            advanceTimeBy(900); runCurrent()
            assertNull(h.actions.request)
            assertTrue(h.actions.invalidations > 0)
        }
        val h = Harness(this)
        h.root = a
        val signal = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
        h.settings.allowed = false
        h.flow.onExtracted(signal, chat("拒绝", "other"))
        assertTrue(h.actions.invalidations > 0)
        assertNull(h.actions.request)
    }

    @Test fun duplicate_scan_buffers_early_update_and_releases_after_extraction() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        val request = h.actions.request!!
        val duplicate = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(request, judgment()))
        assertFalse(h.ui.events.any { it.contains("JudgmentReady") })
        h.flow.onExtracted(duplicate, chat("甲", "other"))
        assertEquals(1, h.ui.events.count { it.contains("JudgmentReady") })
    }

    @Test fun older_scan_in_same_window_cannot_release_deferred_result_or_replace_latest_snapshot() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        val oldRequest = h.actions.request!!
        val slow = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
        val latest = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(oldRequest, judgment()))
        h.flow.onExtracted(slow, chat("误读", "other"))
        assertEquals("甲", h.flow.currentEnvelope()?.snapshot?.title)
        assertFalse(h.ui.events.any { it.contains("JudgmentReady") })
        h.flow.onExtracted(latest, chat("甲", "other"))
        assertEquals(1, h.ui.events.count { it.contains("JudgmentReady") })
    }

    @Test fun pending_scan_blocks_old_candidate_fill_and_manual_analysis_in_same_window() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        val old = h.actions.request!!
        h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)
        assertFalse(h.flow.isCurrentFill(FillRequest(old.token, a, old.envelope.windowEpoch, "old reply")))
        h.flow.manualAnalyze()
        assertEquals(1, h.actions.analyzeCalls)
    }

    @Test fun pending_scan_holds_old_ocr_until_it_knows_whether_the_chat_changed() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, ChatSnapshot("甲", emptyList()))
        val intent = h.actions.ocr!!
        val request = com.jev.probe.capture.ocr.OcrCaptureRequest("ocr", a, intent.windowEpoch,
            intent.title, intent.bubbleRects, false, intent.signature)
        val pending = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
        val oldIdleCount = h.ui.events.count { it == "reset:甲" }
        h.flow.onOcr(OcrCaptureOutcome.Completed(request, chat("甲", "other")))
        assertNull(h.flow.currentEnvelope())
        h.flow.onExtracted(pending, chat("乙", "me"))
        assertEquals("乙", h.flow.currentEnvelope()?.snapshot?.title)
        assertEquals(oldIdleCount, h.ui.events.count { it == "reset:甲" })
    }

    @Test fun a_new_empty_tree_event_after_success_starts_new_ocr_and_drops_old_analysis() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, ChatSnapshot("甲", emptyList()))
        val first = h.actions.ocr!!
        h.flow.onOcr(OcrCaptureOutcome.Completed(com.jev.probe.capture.ocr.OcrCaptureRequest(
            "first", a, first.windowEpoch, first.title, first.bubbleRects, false, first.signature),
            chat("甲", "other")))
        advanceTimeBy(800); runCurrent()
        val old = h.actions.request!!
        val oldEpoch = h.flow.currentEpoch()
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, ChatSnapshot("甲", emptyList()))
        assertTrue(h.flow.currentEpoch() > oldEpoch)
        assertNotNull(h.actions.ocr)
        assertNotEquals(first.windowEpoch, h.actions.ocr!!.windowEpoch)
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(old, judgment()))
        assertFalse(h.ui.events.any { it.contains("JudgmentReady") })
        val second = h.actions.ocr!!
        h.flow.onOcr(OcrCaptureOutcome.Completed(com.jev.probe.capture.ocr.OcrCaptureRequest(
            "second", a, second.windowEpoch, second.title, second.bubbleRects, false, second.signature),
            ChatSnapshot("甲", listOf(Msg("other", "new message")))))
        assertTrue(h.flow.currentEnvelope()!!.generationId > old.envelope.generationId)
    }

    @Test fun old_ocr_result_cannot_enter_new_window_and_empty_tree_invalidates_analysis() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, ChatSnapshot("甲", emptyList()))
        val intent = h.actions.ocr!!
        h.root = b
        h.flow.onWindow(b, AccessibilityEventDecision.CAPTURE)
        val request = com.jev.probe.capture.ocr.OcrCaptureRequest("ocr", intent.window, intent.windowEpoch, intent.title, intent.bubbleRects, intent.manual, intent.signature)
        h.flow.onOcr(OcrCaptureOutcome.Completed(request, chat("甲", "other")))
        assertNull(h.flow.currentEnvelope())
        assertTrue(h.actions.ocrCancels > 0)
    }

    @Test fun slow_a_extraction_and_disabled_state_cannot_commit_into_b() = runTest {
        val h = Harness(this)
        h.root = a
        val slow = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
        h.root = b
        h.flow.onWindow(b, AccessibilityEventDecision.CAPTURE)
        h.flow.onExtracted(slow, chat("甲", "other"))
        assertNull(h.flow.currentEnvelope())
        val current = h.flow.onWindow(b, AccessibilityEventDecision.CAPTURE)!!
        h.flow.onExtracted(current, chat("乙", "other"))
        advanceTimeBy(800); runCurrent()
        val old = h.actions.request!!
        h.settings.enabledState = false
        h.flow.onWindow(b, AccessibilityEventDecision.CAPTURE)
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(old, judgment()))
        assertNull(h.flow.currentEnvelope())
        assertFalse(h.flow.isCurrentFill(FillRequest(old.token, b, old.envelope.windowEpoch, "reply")))
    }

    @Test fun duplicate_with_missing_overlay_restores_idle_without_new_analysis_and_missing_key_is_actionable() = runTest {
        val h = Harness(this)
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        assertEquals(1, h.actions.analyzeCalls)
        h.ui.showing = false
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        assertEquals(1, h.actions.analyzeCalls)
        assertTrue(h.ui.events.contains("reset:甲"))
        h.settings.hasKeyState = false
        val old = h.actions.request!!
        h.flow.manualAnalyze()
        assertEquals(1, h.actions.analyzeCalls)
        assertTrue(h.ui.events.any { it.startsWith("error:未设置判断接口密钥") })
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(old, judgment()))
        assertFalse(h.ui.events.any { it.contains("JudgmentReady") })
    }

    @Test fun missing_overlay_blocks_automatic_and_manual_analysis_requests() = runTest {
        val h = Harness(this)
        h.root = a
        h.settings.canPresentResultsState = false

        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        h.flow.manualAnalyze()

        assertEquals(0, h.actions.analyzeCalls)
        assertNull(h.actions.token)
    }

    @Test fun overlay_revocation_drops_in_flight_results_before_ui_and_behavior_observers() = runTest {
        val observed = mutableListOf<AnalysisUpdate>()
        val h = Harness(this, object : ChatPipelineObserver {
            override fun onAnalysis(update: AnalysisUpdate) { observed += update }
        })
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        val request = h.actions.request!!
        h.settings.canPresentResultsState = false

        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(request, judgment()))

        assertTrue(h.ui.events.none { it.startsWith("render:") })
        assertTrue(observed.isEmpty())
        assertNull(h.actions.token)
    }

    @Test fun overlay_restoration_requires_a_new_trigger_and_never_revives_old_results() = runTest {
        val observed = mutableListOf<AnalysisUpdate>()
        val h = Harness(this, object : ChatPipelineObserver {
            override fun onAnalysis(update: AnalysisUpdate) { observed += update }
        })
        h.root = a
        h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
        advanceTimeBy(800); runCurrent()
        val old = h.actions.request!!
        h.settings.canPresentResultsState = false
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(old, judgment()))

        h.settings.canPresentResultsState = true
        runCurrent()
        h.flow.onAnalysis(AnalysisUpdate.RepliesReady(old, emptyList()))
        assertEquals(1, h.actions.analyzeCalls)
        assertTrue(observed.isEmpty())

        h.flow.manualAnalyze()

        assertEquals(2, h.actions.analyzeCalls)
        assertNotEquals(old.token, h.actions.request?.token)
    }

    @Test fun repeated_park_on_same_unknown_window_keeps_manual_ocr_and_result() = runTest {
        val h = Harness(this)
        val unknown = WindowIdentity("org.telegram.messenger", 21)
        h.root = unknown
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        h.flow.manualOcr(unknown, "会话")
        val intent = h.actions.ocr!!
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        assertEquals(intent.windowEpoch, h.flow.currentEpoch())
        val request = com.jev.probe.capture.ocr.OcrCaptureRequest("manual", unknown, intent.windowEpoch,
            intent.title, intent.bubbleRects, true, intent.signature)
        h.flow.onOcr(OcrCaptureOutcome.Completed(request, chat("会话", "other")))
        assertNotNull(h.flow.currentEnvelope())
        assertEquals(1, h.actions.analyzeCalls)
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        assertNotNull(h.flow.currentEnvelope())
    }

    @Test fun `every real invalidation path synchronously notifies the observer once per epoch`() = runTest {
        fun acceptedHarness(observer: ChatPipelineObserver): Harness {
            val h = Harness(this, observer)
            h.root = a
            h.flow.onExtracted(h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!, chat("甲", "other"))
            return h
        }

        for (decision in listOf(AccessibilityEventDecision.HIDE_OVERLAY, AccessibilityEventDecision.PARK_IDLE)) {
            val epochs = mutableListOf<Long>()
            val h = acceptedHarness(object : ChatPipelineObserver {
                override fun onNavigationInvalidated(windowEpoch: Long) { epochs += windowEpoch }
            })
            epochs.clear()
            h.root = null
            h.flow.onWindow(null, decision)
            assertEquals(listOf(h.flow.currentEpoch()), epochs)
            h.flow.onWindow(null, decision)
            assertEquals(1, epochs.size)
        }

        val snapshots = listOf<ChatSnapshot?>(null, ChatSnapshot("连接中", listOf(Msg("other", "x"))),
            ChatSnapshot("甲", emptyList()))
        snapshots.forEach { snapshot ->
            val epochs = mutableListOf<Long>()
            val h = acceptedHarness(object : ChatPipelineObserver {
                override fun onNavigationInvalidated(windowEpoch: Long) { epochs += windowEpoch }
            })
            epochs.clear()
            val signal = h.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!
            h.flow.onExtracted(signal, snapshot)
            assertEquals(listOf(h.flow.currentEpoch()), epochs)
        }

        val deniedEpochs = mutableListOf<Long>()
        val denied = acceptedHarness(object : ChatPipelineObserver {
            override fun onNavigationInvalidated(windowEpoch: Long) { deniedEpochs += windowEpoch }
        })
        deniedEpochs.clear()
        denied.settings.allowed = false
        denied.flow.onExtracted(denied.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)!!,
            chat("拒绝", "other"))
        assertEquals(listOf(denied.flow.currentEpoch()), deniedEpochs)

        val disabledEpochs = mutableListOf<Long>()
        val disabled = acceptedHarness(object : ChatPipelineObserver {
            override fun onNavigationInvalidated(windowEpoch: Long) { disabledEpochs += windowEpoch }
        })
        disabledEpochs.clear()
        disabled.settings.enabledState = false
        disabled.flow.onWindow(a, AccessibilityEventDecision.CAPTURE)
        assertEquals(listOf(disabled.flow.currentEpoch()), disabledEpochs)
    }

    private fun chat(title: String, side: String) = ChatSnapshot(title, listOf(Msg(side, "message")))
    private fun judgment() = com.jev.probe.core.Analysis(null, null, null, null, null, null, null, emptyList(), 1)

    private class Harness(scope: kotlinx.coroutines.CoroutineScope,
        observer: ChatPipelineObserver = ChatPipelineObserver.None) {
        var root: WindowIdentity? = null
        val settings = Settings()
        val actions = Actions()
        val ui = Ui()
        var id = 0
        val flow = ChatCaptureFlow(scope, ChatSnapshotPipeline(ConversationIdSource { "c-${++id}" }), settings,
            actions, ui, observer, { root })
    }

    private class Settings : ChatCaptureSettings {
        var allowed = true
        var enabledState = true
        var hasKeyState = true
        var canPresentResultsState = true
        override val enabled get() = enabledState
        override val autoAnalyze = true
        override val ocrFallback = true
        override val ocrAutoAnalyze = true
        override val relationship = "friend"
        override val canPresentResults get() = canPresentResultsState
        override fun hasKey() = hasKeyState
        override fun isAllowed(title: String?) = allowed
    }

    private class Actions : ChatCaptureActions {
        var request: AnalysisRequest? = null
        var token: AnalysisToken? = null
        var invalidations = 0
        var ocr: OcrCaptureIntent? = null
        var ocrCancels = 0
        var analyzeCalls = 0
        var analysisSequence = 0
        override fun advanceTo(envelope: ChatSnapshotEnvelope) { token = null }
        override fun invalidateAnalysis() { invalidations++; token = null }
        override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken {
            analyzeCalls++
            val next = AnalysisToken(envelope.conversationId, envelope.generationId, "r-${++analysisSequence}")
            token = next; request = AnalysisRequest(next, envelope, relationship); return next
        }
        override fun isCurrentToken(token: AnalysisToken) = this.token == token
        override fun submitOcr(intent: OcrCaptureIntent) { ocr = intent }
        override fun cancelOcr() { ocrCancels++ }
    }

    private class Ui : ChatCaptureUi {
        val events = mutableListOf<String>()
        var showing = true
        override fun reset() { events += "reset" }
        override fun idle(snapshot: ChatSnapshot?) { events += "reset:${snapshot?.title}" }
        override fun render(update: AnalysisUpdate) { events += "render:${update.javaClass.simpleName}" }
        override fun hide() { events += "hide" }
        override fun park() { events += "park" }
        override fun error(message: String) { events += "error:$message" }
        override fun isShowing() = showing
    }
}
