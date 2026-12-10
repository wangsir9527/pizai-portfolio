package com.jev.probe.pet.overlay

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import com.jev.probe.pet.core.BubbleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings

/** Exercises our real Android surfaces while the first traversal is still queued. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidOverlayLifecycleTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val windows: List<View> get() = WindowInspector.getGlobalWindowViews()
    private val placement = WindowPlacement(250, 400, 64, 64, PetAnchor(282, 460))

    @Before fun allowOverlay() { ShadowSettings.setCanDrawOverlays(true) }

    @Test fun repeated_pet_attach_before_first_frame_reuses_one_window() {
        val pet = AndroidPetWindowSurface(context, 64, 6)
        pet.attach(placement)
        val original = windows.single()
        assertFalse("First traversal must still be pending", original.isAttachedToWindow)

        pet.attach(placement.copy(y = 600))
        pet.attach(placement.copy(y = 800))

        assertEquals("Repeated presence updates must not multiply pets", 1, windows.size)
        assertSame(original, windows.single())
        assertEquals(800, (original.layoutParams as WindowManager.LayoutParams).y)
        assertTrue(pet.isAttached)
    }

    @Test fun pet_update_before_first_frame_keeps_window_owned_and_removable() {
        val pet = AndroidPetWindowSurface(context, 64, 6)
        pet.attach(placement)
        val original = windows.single()
        assertFalse(original.isAttachedToWindow)

        pet.update(placement.copy(x = 100, y = 700))

        assertTrue("Pending draw is not a detached window", pet.isAttached)
        assertEquals(100, (original.layoutParams as WindowManager.LayoutParams).x)
        pet.remove()
        assertTrue("Updated window must not be orphaned", windows.isEmpty())
    }

    @Test fun pet_removed_before_first_frame_never_appears_later() {
        val pet = AndroidPetWindowSurface(context, 64, 6)
        pet.attach(placement)
        assertFalse(windows.single().isAttachedToWindow)

        pet.remove()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(pet.isAttached)
        assertTrue("Early close must remove the registered system window", windows.isEmpty())
    }

    @Test fun repeated_panel_open_before_first_frame_reuses_one_window() {
        val content = content()
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        panel.open()
        val original = windows.single()
        assertFalse(original.isAttachedToWindow)

        panel.open()
        panel.open()

        assertEquals(1, windows.size)
        assertSame(original, windows.single())
        assertTrue(content.isAttached)
        panel.close()
        assertTrue(windows.isEmpty())
    }

    @Test fun pending_bubble_replaced_by_panel_leaves_only_panel_window() {
        val content = content()
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        panel.showPetBubble("hello", BubbleStyle.NORMAL)
        val bubble = windows.single()
        assertFalse(bubble.isAttachedToWindow)

        panel.open()

        assertEquals("Mode change must remove even a not-yet-drawn bubble", 1, windows.size)
        assertFalse(windows.contains(bubble))
        val flags = (windows.single().layoutParams as WindowManager.LayoutParams).flags
        assertEquals(0, flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    @Test fun pending_content_reposition_remains_owned_until_close() {
        val content = content()
        content.show(ContentWindowMode.INTERACTIVE_PANEL,
            ContentWindowModel.Panel(ReplyPanelUiModel()), true)
        assertFalse(windows.single().isAttachedToWindow)

        content.reposition()
        content.remove()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(content.isAttached)
        assertTrue(windows.isEmpty())
    }

    @Test fun pending_content_close_removes_window_before_it_draws() {
        val content = content()
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        panel.open()
        assertFalse(windows.single().isAttachedToWindow)

        panel.close()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(content.isAttached)
        assertTrue(windows.isEmpty())
    }

    @Test fun failed_pending_pet_remove_keeps_ownership_and_can_be_retried() {
        val faults = WindowFaultContext(context)
        val pet = AndroidPetWindowSurface(faults, 64, 6)
        pet.attach(placement)
        val original = windows.single()
        faults.failRemove = true

        assertThrows(IllegalStateException::class.java) { pet.remove() }
        pet.attach(placement.copy(y = 700))

        assertEquals(1, windows.size)
        assertSame(original, windows.single())
        pet.remove()
        assertTrue(windows.isEmpty())
    }

    @Test fun failed_pending_content_remove_keeps_ownership_and_can_be_retried() {
        val faults = WindowFaultContext(context)
        val content = content(faults)
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        panel.open()
        faults.failRemove = true

        assertThrows(IllegalStateException::class.java) { panel.close() }
        assertTrue(content.isAttached)
        assertEquals(1, windows.size)
        panel.close()
        assertTrue(windows.isEmpty())
    }

    @Test fun failed_pending_pet_update_does_not_lose_the_registered_window() {
        val faults = WindowFaultContext(context)
        val pet = AndroidPetWindowSurface(faults, 64, 6)
        pet.attach(placement)
        val original = windows.single()
        faults.failUpdate = true

        assertThrows(IllegalStateException::class.java) { pet.update(placement.copy(y = 700)) }
        pet.attach(placement)

        assertSame(original, windows.single())
        pet.remove()
        assertTrue(windows.isEmpty())
    }

    @Test fun failed_pending_content_update_does_not_lose_the_registered_window() {
        val faults = WindowFaultContext(context)
        val content = content(faults)
        val panel = ReplyPanelController(content, FakeBubbleScheduler())
        panel.open()
        val original = windows.single()
        faults.failUpdate = true

        assertThrows(IllegalStateException::class.java) { panel.open() }
        panel.open()

        assertSame(original, windows.single())
        panel.close()
        assertTrue(windows.isEmpty())
    }

    private fun content(appContext: Context = context) = AndroidContentWindowSurface(appContext,
        AvailableBoundsProvider { AvailableBounds(0, 0, 360, 900) },
        OverlayBoundsResolver(8, 40, SpriteEnvelope.footYRatio), { placement }, { 0.92f })

    /** Inject only a failing system call; successful calls still use real Android windows. */
    private class WindowFaultContext(base: Context) : ContextWrapper(base) {
        var failRemove = false
        var failUpdate = false
        private val realManager = base.getSystemService(WindowManager::class.java)
        private val faultManager = object : WindowManager by realManager {
            override fun removeViewImmediate(view: View) {
                if (failRemove) { failRemove = false; error("remove rejected") }
                realManager.removeViewImmediate(view)
            }
            override fun updateViewLayout(view: View, params: ViewGroup.LayoutParams) {
                if (failUpdate) { failUpdate = false; error("update rejected") }
                realManager.updateViewLayout(view, params)
            }
        }
        override fun getSystemService(name: String): Any? =
            if (name == WINDOW_SERVICE) faultManager else super.getSystemService(name)
    }
}
