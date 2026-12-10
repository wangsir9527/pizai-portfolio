package com.jev.probe.pet.overlay

import com.jev.probe.capture.pipeline.*
import com.jev.probe.core.*
import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.*
import org.junit.Test

class PetCaptureUiAdapterTest {
    private val motionClock = TimedOverlayScheduler()
    private val pet = FakePetWindowSurface()
    private val content = FakeContentWindowSurface()
    private val panel = ReplyPanelController(content, FakeBubbleScheduler())
    private val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 0.9375f),
        AvailableBoundsProvider { AvailableBounds(0, 24, 1080, 2200) },
        object : PetPositionStore { override fun load(): PetAnchor? = null; override fun save(anchor: PetAnchor) {} }, 64,
        motionClock, { motionClock.nowMs }, { error(it) })
    private val filled = mutableListOf<Pair<AnalysisRequest, String>>()
    private val ui = PetCaptureUiAdapter(host, panel, { PresenceMode.ACTIVE }, { request, text ->
        filled += request to text
    })

    @Test fun analysis_projection_preserves_judgment_but_does_not_expand_ranked_replies() {
        val request = request("one")
        ui.idle(request.envelope.snapshot)
        ui.render(AnalysisUpdate.Started(request))
        ui.render(AnalysisUpdate.ContextReady(request, 2, 3, false))
        ui.render(AnalysisUpdate.JudgmentReady(request, Analysis(
            Choice("confirm_you_care", 0.8, emptyMap()), Score(6.0, 0.9, 9),
            Choice("care", 0.8, emptyMap()), 0.9, Choice("acknowledge", 0.8, emptyMap()),
            0.8, null, emptyList(), 10)))
        ui.render(AnalysisUpdate.RepliesReady(request, listOf(RankedReply("你好", 0.7))))
        val model = (content.model as ContentWindowModel.Panel).model
        assertEquals(2, model.contextNoteCount)
        assertEquals(3, model.contextHistoryCount)
        assertTrue(model.dangerText!!.contains("6/9"))
        assertTrue(model.intentText!!.contains("确认你在不在乎"))
        assertTrue(model.candidates.isEmpty())
        assertTrue(model.candidatePercents.isEmpty())
        assertNull(model.candidateSource)
    }

    @Test fun first_panel_invites_analysis_and_started_analysis_invites_retry() {
        val request = request("first")
        ui.idle(request.envelope.snapshot)
        panel.open()
        assertEquals("分析当前对话", (content.model as ContentWindowModel.Panel).model.analysisActionLabel)
        ui.render(AnalysisUpdate.Started(request))
        assertEquals("重新分析", (content.model as ContentWindowModel.Panel).model.analysisActionLabel)
        ui.reset()
        ui.idle(request.envelope.snapshot)
        panel.open()
        assertEquals("分析当前对话", (content.model as ContentWindowModel.Panel).model.analysisActionLabel)
    }

    @Test fun `degraded pet runtime uses the legacy candidate panel exactly once`() {
        val fallback = PetCaptureUiAdapter(host, panel, { PresenceMode.ACTIVE }, { _, _ -> },
            runtimeCandidatesAvailable = { false })
        val request = request("fallback")
        fallback.idle(request.envelope.snapshot)

        fallback.render(AnalysisUpdate.RepliesReady(request, listOf(RankedReply("可用候选", 0.9))))

        val model = (content.model as ContentWindowModel.Panel).model
        assertEquals(listOf("可用候选"), model.candidates)
        assertEquals(listOf(90), model.candidatePercents)
        assertEquals(PetCaptureUiAdapter.sourceOf(request), model.candidateSource)
        assertEquals(1, content.showCalls)
    }

    @Test fun `ready runtime retains the same bounded safe candidate identity used for fill`() {
        val request = request("ready-safe")
        ui.idle(request.envelope.snapshot)
        val long = "长".repeat(170)
        ui.render(AnalysisUpdate.RepliesReady(request, listOf(
            RankedReply("   ", 0.99),
            RankedReply("  安全👩‍💻  ", 0.91),
            RankedReply("甲\u202E乙", 0.73),
            RankedReply(long, 0.65),
            RankedReply("fourth", 0.55)
        )))
        val expected = listOf("安全👩‍💻", "甲 乙", "长".repeat(160))

        panel.showCandidates(expected, PetCaptureUiAdapter.sourceOf(request))

        val model = (content.model as ContentWindowModel.Panel).model
        assertEquals(expected, model.candidates)
        assertEquals(listOf(91, 73, 65), model.candidatePercents)
        ui.onFillCandidate(model.candidates.first(), model.candidateSource!!)
        assertEquals(listOf(request to "安全👩‍💻"), filled)
    }

    @Test fun `degraded fallback never exposes malformed bidi blank or fourth raw candidate`() {
        val fallbackFilled = mutableListOf<Pair<AnalysisRequest, String>>()
        val fallback = PetCaptureUiAdapter(host, panel, { PresenceMode.ACTIVE }, { request, text ->
            fallbackFilled += request to text
        }, runtimeCandidatesAvailable = { false })
        val request = request("fallback-safe")
        fallback.idle(request.envelope.snapshot)
        fallback.render(AnalysisUpdate.RepliesReady(request, listOf(
            RankedReply(" \uD800候选 ", 0.88),
            RankedReply("   ", 0.80),
            RankedReply("👩‍💻", 0.72),
            RankedReply("x\u202Ey", 0.64),
            RankedReply("fourth", 0.20)
        )))

        val model = (content.model as ContentWindowModel.Panel).model
        assertEquals(listOf("候选", "👩‍💻", "x y"), model.candidates)
        assertEquals(listOf(88, 72, 64), model.candidatePercents)
        assertTrue(model.candidates.all { com.jev.probe.pet.core.SafeTextBoundary.isSafe(it) })
        fallback.onFillCandidate(model.candidates.last(), model.candidateSource!!)
        assertEquals(listOf(request to "x y"), fallbackFilled)
    }

    @Test fun old_candidate_source_cannot_fill_after_reset_or_new_request() {
        val old = request("old")
        ui.idle(old.envelope.snapshot)
        ui.render(AnalysisUpdate.RepliesReady(old, listOf(RankedReply("旧", 0.8))))
        val oldSource = PetCaptureUiAdapter.sourceOf(old)
        panel.showCandidates(listOf("旧"), oldSource)
        ui.reset()
        ui.onFillCandidate("旧", oldSource)
        assertTrue(filled.isEmpty())
        val fresh = request("fresh")
        ui.render(AnalysisUpdate.RepliesReady(fresh, listOf(RankedReply("新", 0.9))))
        panel.showCandidates(listOf("新"), PetCaptureUiAdapter.sourceOf(fresh))
        ui.onFillCandidate("旧", oldSource)
        assertTrue(filled.isEmpty())
        ui.onFillCandidate("新", (content.model as ContentWindowModel.Panel).model.candidateSource!!)
        assertEquals(listOf(fresh to "新"), filled)
    }

    @Test fun park_clears_content_but_keeps_the_idle_pet_entry_attached() {
        ui.idle(ChatSnapshot("会话", emptyList()))
        panel.open()
        ui.park()

        assertTrue(pet.isAttached)
        assertFalse(content.isAttached)
        panel.open()
        assertEquals(ReplyPanelUiModel(), (content.model as ContentWindowModel.Panel).model)
    }

    @Test fun hide_removes_both_windows() {
        ui.idle(ChatSnapshot("会话", emptyList()))
        panel.open()
        ui.hide()
        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)
    }

    @Test fun park_never_displays_an_idle_pet_after_overlay_permission_is_revoked() {
        ui.idle(ChatSnapshot("会话", emptyList()))
        panel.open()
        val revoked = PetCaptureUiAdapter(host, panel, { PresenceMode.ACTIVE }, { _, _ -> },
            canAttach = { false })

        revoked.park()

        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)
    }

    @Test fun park_attach_failure_is_contained_and_the_next_park_recovers_the_entry() {
        pet.failNextAttach = true

        ui.park()
        assertFalse(pet.isAttached)
        assertFalse(content.isAttached)

        ui.park()
        assertTrue(pet.isAttached)
        assertFalse(content.isAttached)
    }

    @Test fun revoked_permission_during_attach_does_not_crash_capture_and_can_recover() {
        pet.failNextAttach = true
        ui.idle(ChatSnapshot("会话", emptyList()))
        assertFalse(pet.isAttached)
        ui.idle(ChatSnapshot("会话", emptyList()))
        assertTrue(pet.isAttached)
    }

    @Test fun panel_remove_failure_on_new_conversation_retries_as_full_detach() {
        ui.idle(ChatSnapshot("旧会话", emptyList()))
        panel.open()
        content.failNextRemove = true
        ui.reset()
        assertFalse(content.isAttached)
        assertFalse(pet.isAttached)
    }

    private fun request(id: String): AnalysisRequest {
        val envelope = ChatSnapshotEnvelope("conversation-$id", 1, "chat.app",
            ChatSnapshot("会话", emptyList(), note = "OCR 提示"), 7, 3)
        return AnalysisRequest(AnalysisToken(envelope.conversationId, 1, id), envelope, "关系")
    }
}
