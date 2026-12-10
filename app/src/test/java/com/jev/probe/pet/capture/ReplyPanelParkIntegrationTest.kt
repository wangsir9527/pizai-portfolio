package com.jev.probe.pet.capture

import com.jev.probe.capture.ChatCaptureActions
import com.jev.probe.capture.ChatCaptureFlow
import com.jev.probe.capture.ChatCaptureSettings
import com.jev.probe.capture.input.FillRequest
import com.jev.probe.capture.ocr.OcrCaptureIntent
import com.jev.probe.capture.pipeline.AnalysisRequest
import com.jev.probe.capture.pipeline.AnalysisFailure
import com.jev.probe.capture.pipeline.AnalysisStage
import com.jev.probe.capture.pipeline.AnalysisToken
import com.jev.probe.capture.pipeline.AnalysisUpdate
import com.jev.probe.capture.pipeline.ChatSnapshotEnvelope
import com.jev.probe.capture.pipeline.ChatSnapshotPipeline
import com.jev.probe.capture.pipeline.ConversationIdSource
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Analysis
import com.jev.probe.core.Msg
import com.jev.probe.core.RankedReply
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.core.RuntimeContextKey
import com.jev.probe.pet.overlay.AvailableBounds
import com.jev.probe.pet.overlay.AvailableBoundsProvider
import com.jev.probe.pet.overlay.ContentWindowModel
import com.jev.probe.pet.overlay.FakeBubbleScheduler
import com.jev.probe.pet.overlay.FakeContentWindowSurface
import com.jev.probe.pet.overlay.FakePetWindowSurface
import com.jev.probe.pet.overlay.OverlayBoundsResolver
import com.jev.probe.pet.overlay.PetAnchor
import com.jev.probe.pet.overlay.PetCaptureUiAdapter
import com.jev.probe.pet.overlay.PetOverlayHost
import com.jev.probe.pet.overlay.PetPositionStore
import com.jev.probe.pet.overlay.ReplyPanelController
import com.jev.probe.pet.overlay.TimedOverlayScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPanelParkIntegrationTest {
    private val supported = WindowIdentity("com.tencent.mm", 7)
    private val unknown = WindowIdentity("org.telegram.messenger", 21)

    @Test fun unreadable_chat_analysis_opens_an_explanation_that_survives_repeated_empty_scans() = runTest {
        val h = Harness(this, supported)
        h.scan(null)

        h.flow.manualAnalyze()

        assertTrue("The missing-input explanation must be visible", h.panel.isVisible)
        val model = (h.panel.currentModel as ContentWindowModel.Panel).model
        assertTrue(model.errorMessage?.contains("未读到") == true)
        assertFalse(model.loading)
        assertTrue(model.candidates.isEmpty())

        h.scan(null)

        assertTrue("Another unreadable scan must not flash away the explanation", h.panel.isVisible)
        assertEquals(model.errorMessage, (h.panel.currentModel as ContentWindowModel.Panel).model.errorMessage)
    }

    @Test fun pending_capture_analysis_opens_a_wait_explanation_without_showing_old_candidates() = runTest {
        for (runtimeReady in listOf(true, false)) {
            val h = Harness(this, supported, runtimeReady)
            val old = h.showReplies(openCandidates = !runtimeReady)
            h.flow.onWindow(supported, AccessibilityEventDecision.CAPTURE)

            h.flow.manualAnalyze()

            assertTrue(h.panel.isVisible)
            val model = (h.panel.currentModel as ContentWindowModel.Panel).model
            assertTrue(model.errorMessage?.contains("正在读取") == true)
            assertTrue("Pending feedback must clear old candidates in runtime-ready=$runtimeReady", model.candidates.isEmpty())
            assertNull(model.candidateSource)
            assertFalse(h.flow.isCurrentFill(old.fill))
            h.ui.onFillCandidate("旧候选", old.source)
            assertTrue(h.filled.isEmpty())
            h.panel.openRetainedCandidates()
            assertTrue((h.panel.currentModel as ContentWindowModel.Panel).model.candidates.isEmpty())
        }
    }

    @Test fun same_chat_confirmation_still_displays_deferred_reply_failure_after_wait_feedback() = runTest {
        val h = Harness(this, supported)
        val snapshot = ChatSnapshot("测试会话", listOf(Msg("me", "测试消息")))
        h.scan(snapshot)
        h.flow.manualAnalyze()
        val request = requireNotNull(h.actions.request)
        h.flow.onAnalysis(AnalysisUpdate.Started(request))
        h.flow.onAnalysis(AnalysisUpdate.JudgmentReady(request,
            Analysis(null, null, null, null, null, null, null, emptyList(), 1)))
        val pending = requireNotNull(h.flow.onWindow(supported, AccessibilityEventDecision.CAPTURE))
        h.flow.manualAnalyze()
        h.flow.onAnalysis(AnalysisUpdate.Failed(request,
            AnalysisFailure(AnalysisStage.REPLIES, "回复暂不可用，请重试", "TEST_FAILURE", true)))

        h.flow.onExtracted(pending, snapshot)

        assertTrue(h.panel.isVisible)
        val model = (h.panel.currentModel as ContentWindowModel.Panel).model
        assertEquals("回复暂不可用，请重试", model.errorMessage)
        assertFalse(model.loading)
        assertTrue(model.candidates.isEmpty())
    }

    @Test fun repeated_park_keeps_the_user_opened_panel_visible() = runTest {
        val h = Harness(this, unknown)
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        h.panel.open()
        val epoch = h.flow.currentEpoch()

        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)

        assertTrue("A repeated background event must not close the panel", h.panel.isVisible)
        assertTrue(h.panel.currentModel is ContentWindowModel.Panel)
        assertEquals(epoch, h.flow.currentEpoch())
    }

    @Test fun repeated_not_chat_scan_keeps_the_user_opened_panel_visible() = runTest {
        val h = Harness(this, supported)
        h.scan(null)
        h.panel.open()
        val epoch = h.flow.currentEpoch()

        h.scan(null)

        assertTrue("The same non-chat page must not close the panel again", h.panel.isVisible)
        assertTrue(h.panel.currentModel is ContentWindowModel.Panel)
        assertEquals(epoch, h.flow.currentEpoch())
    }

    @Test fun repeated_unconfirmed_title_scan_keeps_the_user_opened_panel_visible() = runTest {
        val h = Harness(this, supported)
        val connecting = ChatSnapshot("连接中", listOf(Msg("me", "消息")))
        h.scan(connecting)
        h.panel.open()
        val epoch = h.flow.currentEpoch()

        h.scan(connecting)

        assertTrue("The same unconfirmed title must not close the panel again", h.panel.isVisible)
        assertTrue(h.panel.currentModel is ContentWindowModel.Panel)
        assertEquals(epoch, h.flow.currentEpoch())
    }

    @Test fun switching_parked_windows_closes_the_previous_user_panel() = runTest {
        val h = Harness(this, unknown)
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        h.panel.open()
        val epoch = h.flow.currentEpoch()

        h.currentWindow = WindowIdentity("org.telegram.messenger", 22)
        h.flow.onWindow(h.currentWindow, AccessibilityEventDecision.PARK_IDLE)

        assertFalse(h.panel.isAttached)
        assertTrue(h.flow.currentEpoch() > epoch)
    }

    @Test fun leaving_chat_for_an_unknown_window_clears_old_replies_and_fill_authorization() = runTest {
        val h = Harness(this, supported)
        val old = h.showReplies()
        assertTrue(h.flow.isCurrentFill(old.fill))

        h.currentWindow = unknown
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)

        h.assertOldReplyCleared(old)
    }

    @Test fun changing_conversations_in_the_same_window_clears_old_replies_and_fill_authorization() = runTest {
        val h = Harness(this, supported)
        val old = h.showReplies()
        assertTrue(h.flow.isCurrentFill(old.fill))

        h.scan(ChatSnapshot("新会话", listOf(Msg("me", "新消息"))))

        h.assertOldReplyCleared(old)
    }

    @Test fun first_not_chat_scan_clears_old_replies_and_fill_authorization() = runTest {
        val h = Harness(this, supported)
        val old = h.showReplies()
        assertTrue(h.flow.isCurrentFill(old.fill))

        h.scan(null)

        h.assertOldReplyCleared(old)
    }

    @Test fun overlay_revocation_during_repeated_park_removes_both_windows() = runTest {
        val h = Harness(this, unknown)
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        h.panel.open()
        h.settings.canPresentResults = false

        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)

        assertFalse(h.pet.isAttached)
        assertFalse(h.panel.isAttached)
    }

    @Test fun overlay_revocation_during_repeated_not_chat_scan_removes_both_windows() = runTest {
        val h = Harness(this, supported)
        h.scan(null)
        h.panel.open()
        h.settings.canPresentResults = false

        h.scan(null)

        assertFalse(h.pet.isAttached)
        assertFalse(h.panel.isAttached)
    }

    @Test fun disabling_capture_during_repeated_park_removes_both_windows() = runTest {
        val h = Harness(this, unknown)
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        h.panel.open()
        h.settings.enabled = false

        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)

        assertFalse(h.pet.isAttached)
        assertFalse(h.panel.isAttached)
    }

    @Test fun repeated_park_recovers_the_pet_entry_after_an_attach_failure() = runTest {
        val h = Harness(this, unknown)
        h.pet.failNextAttach = true
        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        assertFalse(h.pet.isAttached)

        h.flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)

        assertTrue(h.pet.isVisible)
        assertFalse(h.panel.isAttached)
    }

    private data class OldReply(val source: RuntimeContextKey, val fill: FillRequest)

    private class Harness(scope: CoroutineScope, var currentWindow: WindowIdentity,
        runtimeReady: Boolean = true) {
        val settings = Settings()
        val pet = FakePetWindowSurface()
        private val motionClock = TimedOverlayScheduler()
        private val content = FakeContentWindowSurface()
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        private val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 0.9375f),
            AvailableBoundsProvider { AvailableBounds(0, 24, 1080, 2200) },
            object : PetPositionStore {
                override fun load(): PetAnchor? = null
                override fun save(anchor: PetAnchor) = Unit
            }, 64, motionClock, { motionClock.nowMs }, { error(it) })
        val filled = mutableListOf<String>()
        val ui = PetCaptureUiAdapter(host, panel, { PresenceMode.ACTIVE },
            { _, text -> filled += text }, canAttach = { settings.canPresentResults },
            runtimeCandidatesAvailable = { runtimeReady })
        val actions = Actions()
        private var conversationId = 0
        val flow = ChatCaptureFlow(scope,
            ChatSnapshotPipeline(ConversationIdSource { "conversation-${++conversationId}" }),
            settings, actions, ui, currentWindow = { currentWindow })

        fun scan(snapshot: ChatSnapshot?) {
            val signal = requireNotNull(flow.onWindow(currentWindow, AccessibilityEventDecision.CAPTURE))
            flow.onExtracted(signal, snapshot)
        }

        fun showReplies(openCandidates: Boolean = true): OldReply {
            scan(ChatSnapshot("旧会话", listOf(Msg("me", "旧消息"))))
            flow.manualAnalyze()
            val request = requireNotNull(actions.request)
            flow.onAnalysis(AnalysisUpdate.Started(request))
            flow.onAnalysis(AnalysisUpdate.RepliesReady(request, listOf(RankedReply("旧候选", 0.9))))
            val source = PetCaptureUiAdapter.sourceOf(request)
            if (openCandidates) {
                panel.openRetainedCandidates()
                val model = (panel.currentModel as ContentWindowModel.Panel).model
                assertEquals(listOf("旧候选"), model.candidates)
                assertEquals(source, model.candidateSource)
            }
            return OldReply(source, FillRequest(request.token, request.envelope.windowIdentity,
                request.envelope.windowEpoch, "旧候选"))
        }

        fun assertOldReplyCleared(old: OldReply) {
            assertFalse("Navigation must remove the old reply panel", panel.isAttached)
            assertFalse("The old request must no longer authorize filling", flow.isCurrentFill(old.fill))
            panel.openRetainedCandidates()
            val model = (panel.currentModel as ContentWindowModel.Panel).model
            assertTrue("Opening again must not restore stale candidates", model.candidates.isEmpty())
            assertNull(model.candidateSource)
            ui.onFillCandidate("旧候选", old.source)
            assertTrue("The adapter must reject the stale candidate", filled.isEmpty())
        }
    }

    private class Settings : ChatCaptureSettings {
        override var enabled = true
        override var canPresentResults = true
        override val autoAnalyze = false
        override val ocrFallback = false
        override val ocrAutoAnalyze = false
        override val relationship = "friend"
        override fun hasKey() = true
        override fun isAllowed(title: String?) = true
    }

    private class Actions : ChatCaptureActions {
        var request: AnalysisRequest? = null
        private var token: AnalysisToken? = null
        override fun advanceTo(envelope: ChatSnapshotEnvelope) { token = null }
        override fun invalidateAnalysis() { token = null }
        override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken {
            val next = AnalysisToken(envelope.conversationId, envelope.generationId, "request")
            token = next
            request = AnalysisRequest(next, envelope, relationship)
            return next
        }
        override fun isCurrentToken(token: AnalysisToken) = this.token == token
        override fun submitOcr(intent: OcrCaptureIntent) = Unit
        override fun cancelOcr() = Unit
    }
}
