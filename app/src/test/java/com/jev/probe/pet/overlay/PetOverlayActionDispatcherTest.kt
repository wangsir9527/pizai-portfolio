package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.*
import com.jev.probe.pet.runtime.*
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PetOverlayActionDispatcherTest {
    private class PausedUiDispatcher : CoroutineDispatcher() {
        private val queued = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queued.addLast(block) }
        fun runQueued() { while (queued.isNotEmpty()) queued.removeFirst().run() }
    }
    @Test fun seven_real_runtime_approvals_dispatch_once_with_matching_structured_receipts() = runTest {
        val harness = OverlayDispatcherHarness(this, StandardTestDispatcher(testScheduler))
        var next = 0
        val localActions = listOf(
            PetAction.PlayAnimation(PetAnimation.WAVE),
            PetAction.ShowPetBubble("private bubble", BubbleStyle.NORMAL),
            PetAction.HidePetBubble,
            PetAction.SetOverlayPresence(true, true),
            PetAction.OpenReplyPanel,
            PetAction.RequestConfirmation("private prompt")
        )
        val planner = PetActionPlanner { event, _, ids, _ ->
            if (event is PetEvent.PetTapped) localActions.map { ActionRequest(ActionRequestId(ids.next()), it) }
            else emptyList()
        }
        val runtime = harness.runtime(planner) { "action-${++next}" }
        runtime.start()
        assertEquals(SubmitResult.Accepted, runtime.submit(PetEvent.PetTapped(EventId("tap"), harness.now)))
        runCurrent()
        harness.gate.advanceSnapshot(harness.base)
        harness.gate.advanceAnalysis(harness.source)
        assertEquals(SubmitResult.Accepted,
            runtime.submit(PetEvent.AnalysisStarted(EventId("analysis"), harness.now, harness.source)))
        runCurrent()
        val candidates = PetAction.ShowReplyCandidates(listOf("private candidate"), harness.source)
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("candidates"), candidates), harness.source))))
        runCurrent()
        assertEquals(7, harness.approved.size)
        assertEquals(7, harness.receipts.size)
        assertTrue(harness.receipts.all { it is ExecutionReceipt.Succeeded })
        assertEquals(harness.approved.map { it.request.id }, harness.receipts.map { it.actionId })
        assertTrue(harness.receipts.filterIsInstance<ExecutionReceipt.Succeeded>().all {
            it.evidence.isEmpty() && it.surface != null && it.count >= 1
        })
        val candidateReceipt = harness.receipts.filterIsInstance<ExecutionReceipt.Succeeded>()
            .single { it.actionId == ActionRequestId("candidates") }
        assertEquals(1, candidateReceipt.count)
        assertEquals(1, harness.pet.playCalls)
        assertEquals(harness.source, (harness.content.model as ContentWindowModel.Panel).model.candidateSource)
        runtime.stop()
    }

    @Test fun same_id_same_action_replays_receipt_but_different_action_from_new_runtime_is_rejected() = runTest {
        val harness = OverlayDispatcherHarness(this, StandardTestDispatcher(testScheduler))
        fun planner(action: PetAction) = PetActionPlanner { event, _, ids, _ ->
            if (event is PetEvent.PetTapped) listOf(ActionRequest(ActionRequestId(ids.next()), action))
            else emptyList()
        }
        val first = harness.runtime(planner(PetAction.PlayAnimation(PetAnimation.WAVE))) { "same" }
        first.start()
        first.submit(PetEvent.PetTapped(EventId("tap-1"), harness.now))
        runCurrent()
        val approval = harness.approved.single()
        val initial = harness.receipts.single()
        assertEquals(initial, harness.dispatcher.dispatch(approval))
        assertEquals(1, harness.pet.playCalls)
        first.stop()
        val second = harness.runtime(planner(PetAction.HidePetBubble)) { "same" }
        second.start()
        second.submit(PetEvent.PetTapped(EventId("tap-2"), harness.now))
        runCurrent()
        assertEquals(ReceiptFailureReason.DUPLICATE,
            (harness.receipts.last() as ExecutionReceipt.Failed).reason)
        assertEquals(1, harness.pet.playCalls)
        second.stop()
    }

    @Test fun gate_becoming_stale_while_main_dispatch_is_queued_causes_zero_ui_effects() = runTest {
        val ui = PausedUiDispatcher()
        val harness = OverlayDispatcherHarness(this, ui)
        val runtime = harness.runtime(PetActionPlanner { _, _, _, _ -> emptyList() })
        harness.gate.advanceSnapshot(harness.base)
        harness.gate.advanceAnalysis(harness.source)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("analysis"), harness.now, harness.source))
        runCurrent()
        val action = PetAction.PlayAnimation(PetAnimation.WAVE)
        assertEquals(SubmitResult.Accepted, runtime.submit(listOf(ActionProposal(
            ActionRequest(ActionRequestId("queued"), action), harness.source))))
        runCurrent()
        assertEquals(0, harness.pet.playCalls)
        assertEquals(1, harness.approved.size)
        harness.gate.advanceAnalysis(harness.source.copy(requestId = "request-2"))
        ui.runQueued()
        runCurrent()
        assertEquals(0, harness.pet.playCalls)
        assertEquals(ReceiptFailureReason.STALE_CONTEXT,
            (harness.receipts.single() as ExecutionReceipt.Failed).reason)
        runtime.stop()
    }

    @Test fun queued_candidates_cannot_overwrite_capture_feedback_but_new_valid_results_can_display() = runTest {
        val uiDispatcher = PausedUiDispatcher()
        val harness = OverlayDispatcherHarness(this, uiDispatcher)
        val runtime = harness.runtime(PetActionPlanner { _, _, _, _ -> emptyList() })
        harness.gate.advanceSnapshot(harness.base)
        harness.gate.advanceAnalysis(harness.source)
        runtime.start()
        runtime.submit(PetEvent.AnalysisStarted(EventId("analysis"), harness.now, harness.source))
        runCurrent()
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("queued-candidates"),
            PetAction.ShowReplyCandidates(listOf("旧候选"), harness.source)), harness.source)))
        runCurrent()
        assertEquals(1, harness.approved.size)
        val captureUi = PetCaptureUiAdapter(harness.host, harness.panel, { PresenceMode.ACTIVE }, { _, _ -> })
        captureUi.error("正在读取当前聊天，请稍后再点分析。")

        uiDispatcher.runQueued()
        runCurrent()

        val waiting = (harness.content.model as ContentWindowModel.Panel).model
        assertTrue(waiting.errorMessage?.contains("正在读取") == true)
        assertTrue("A previously approved action must not restore old candidates over feedback", waiting.candidates.isEmpty())
        assertNull(waiting.candidateSource)
        assertEquals(ReceiptFailureReason.STALE_CONTEXT,
            (harness.receipts.single() as ExecutionReceipt.Failed).reason)

        // A new accepted result renders a model without the capture error before notifying runtime.
        harness.panel.render(ReplyPanelUiModel())
        runtime.submit(listOf(ActionProposal(ActionRequest(ActionRequestId("fresh-candidates"),
            PetAction.ShowReplyCandidates(listOf("新候选"), harness.source)), harness.source)))
        runCurrent()
        uiDispatcher.runQueued()
        runCurrent()

        assertEquals(listOf("新候选"), (harness.content.model as ContentWindowModel.Panel).model.candidates)
        assertTrue(harness.receipts.last() is ExecutionReceipt.Succeeded)
        runtime.stop()
    }

    @Test fun surface_exception_returns_sanitized_structured_failure() = runTest {
        val harness = OverlayDispatcherHarness(this, StandardTestDispatcher(testScheduler))
        harness.pet.failNextPlay = true
        val planner = PetActionPlanner { event, _, ids, _ ->
            if (event is PetEvent.PetTapped) listOf(ActionRequest(ActionRequestId(ids.next()),
                PetAction.PlayAnimation(PetAnimation.WAVE))) else emptyList()
        }
        val runtime = harness.runtime(planner) { "failed" }
        runtime.start()
        runtime.submit(PetEvent.PetTapped(EventId("tap"), harness.now))
        runCurrent()
        val receipt = harness.receipts.single()
        assertEquals(ActionRequestId("failed"), receipt.actionId)
        assertEquals(ReceiptFailureReason.DISPATCH_ERROR, (receipt as ExecutionReceipt.Failed).reason)
        assertFalse(receipt.toString().contains("private secret"))
        runtime.stop()
    }

    @Test fun every_catalog_animation_is_reachable_via_real_runtime_approval_and_one_dispatcher() = runTest {
        PetAnimation.entries.forEachIndexed { index, animation ->
            val harness = OverlayDispatcherHarness(this, StandardTestDispatcher(testScheduler))
            val planner = PetActionPlanner { event, _, ids, _ ->
                if (event is PetEvent.PetTapped) listOf(ActionRequest(ActionRequestId(ids.next()),
                    PetAction.PlayAnimation(animation))) else emptyList()
            }
            val runtime = harness.runtime(planner) { "animation-$index" }
            runtime.start()
            runtime.submit(PetEvent.PetTapped(EventId("tap-$index"), harness.now))
            runCurrent()
            assertEquals(animation.name, 1, harness.pet.playCalls)
            assertEquals(animation.name, animation, harness.pet.lastAnimation)
            assertTrue(animation.name, harness.receipts.single() is ExecutionReceipt.Succeeded)
            assertEquals(if (animation in PetAnimationCatalog.actionAssets) 4 else 1,
                PetAnimationCatalog.animation(animation).frames.size)
            runtime.stop()
        }
    }
}
