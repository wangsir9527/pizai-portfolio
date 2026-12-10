package com.jev.probe.pet.capture

import com.jev.probe.capture.ChatCaptureActions
import com.jev.probe.capture.ChatCaptureFlow
import com.jev.probe.capture.ChatCaptureSettings
import com.jev.probe.capture.installCaptureOverlayMenu
import com.jev.probe.capture.ocr.MonotonicClock
import com.jev.probe.capture.ocr.OcrCaptureCoordinator
import com.jev.probe.capture.ocr.OcrCaptureIntent
import com.jev.probe.capture.ocr.OcrCaptureOutcome
import com.jev.probe.capture.ocr.OcrCaptureWorker
import com.jev.probe.capture.ocr.OcrRequestIdSource
import com.jev.probe.capture.ocr.ScreenCapture
import com.jev.probe.capture.ocr.ScreenshotDriver
import com.jev.probe.capture.ocr.ScreenshotResult
import com.jev.probe.capture.pipeline.AnalysisRequest
import com.jev.probe.capture.pipeline.AnalysisToken
import com.jev.probe.capture.pipeline.AnalysisUpdate
import com.jev.probe.capture.pipeline.ChatSnapshotEnvelope
import com.jev.probe.capture.pipeline.ChatSnapshotPipeline
import com.jev.probe.capture.pipeline.ConversationIdSource
import com.jev.probe.capture.pipeline.WindowIdentity
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.core.RankedReply
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.overlay.AvailableBounds
import com.jev.probe.pet.overlay.AvailableBoundsProvider
import com.jev.probe.pet.overlay.ContentWindowModel
import com.jev.probe.pet.overlay.FakeBubbleScheduler
import com.jev.probe.pet.overlay.FakeContentWindowSurface
import com.jev.probe.pet.overlay.FakePetWindowSurface
import com.jev.probe.pet.overlay.OverlayBoundsResolver
import com.jev.probe.pet.overlay.PetAnchor
import com.jev.probe.pet.overlay.PetCaptureUiAdapter
import com.jev.probe.pet.overlay.PetMenuAction
import com.jev.probe.pet.overlay.PetOverlayHost
import com.jev.probe.pet.overlay.PetPositionStore
import com.jev.probe.pet.overlay.ReplyPanelController
import com.jev.probe.pet.overlay.TimedOverlayScheduler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ManualOcrParkIntegrationTest {
    @Test
    fun supported_to_unknown_keeps_the_real_menu_entry_and_manual_ocr_lease_without_old_content() = runTest {
        val supported = WindowIdentity("com.tencent.mm", 7)
        val unknown = WindowIdentity("org.telegram.messenger", 21)
        var currentWindow: WindowIdentity? = supported
        val pet = FakePetWindowSurface()
        val motionClock = TimedOverlayScheduler()
        val content = FakeContentWindowSurface()
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        val host = PetOverlayHost(
            pet,
            panel,
            OverlayBoundsResolver(8, 40, 0.9375f),
            AvailableBoundsProvider { AvailableBounds(0, 24, 1080, 2200) },
            object : PetPositionStore {
                override fun load(): PetAnchor? = null
                override fun save(anchor: PetAnchor) = Unit
            },
            64, motionClock, { motionClock.nowMs }, { error(it) }
        )
        val filled = mutableListOf<Pair<AnalysisRequest, String>>()
        val ui = PetCaptureUiAdapter(host, panel, { PresenceMode.ACTIVE }, { request, text ->
            filled += request to text
        })
        val driverEntered = CompletableDeferred<Unit>()
        val driverResult = CompletableDeferred<ScreenshotResult>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val screenCapture = ScreenCapture(
            ScreenshotDriver {
                assertFalse(pet.isVisible)
                driverEntered.complete(Unit)
                driverResult.await()
            },
            host,
            MonotonicClock { testScheduler.currentTime },
            hideSettleMs = 0,
            mainDispatcher = dispatcher
        )
        lateinit var flow: ChatCaptureFlow
        lateinit var ocr: OcrCaptureCoordinator
        var lastIntent: OcrCaptureIntent? = null
        var ocrCancels = 0
        val actions = object : ChatCaptureActions {
            override fun advanceTo(envelope: ChatSnapshotEnvelope) = Unit
            override fun invalidateAnalysis() = Unit
            override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken? = null
            override fun isCurrentToken(token: AnalysisToken) = false
            override fun submitOcr(intent: OcrCaptureIntent) {
                lastIntent = intent
                ocr.submit(intent)
            }
            override fun cancelOcr() {
                ocrCancels++
                ocr.cancel()
            }
        }
        val settings = object : ChatCaptureSettings {
            var enabledState = true
            override val enabled get() = enabledState
            override val canPresentResults = true
            override val autoAnalyze = false
            override val ocrFallback = false
            override val ocrAutoAnalyze = false
            override val relationship = "friend"
            override fun hasKey() = true
            override fun isAllowed(title: String?) = true
        }
        flow = ChatCaptureFlow(
            this,
            ChatSnapshotPipeline(ConversationIdSource { "conversation" }),
            settings,
            actions,
            ui,
            currentWindow = { currentWindow }
        )
        ocr = OcrCaptureCoordinator(
            this,
            dispatcher,
            OcrCaptureWorker { request ->
                val failed = screenCapture.capture() as ScreenshotResult.Failed
                OcrCaptureOutcome.Failed(request, "SCREENSHOT_${failed.code}", failed.humanMessage, true)
            },
            OcrRequestIdSource { "manual-request" },
            flow::isCurrentWindow,
            flow::onOcr
        )
        installCaptureOverlayMenu(
            panel,
            installLongPress = { pet.onLongPress = it },
            installMenuAction = { content.onMenuAction = it },
            manualAnalyze = flow::manualAnalyze,
            manualOcr = {
                currentWindow?.let { window ->
                    val epoch = flow.currentEpoch()
                    if (flow.isCurrentWindow(window, epoch)) flow.manualOcr(window, "未知会话")
                }
            },
            saveContact = {},
            openSettings = {},
            hideOnce = host::detach,
            openVoiceChat = {}
        )

        val signal = requireNotNull(flow.onWindow(supported, AccessibilityEventDecision.CAPTURE))
        flow.onExtracted(signal, ChatSnapshot("旧会话", listOf(Msg("me", "旧消息"))))
        val oldEnvelope = requireNotNull(flow.currentEnvelope())
        val oldRequest = AnalysisRequest(
            AnalysisToken(oldEnvelope.conversationId, oldEnvelope.generationId, "old-request"),
            oldEnvelope,
            "friend"
        )
        ui.render(AnalysisUpdate.RepliesReady(oldRequest, listOf(RankedReply("旧候选", 0.9))))
        panel.showCandidates(listOf("旧候选"), PetCaptureUiAdapter.sourceOf(oldRequest))

        currentWindow = unknown
        flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)

        assertTrue(pet.isAttached)
        assertTrue(pet.isVisible)
        assertFalse(content.isAttached)
        assertNull(flow.currentEnvelope())
        ui.onFillCandidate("旧候选", PetCaptureUiAdapter.sourceOf(oldRequest))
        assertTrue(filled.isEmpty())

        pet.longPress()
        assertTrue(content.model is ContentWindowModel.Menu)
        content.selectMenuAction(PetMenuAction.OCR_ONCE)
        runCurrent()

        val intent = requireNotNull(lastIntent)
        assertEquals(unknown, intent.window)
        assertEquals(flow.currentEpoch(), intent.windowEpoch)
        assertTrue(intent.manual)
        assertTrue(driverEntered.isCompleted)
        assertFalse(pet.isVisible)

        val epochDuringManualOcr = flow.currentEpoch()
        val cancelsBeforeRepeatedPark = ocrCancels
        flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        runCurrent()
        assertEquals(epochDuringManualOcr, flow.currentEpoch())
        assertEquals(cancelsBeforeRepeatedPark, ocrCancels)
        assertFalse(pet.isVisible)

        driverResult.complete(ScreenshotResult.Failed(6, "当前窗口受保护，无法截屏"))
        advanceUntilIdle()
        assertTrue(pet.isAttached)
        assertTrue(pet.isVisible)

        currentWindow = WindowIdentity("com.jev.probe", 1)
        flow.onWindow(currentWindow, AccessibilityEventDecision.HIDE_OVERLAY)
        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)

        currentWindow = unknown
        flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        assertTrue(pet.isAttached)
        settings.enabledState = false
        flow.onWindow(unknown, AccessibilityEventDecision.PARK_IDLE)
        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)
    }
}
