package com.jev.probe.pet.integration.chat

import com.jev.probe.capture.*
import com.jev.probe.capture.input.FillRequest
import com.jev.probe.capture.ocr.OcrCaptureIntent
import com.jev.probe.capture.pipeline.*
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.core.*
import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.support.InMemoryPetMemoryRepository
import com.jev.probe.pet.overlay.*
import com.jev.probe.pet.personality.PersonalityPolicy
import com.jev.probe.pet.runtime.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PetChatIntegrationTest {
    @Test fun `real flow reaches runtime brain approved dispatcher and candidate skill`() = runTest {
        val harness = Harness(this)
        harness.start()

        harness.completeAnalysis(normalAnalysis(), adversarialReplies())
        runCurrent()

        assertEquals(harness.diagnostics(), 1, harness.brainCalls)
        assertTrue(harness.dispatched.any { it.first is PetAction.ShowReplyCandidates })
        assertTrue(harness.dispatched.any { it.first is PetAction.ShowPetBubble })
        val candidate = harness.dispatched.single { it.first is PetAction.ShowReplyCandidates }
        val receipt = candidate.second as ExecutionReceipt.Succeeded
        assertEquals(ReceiptSurface.REPLY_PANEL, receipt.surface)
        assertEquals(safeReplies().size, receipt.count)
        assertTrue(receipt.evidence.isEmpty())
        assertEquals(harness.requestKey,
            (candidate.first as PetAction.ShowReplyCandidates).source)
        assertTrue(harness.dispatched.none { it.first is PetAction.RequestConfirmation })
        harness.tapPet()
        runCurrent()
        assertEquals(safeReplies(), harness.visibleCandidates())
        harness.fillVisibleCandidate(1)
        assertEquals(listOf("甲 乙"), harness.filledTexts)
    }

    @Test fun `sensitive completed analysis produces no candidate panel or free text bubble`() = runTest {
        val harness = Harness(this)
        harness.start()

        harness.completeAnalysis(normalAnalysis().copy(dangerLevel = Score(9.0, 1.0, 9)))
        runCurrent()

        assertTrue(harness.dispatched.none {
            it.first is PetAction.ShowReplyCandidates || it.first is PetAction.ShowPetBubble
        })
    }

    @Test fun `behavior model failure stays silent while local candidates remain usable`() = runTest {
        val harness = Harness(this, brainResult = BrainResult.Failed(AnalysisFailureReason.MODEL))
        harness.start()

        harness.completeAnalysis(normalAnalysis())
        runCurrent()

        assertTrue(harness.dispatched.any { it.first is PetAction.ShowReplyCandidates })
        assertTrue(harness.dispatched.none { it.first is PetAction.ShowPetBubble })
    }

    @Test fun `sensitive policy denial retains candidates until one user tap opens them`() = runTest {
        val harness = Harness(this)
        harness.start()

        harness.completeAnalysis(normalAnalysis().copy(
            dangerLevel = Score(9.0, 1.0, 9),
            trueIntent = Choice("request_action", 1.0, emptyMap())), adversarialReplies())
        runCurrent()

        assertTrue(harness.visibleCandidates().isEmpty())
        assertTrue(harness.dispatched.none { it.first is PetAction.ShowReplyCandidates })

        harness.tapPet()
        runCurrent()

        assertEquals(safeReplies(), harness.visibleCandidates())
        assertEquals(1, harness.dispatched.count { it.first is PetAction.OpenReplyPanel })
        assertTrue(harness.dispatched.none { it.first is PetAction.ShowReplyCandidates })
    }

    @Test fun `hide and close fence an uncancellable late brain result`() = runTest {
        val delayed = CompletableDeferred<BrainResult>()
        val harness = Harness(this, delayedBrain = delayed)
        harness.start()
        harness.completeAnalysis(normalAnalysis())
        runCurrent()
        assertEquals(harness.diagnostics(), 1, harness.brainCalls)

        harness.flow.onWindow(null, AccessibilityEventDecision.HIDE_OVERLAY)
        harness.close()
        delayed.complete(decision())
        runCurrent()

        assertTrue(harness.dispatched.none { it.first is PetAction.ShowPetBubble })
        assertEquals(SubmitResult.Closed, harness.runtime.submit(
            PetEvent.PetTapped(EventId("after-close"), Instant.EPOCH)))
    }

    @Test fun `queued completion revoked before consumer has no transport result or pet admission`() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.completeAnalysis(normalAnalysis())

        harness.setOverlayAvailable(false)
        runCurrent()

        assertEquals(0, harness.brainCalls)
        assertEquals(0, harness.completedAdmissions())
        assertNull(harness.currentAdmission().current?.requestId)
        assertTrue(harness.dispatched.none { it.first is PetAction.ShowReplyCandidates })
    }

    @Test fun `overlay revocation during behavior request fences its result proposal and admission`() = runTest {
        val delayed = CompletableDeferred<BrainResult>()
        val harness = Harness(this, delayedBrain = delayed)
        harness.start()
        harness.completeAnalysis(normalAnalysis())
        runCurrent()
        assertEquals(1, harness.brainCalls)

        harness.setOverlayAvailable(false)
        delayed.complete(decision())
        runCurrent()

        assertNull(harness.currentAdmission().current?.requestId)
        assertTrue(harness.dispatched.none { it.first is PetAction.ShowPetBubble })
    }

    @Test fun `restored overlay requires one new manual trigger and never revives revoked work`() = runTest {
        val delayed = CompletableDeferred<BrainResult>()
        val harness = Harness(this, delayedBrain = delayed)
        harness.start()
        harness.completeAnalysis(normalAnalysis())
        runCurrent()
        harness.setOverlayAvailable(false)
        delayed.complete(decision())
        runCurrent()
        assertNull(harness.currentAdmission().current?.requestId)

        harness.setOverlayAvailable(true)
        runCurrent()
        assertEquals(1, harness.brainCalls)
        assertTrue(harness.dispatched.none { it.first is PetAction.ShowPetBubble })

        harness.flow.manualAnalyze()
        harness.completeAnalysis(normalAnalysis())
        runCurrent()

        assertEquals(2, harness.brainCalls)
        assertEquals(1, harness.dispatched.count { it.first is PetAction.ShowPetBubble })
        assertEquals("request-2", harness.currentAdmission().current?.requestId)
    }

    private class Harness(
        private val testScope: TestScope,
        private val brainResult: BrainResult = decision(),
        private val delayedBrain: CompletableDeferred<BrainResult>? = null
    ) {
        private val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        private val now = Instant.parse("2026-09-24T04:00:00Z")
        private val window = WindowIdentity("com.chat", 7)
        private var overlayAvailable = true
        private val settings = object : ChatCaptureSettings {
            override val enabled = true
            override val canPresentResults get() = overlayAvailable
            override val autoAnalyze = false
            override val ocrFallback = false
            override val ocrAutoAnalyze = false
            override val relationship = "friend"
            override fun hasKey() = true
            override fun isAllowed(title: String?) = true
        }
        private val actions = Actions()
        private val gate = MonotonicConversationGate()
        private val pet = FakePetWindowSurface()
        private val motionClock = TimedOverlayScheduler()
        private val content = FakeContentWindowSurface()
        private val panel = ReplyPanelController(content, FakeBubbleScheduler())
        private val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 0.9375f),
            AvailableBoundsProvider { AvailableBounds(0, 24, 1080, 2200) },
            object : PetPositionStore {
                override fun load(): PetAnchor? = null
                override fun save(anchor: PetAnchor) = Unit
            }, 64, motionClock, { motionClock.nowMs }, { error(it) })
        val dispatched = mutableListOf<Pair<PetAction, ExecutionReceipt>>()
        val filledTexts = mutableListOf<String>()
        private val emitted = mutableListOf<Pair<PetEvent, SubmitResult>>()
        private val overlay = PetOverlayActionDispatcher(host, panel, dispatcher, { _, _ -> })
        private var nextId = 0
        private val ids = PetIdGenerator { "integration-${++nextId}" }
        var brainCalls = 0
        val runtime = PetRuntime(
            testScope.backgroundScope,
            gate,
            InMemoryPetMemoryRepository(),
            PetActionDispatcher { approved ->
                overlay.dispatch(approved).also { dispatched += approved.request.action to it }
            },
            LocalPetActionPlanner(),
            PetActionPolicy(ZoneId.of("Asia/Shanghai")),
            PetClock { now },
            ids,
            PetRandom { 0.5f }
        )
        private val privacy = object : BehaviorPrivacyAuthorization {
            override fun mayUseCurrentScene() = overlayAvailable
            override fun mayUseMemory() = false
        }
        private val coordinator = ChatBrainCoordinator(
            testScope.backgroundScope,
            dispatcher,
            gate,
            runtime.state,
            runtime.health,
            PetBrain {
                brainCalls++
                delayedBrain?.let { withContext(NonCancellable) { it.await() } } ?: brainResult
            },
            AuthorizedMemoryContextProvider(privacy, MemorySummaryLoader { _, _ -> emptyList() }),
            privacy,
            BrainInvocationPolicy(),
            PersonalityPolicy(),
            ids,
            { now },
            PetProposalSink(runtime::submit)
        )
        private val eventSource = ChatEventSource(
            testScope.backgroundScope,
            dispatcher,
            gate,
            PetEventSink { event -> runtime.submit(event).also { emitted += event to it } },
            AnalysisCompletionSink(coordinator::onAnalysisCompleted),
            privacy,
            ChatAnalysisPetMapper(),
            { now },
            ids,
            onContextChanged = coordinator::onContextChanged
        )
        private val ui = PetCaptureUiAdapter(host, panel, { PresenceMode.LOW_DISTURBANCE },
            { _, text -> filledTexts += text })
        val flow = ChatCaptureFlow(
            testScope.backgroundScope,
            ChatSnapshotPipeline(ConversationIdSource { "conversation" }),
            settings,
            actions,
            ui,
            eventSource,
            { window },
            debounceMs = 0
        )
        lateinit var requestKey: RuntimeContextKey

        suspend fun start() {
            runtime.start()
            val signal = flow.onWindow(window, AccessibilityEventDecision.CAPTURE)!!
            flow.onExtracted(signal, ChatSnapshot("friend", listOf(Msg("other", "hello"))))
            testScope.runCurrent()
            flow.manualAnalyze()
        }

        fun completeAnalysis(analysis: Analysis, replies: List<RankedReply> = listOf(
            RankedReply("reply one", 0.7), RankedReply("reply two", 0.3))) {
            val request = actions.request ?: error("analysis was not requested")
            requestKey = analysisKey(request)
            flow.onAnalysis(AnalysisUpdate.Started(request))
            flow.onAnalysis(AnalysisUpdate.JudgmentReady(request, analysis))
            flow.onAnalysis(AnalysisUpdate.RepliesReady(request, replies))
            flow.onAnalysis(AnalysisUpdate.Finished(request))
        }

        fun setOverlayAvailable(available: Boolean) {
            overlayAvailable = available
        }

        fun completedAdmissions(): Int = emitted.count { it.first is PetEvent.AnalysisCompleted }

        fun currentAdmission(): GateSnapshot = gate.snapshot()

        suspend fun tapPet() {
            runtime.submit(PetEvent.PetTapped(EventId("tap"), now))
        }

        fun visibleCandidates(): List<String> =
            ((content.model as? ContentWindowModel.Panel)?.model?.candidates).orEmpty()

        fun fillVisibleCandidate(index: Int) {
            val model = (content.model as ContentWindowModel.Panel).model
            ui.onFillCandidate(model.candidates[index], model.candidateSource!!)
        }

        suspend fun close() {
            coordinator.close()
            eventSource.close(flow.currentEpoch())
            flow.close()
            runtime.stop()
        }

        fun diagnostics(): String = "gate=${gate.snapshot()} health=${runtime.health.value} " +
            "state=${runtime.state.value} events=${emitted.map { it.first.javaClass.simpleName to it.second }} " +
            "actions=${dispatched.map { it.first.javaClass.simpleName to it.second }} " +
            "flowEnvelope=${flow.currentEnvelope()} actionEnvelope=${actions.envelope} " +
            "request=${actions.request}"

        private inner class Actions : ChatCaptureActions {
            var envelope: ChatSnapshotEnvelope? = null
            var request: AnalysisRequest? = null
            var requestSequence = 0
            override fun advanceTo(envelope: ChatSnapshotEnvelope) { this.envelope = envelope }
            override fun invalidateAnalysis() { request = null }
            override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken {
                val token = AnalysisToken(envelope.conversationId, envelope.generationId,
                    "request-${++requestSequence}")
                request = AnalysisRequest(token, envelope, relationship)
                return token
            }
            override fun isCurrentToken(token: AnalysisToken) = request?.token == token
            override fun submitOcr(intent: OcrCaptureIntent) = Unit
            override fun cancelOcr() = Unit
        }
    }

    companion object {
        private fun normalAnalysis() = Analysis(
            Choice("casual_chat", 0.9, emptyMap()),
            Score(1.0, 0.9, 9),
            Choice("nothing", 0.9, emptyMap()),
            0.8,
            Choice("say_less", 0.9, emptyMap()),
            0.8,
            null,
            emptyList(),
            1
        )

        private fun decision() = BrainResult.Decided(BehaviorDecision(
            BehaviorIntent.SPEAK,
            PetMood.MISCHIEVOUS,
            PetAnimation.MISCHIEVOUS,
            "哟，这次反应还挺快。",
            PetTone.PLAYFUL,
            0.9f
        ))

        private fun adversarialReplies() = listOf(
            RankedReply("   ", 0.99),
            RankedReply("  安全👩‍💻  ", 0.91),
            RankedReply("甲\u202E乙", 0.73),
            RankedReply("长".repeat(170), 0.65),
            RankedReply("fourth", 0.20)
        )

        private fun safeReplies() = listOf("安全👩‍💻", "甲 乙", "长".repeat(160))
    }
}
