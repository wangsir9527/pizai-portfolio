package com.jev.probe.pet.overlay

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidPetTouchTest {
    private fun withPet(context: Context = RuntimeEnvironment.getApplication(),
        test: (AndroidPetWindowSurface, View) -> Unit) {
        ShadowSettings.setCanDrawOverlays(true)
        val before = WindowInspector.getGlobalWindowViews().toSet()
        val pet = AndroidPetWindowSurface(context, 64, 6)
        pet.attach(WindowPlacement(8, 100, 64, 64, PetAnchor(40, 164)))
        try {
            val view = WindowInspector.getGlobalWindowViews().single { it !in before && it is PetSpriteView }
            test(pet, view)
        } finally { pet.remove() }
    }

    private fun dispatch(view: View, action: Int, x: Float = 20f, y: Float = 20f) {
        val event = MotionEvent.obtain(0L, SystemClock.uptimeMillis(), action, x, y, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun secondPointer(view: View) {
        val properties = Array(2) { i -> MotionEvent.PointerProperties().apply {
            id = i; toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        val coordinates = Array(2) { i -> MotionEvent.PointerCoords().apply {
            x = 20f + i * 10; y = 20f; pressure = 1f; size = 1f
        } }
        val event = MotionEvent.obtain(0L, SystemClock.uptimeMillis(),
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, properties, coordinates, 0, 0, 1f, 1f, 0, 0, 0, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun cancel_then_up_never_clicks_or_finishes_drag() = withPet { pet, view ->
        var taps = 0
        var ends = 0
        var cancels = 0
        pet.onTap = { taps++ }
        pet.onDragEnd = { _, _ -> ends++ }
        pet.onDragCancel = { cancels++ }
        dispatch(view, MotionEvent.ACTION_DOWN)
        dispatch(view, MotionEvent.ACTION_MOVE, 50f, 30f)
        dispatch(view, MotionEvent.ACTION_CANCEL, 50f, 30f)
        dispatch(view, MotionEvent.ACTION_UP, 50f, 30f)
        assertEquals(0, taps)
        assertEquals(0, ends)
        assertEquals(1, cancels)
    }

    @Test fun second_pointer_cancels_and_up_never_taps() = withPet { pet, view ->
        var taps = 0
        var cancels = 0
        pet.onTap = { taps++ }
        pet.onDragCancel = { cancels++ }
        dispatch(view, MotionEvent.ACTION_DOWN)
        secondPointer(view)
        dispatch(view, MotionEvent.ACTION_UP)
        assertEquals(0, taps)
        assertEquals(1, cancels)
    }

    @Test fun new_down_after_cancel_can_drag() = withPet { pet, view ->
        var drags = 0
        var ends = 0
        var starts = 0
        pet.onInteractionStart = { starts++ }
        pet.onDrag = { _, _ -> drags++ }
        pet.onDragEnd = { _, _ -> ends++ }
        dispatch(view, MotionEvent.ACTION_DOWN)
        dispatch(view, MotionEvent.ACTION_CANCEL)
        dispatch(view, MotionEvent.ACTION_DOWN)
        dispatch(view, MotionEvent.ACTION_MOVE, 50f, 30f)
        dispatch(view, MotionEvent.ACTION_UP, 50f, 30f)
        assertEquals(2, starts)
        assertEquals(1, drags)
        assertEquals(1, ends)
    }

    @Test fun hidden_or_removed_window_never_long_presses() {
        for (remove in listOf(false, true)) withPet { pet, view ->
            var longs = 0
            var cancels = 0
            pet.onLongPress = { longs++ }
            pet.onDragCancel = { cancels++ }
            dispatch(view, MotionEvent.ACTION_DOWN)
            if (remove) pet.remove() else pet.setVisible(false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            assertEquals(0, longs)
            assertEquals(1, cancels)
        }
    }

    @Test fun tap_and_long_press_do_not_drag() = withPet { pet, view ->
        var taps = 0
        var longs = 0
        var drags = 0
        var ends = 0
        pet.onTap = { taps++ }
        pet.onLongPress = { longs++ }
        pet.onDrag = { _, _ -> drags++ }
        pet.onInteractionEnd = { ends++ }
        dispatch(view, MotionEvent.ACTION_DOWN)
        dispatch(view, MotionEvent.ACTION_MOVE, 23f, 23f)
        dispatch(view, MotionEvent.ACTION_UP)
        dispatch(view, MotionEvent.ACTION_DOWN)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        dispatch(view, MotionEvent.ACTION_UP)
        assertEquals(1, taps)
        assertEquals(1, longs)
        assertEquals(0, drags)
        assertEquals(2, ends)
    }

    @Test fun repeated_attach_before_first_layout_still_one_window() = withPet { pet, view ->
        pet.attach(WindowPlacement(200, 300, 64, 64, PetAnchor(232, 364)))
        assertSame(view, WindowInspector.getGlobalWindowViews().single { it is PetSpriteView })
        assertFalse(view.isAttachedToWindow)
    }

    @Test fun callback_failure_clears_active_sequence() = withPet { pet, view ->
        var taps = 0
        var failures = 0
        pet.onTouchFailure = { failures++ }
        pet.onDrag = { _, _ -> error("callback failed") }
        pet.onTap = { taps++ }
        dispatch(view, MotionEvent.ACTION_DOWN)
        dispatch(view, MotionEvent.ACTION_MOVE, 50f, 30f)
        dispatch(view, MotionEvent.ACTION_UP)
        assertEquals(1, failures)
        pet.onDrag = null
        dispatch(view, MotionEvent.ACTION_DOWN)
        dispatch(view, MotionEvent.ACTION_UP)
        assertEquals(1, taps)
    }

    @Test fun real_touch_update_failure_is_contained() = verifyWindowFailure("update")
    @Test fun real_touch_reposition_failure_is_contained() = verifyWindowFailure("reposition")
    @Test fun real_long_press_remove_failure_is_contained() = verifyWindowFailure("remove")

    private fun verifyWindowFailure(stage: String) {
        val faults = TouchFaultContext(RuntimeEnvironment.getApplication())
        withPet(faults) { pet, view ->
            val clock = TimedOverlayScheduler()
            val area = AvailableBounds(0, 24, 400, 800)
            val content = AndroidContentWindowSurface(faults, AvailableBoundsProvider { area },
                OverlayBoundsResolver(8, 40, 1f), { null }, { 0.92f })
            val panel = ReplyPanelController(content, clock)
            val failures = mutableListOf<String>()
            val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 1f),
                AvailableBoundsProvider { area }, object : PetPositionStore {
                    override fun load(): PetAnchor? = null
                    override fun save(anchor: PetAnchor) = Unit
                }, 64, clock, { clock.nowMs }, { failures += it })
            host.attach(PresenceMode.ACTIVE)
            panel.open()
            val contentView = WindowInspector.getGlobalWindowViews().single { it !== view }
            pet.onInteractionStart = host::onInteractionStart
            pet.onInteractionEnd = host::onInteractionEnd
            pet.onDrag = host::onDrag
            pet.onDragEnd = host::onDragEnd
            pet.onDragCancel = host::onDragCancel
            pet.onTouchFailure = host::onTouchFailure
            pet.onLongPress = panel::close
            faults.rejectView = if (stage == "update") view else contentView
            faults.rejectRemove = stage == "remove"
            try {
                dispatch(view, MotionEvent.ACTION_DOWN)
                if (stage == "remove") shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
                else dispatch(view, MotionEvent.ACTION_MOVE, 50f, 30f)
                dispatch(view, MotionEvent.ACTION_UP)
                assertTrue(pet.isAttached)
                assertTrue("Failure must preserve content ownership", content.isAttached)
                assertEquals(listOf("touch_failed"), failures)
                assertEquals(0, clock.pendingCount)
            } finally {
                faults.rejectView = null
                host.detach()
            }
        }
    }

    private class TouchFaultContext(base: Context) : ContextWrapper(base) {
        var rejectView: View? = null
        var rejectRemove = false
        private val actual = base.getSystemService(WindowManager::class.java)
        private val manager = object : WindowManager by actual {
            override fun updateViewLayout(view: View, params: ViewGroup.LayoutParams) {
                if (!rejectRemove && view === rejectView) error("private window failure")
                actual.updateViewLayout(view, params)
            }
            override fun removeViewImmediate(view: View) {
                if (rejectRemove && view === rejectView) error("private window failure")
                actual.removeViewImmediate(view)
            }
        }
        override fun getSystemService(name: String): Any? =
            if (name == WINDOW_SERVICE) manager else super.getSystemService(name)
    }

    @Test fun pet_window_uses_absolute_coordinates_and_allows_edge_peek() {
        val p = AndroidPetWindowSurface.createLayoutParams(64, -24, 200)
        assertEquals(64, p.width)
        assertEquals(64, p.height)
        assertEquals(Gravity.TOP or Gravity.LEFT, p.gravity)
        assertEquals(0, p.fitInsetsTypes)
        assertTrue(p.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS != 0)
        assertTrue(p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(-24, p.x)
    }

    @Test fun content_coordinates_match_pet_but_stay_inside_bounds() {
        val p = AndroidContentWindowSurface.createLayoutParams(200, 100, 8, 32,
            ContentWindowMode.INTERACTIVE_PANEL, 0.92f)
        assertEquals(Gravity.TOP or Gravity.LEFT, p.gravity)
        assertEquals(0, p.fitInsetsTypes)
        assertEquals(0, p.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        assertEquals(8, p.x)
        assertEquals(32, p.y)
    }
}
