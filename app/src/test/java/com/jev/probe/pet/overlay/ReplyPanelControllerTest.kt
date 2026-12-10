package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.pet.core.DismissReason
import com.jev.probe.pet.core.EventId
import com.jev.probe.pet.core.RuntimeContextKey
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPanelControllerTest {
    private val scheduler = FakeBubbleScheduler()
    private val events = mutableListOf<com.jev.probe.pet.core.PetEvent.BubbleDismissed>()
    private var nextId = 0
    private fun controller(surface: FakeContentWindowSurface) = ReplyPanelController(surface, scheduler,
        { EventId("bubble-${++nextId}") }, { Instant.parse("2026-09-24T00:00:00Z") }, events::add)

    @Test fun closing_panel_removes_content_window_and_switching_modes_removes_before_add() {
        val surface = FakeContentWindowSurface()
        val panel = controller(surface)
        panel.showPetBubble("hello", BubbleStyle.NORMAL)
        assertEquals(ContentWindowMode.NON_TOUCHABLE_BUBBLE, surface.mode)
        panel.open()
        assertEquals(ContentWindowMode.INTERACTIVE_PANEL, surface.mode)
        assertEquals(1, surface.removeCalls)
        panel.close()
        assertFalse(surface.isAttached)
        assertEquals(2, surface.removeCalls)
    }

    @Test fun successful_display_emits_one_stable_timeout_even_when_timer_replays() {
        val surface = FakeContentWindowSurface()
        controller(surface).showPetBubble("hello", BubbleStyle.NORMAL)
        scheduler.fireLatest()
        scheduler.fireLatest()
        assertEquals(1, events.size)
        assertEquals(EventId("bubble-1"), events.single().eventId)
        assertEquals(DismissReason.TIMEOUT, events.single().reason)
        assertFalse(surface.isAttached)
    }

    @Test fun failed_display_and_replaced_bubble_never_emit_timeout_for_old_display() {
        val surface = FakeContentWindowSurface().apply { failNextShow = true }
        val panel = controller(surface)
        runCatching { panel.showPetBubble("failed", BubbleStyle.NORMAL) }
        assertTrue(scheduler.tasks.isEmpty())
        panel.showPetBubble("first", BubbleStyle.NORMAL)
        val old = scheduler.tasks.last()
        panel.showPetBubble("second", BubbleStyle.NORMAL)
        old.fire()
        assertTrue(events.isEmpty())
        scheduler.fireLatest()
        assertEquals(1, events.size)
        assertEquals(EventId("bubble-2"), events.single().eventId)
    }

    @Test fun opening_panel_replaces_bubble_without_timeout_feedback() {
        val panel = controller(FakeContentWindowSurface())
        panel.showPetBubble("first", BubbleStyle.NORMAL)
        val old = scheduler.tasks.last()
        panel.open()
        old.fire()
        assertTrue(events.isEmpty())
    }

    @Test fun candidate_source_is_immutable_when_panel_is_rendered() {
        val surface = FakeContentWindowSurface()
        val panel = controller(surface)
        val source = RuntimeContextKey("chat.app", 5, 7, "conversation", 3, "request-1")
        panel.showCandidates(listOf("candidate"), source)
        val model = (surface.model as ContentWindowModel.Panel).model
        assertEquals(source, model.candidateSource)
        assertEquals(listOf("candidate"), model.candidates)
    }

    @Test fun long_press_menu_uses_existing_content_window_and_has_all_legacy_actions() {
        val surface = FakeContentWindowSurface()
        val panel = controller(surface)
        panel.open()
        panel.showMenu()
        assertEquals(0, surface.removeCalls)
        assertEquals(1, surface.showCalls)
        assertEquals(ContentWindowMode.INTERACTIVE_PANEL, surface.mode)
        assertEquals(setOf(PetMenuAction.ANALYZE, PetMenuAction.VOICE_CHAT, PetMenuAction.OCR_ONCE,
            PetMenuAction.SAVE_CONTACT, PetMenuAction.SETTINGS, PetMenuAction.HIDE_ONCE,
            PetMenuAction.CANCEL), (surface.model as ContentWindowModel.Menu).actions.toSet())
    }

    @Test fun cancelling_long_press_menu_restores_previous_panel_without_new_window() {
        val surface = FakeContentWindowSurface()
        val panel = controller(surface)
        panel.render(ReplyPanelUiModel(captureNote = "原面板"))
        panel.open()
        panel.showMenu()
        panel.dismissMenu()
        assertEquals("原面板", (surface.model as ContentWindowModel.Panel).model.captureNote)
        assertEquals(1, surface.showCalls)
        assertEquals(0, surface.removeCalls)
    }
}
