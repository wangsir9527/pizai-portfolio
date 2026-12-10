package com.jev.probe.pet.overlay

import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayWindowParamsTest {
    @Test fun pet_bubble_and_panel_have_only_content_sized_application_overlay_bounds() {
        val pet = AndroidPetWindowSurface.createLayoutParams(64, 100, 200)
        val bubble = AndroidContentWindowSurface.createLayoutParams(240, 120, 0, 0,
            ContentWindowMode.NON_TOUCHABLE_BUBBLE, 0.5f)
        val panel = AndroidContentWindowSurface.createLayoutParams(316, 400, 0, 0,
            ContentWindowMode.INTERACTIVE_PANEL, 0.92f)
        assertEquals(64, pet.width)
        assertEquals(64, pet.height)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, pet.type)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, bubble.type)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, panel.type)
        assertEquals(240, bubble.width)
        assertEquals(120, bubble.height)
        assertEquals(316, panel.width)
        assertEquals(400, panel.height)
        assertTrue(bubble.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertFalse(panel.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertFalse(bubble.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS != 0)
        assertTrue(bubble.alpha <= 0.8f)
    }
}
