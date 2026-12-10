package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.BubbleStyle
import org.junit.Assert.*
import org.junit.Test

class ReplyPanelInteractionTest {
    @Test fun interaction_notifications_follow_actual_window_not_render_or_capture_hide() {
        val panel = ReplyPanelController(FakeContentWindowSurface(), FakeBubbleScheduler())
        val notifications = mutableListOf<Boolean>()
        panel.onInteractionChanged = { notifications += it }
        panel.open()
        panel.render(ReplyPanelUiModel())
        panel.showMenu()
        panel.setCaptureHidden(true)
        panel.setCaptureHidden(false)
        assertTrue(panel.isInteractionOpen)
        panel.close()
        assertEquals(listOf(true, false), notifications)
    }

    @Test fun failed_remove_keeps_interaction_occupied_until_retry_succeeds() {
        val surface = FakeContentWindowSurface()
        val panel = ReplyPanelController(surface, FakeBubbleScheduler())
        val notifications = mutableListOf<Boolean>()
        panel.onInteractionChanged = { notifications += it }
        panel.open()
        surface.failNextRemove = true
        assertThrows(IllegalStateException::class.java) { panel.close() }
        assertTrue(panel.isInteractionOpen)
        assertEquals(listOf(true), notifications)
        panel.close()
        assertFalse(panel.isInteractionOpen)
        assertEquals(listOf(true, false), notifications)
    }

    @Test fun failed_show_never_opens_and_failed_rebuild_releases_occupancy() {
        val surface = FakeContentWindowSurface()
        val panel = ReplyPanelController(surface, FakeBubbleScheduler())
        val notifications = mutableListOf<Boolean>()
        panel.onInteractionChanged = { notifications += it }
        surface.failNextShow = true
        assertThrows(IllegalStateException::class.java) { panel.open() }
        assertTrue(notifications.isEmpty())
        panel.open()
        surface.failNextShow = true
        assertThrows(IllegalStateException::class.java) { panel.showPetBubble("hi", BubbleStyle.NORMAL) }
        assertFalse(panel.isInteractionOpen)
        assertEquals(listOf(true, false), notifications)
    }
}
