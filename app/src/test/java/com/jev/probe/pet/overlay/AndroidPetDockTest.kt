package com.jev.probe.pet.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import com.jev.probe.R
import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings
import android.view.inspector.WindowInspector
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidPetDockTest {
    private fun withDock(left: Boolean = false, mode: PresenceMode = PresenceMode.LOW_DISTURBANCE,
        test: (PetOverlayHost, PetSpriteView, TimedOverlayScheduler) -> Unit) {
        ShadowSettings.setCanDrawOverlays(true)
        val before = WindowInspector.getGlobalWindowViews().toSet()
        val context = RuntimeEnvironment.getApplication()
        val surface = AndroidPetWindowSurface(context, 64, 6)
        val clock = TimedOverlayScheduler()
        val panel = ReplyPanelController(FakeContentWindowSurface(), clock)
        val host = PetOverlayHost(surface, panel, OverlayBoundsResolver(8, 40, 1f),
            AvailableBoundsProvider { AvailableBounds(0, 24, 400, 800) }, object : PetPositionStore {
                override fun load() = PetAnchor(if (left) 0 else 400, 400)
                override fun save(anchor: PetAnchor) = Unit
            }, 64, clock, { clock.nowMs }, { fail(it) })
        panel.onInteractionChanged = host::onPanelInteractionChanged
        host.attach(mode)
        val view = WindowInspector.getGlobalWindowViews().single { it !in before && it is PetSpriteView } as PetSpriteView
        view.layout(0, 0, 64, 64)
        try { test(host, view, clock) } finally { host.detach() }
    }

    private fun pixels(view: PetSpriteView): IntArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return IntArray(4096).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64); bitmap.recycle() }
    }

    private fun reference(name: String, standing: Boolean = false): IntArray {
        val context = RuntimeEnvironment.getApplication()
        val resource = if (standing && name.isEmpty()) R.drawable.pet_emotion_idle else
            context.resources.getIdentifier(name, "drawable", context.packageName)
        assertTrue("Missing runtime frame $name", resource != 0)
        val drawable = requireNotNull(context.getDrawable(resource))
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Literal float32 transform for the independently reviewed 52,8..461,480 envelope.
        if (standing) { canvas.translate(-2.7796607f, -1.0847473f); canvas.scale(64f / 472f, 64f / 472f) }
        else canvas.scale(0.125f, 0.125f)
        drawable.setBounds(0, 0, 512, 512)
        drawable.draw(canvas)
        return IntArray(4096).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64); bitmap.recycle() }
    }

    private fun assertFrame(expected: IntArray, actual: IntArray) {
        // Compare actual raster output; a changed catalog entry or ignored pose must fail.
        assertArrayEquals(expected, actual)
    }

    private fun expandedTransitionReference(): IntArray {
        val context = RuntimeEnvironment.getApplication()
        val body = requireNotNull(context.getDrawable(R.drawable.pet_emotion_idle))
        val peekId = context.resources.getIdentifier("pet_dock_right_open", "drawable", context.packageName)
        val peek = requireNotNull(context.getDrawable(peekId))
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Hand-derived: t=80/240, cubic ease gives x=337, so (337-328)/(360-328)=9/32.
        val bodyLayer = canvas.saveLayerAlpha(0f, 0f, 64f, 64f, 183)
        val bodyTransform = canvas.save()
        canvas.translate(-2.7796607f, -1.0847473f)
        canvas.scale(64f / 472f, 64f / 472f)
        body.setBounds(0, 0, 512, 512)
        body.draw(canvas)
        canvas.restoreToCount(bodyTransform)
        canvas.restoreToCount(bodyLayer)
        canvas.scale(0.125f, 0.125f)
        peek.setBounds(0, 0, 512, 512)
        peek.alpha = 71
        peek.draw(canvas)
        return IntArray(4096).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64); bitmap.recycle() }
    }

    @Test fun low_disturbance_renders_the_complete_inward_peek_for_each_edge() {
        for (left in listOf(true, false)) withDock(left) { _, view, _ ->
            assertFrame(reference("pet_dock_${if (left) "left" else "right"}_open"), pixels(view))
        }
    }

    @Test fun repeated_idle_actions_and_bounds_refresh_do_not_restart_the_blink_wait() = withDock { host, view, _ ->
        val open = reference("pet_dock_right_open")
        val closed = reference("pet_dock_right_closed")
        assertFalse(open.contentEquals(closed))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(7990))
        host.play(PetAnimation.IDLE)
        host.onBoundsChanged()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        assertFrame(closed, pixels(view))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
        assertFrame(open, pixels(view))
    }

    @Test fun tap_blends_out_and_eight_second_return_restores_the_peek() = withDock { host, view, clock ->
        val open = reference("pet_dock_right_open")
        val standing = reference("", standing = true)
        host.setPresence(true, true)
        clock.advanceBy(80)
        val during = pixels(view)
        assertEquals(337, host.currentPlacement!!.x)
        assertFrame(expandedTransitionReference(), during)
        assertFalse("Transition must not snap to the standing pose", during.contentEquals(standing))
        assertFalse("Transition must begin leaving the peek", during.contentEquals(open))
        clock.advanceBy(160)
        assertFrame(standing, pixels(view))
        clock.advanceBy(8240)
        assertFrame(open, pixels(view))
    }

    @Test fun dragging_and_active_mode_use_the_full_body_not_a_rotated_standing_crop() {
        withDock { host, view, _ ->
            host.onInteractionStart()
            host.onDrag(200, 300)
            assertFrame(reference("", standing = true), pixels(view))
        }
        withDock(mode = PresenceMode.ACTIVE) { _, view, _ ->
            assertFrame(reference("", standing = true), pixels(view))
        }
    }

    @Test fun active_mode_release_at_the_edge_returns_to_the_inward_peek() =
        withDock(mode = PresenceMode.ACTIVE) { host, view, clock ->
            host.onInteractionStart()
            host.onDrag(30, 300)
            assertFrame(reference("", standing = true), pixels(view))
            host.onDragEnd(30, 300)
            clock.advanceBy(240)
            assertEquals(-24, host.currentPlacement!!.x)
            assertFrame(reference("pet_dock_left_open"), pixels(view))
        }

    @Test fun capture_pause_and_detach_do_not_allow_late_blink_frames() = withDock { host, view, _ ->
        val lease = host.acquire()
        val hidden = pixels(view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9000))
        assertFrame(hidden, pixels(view))
        lease.close()
        assertFrame(reference("pet_dock_right_open"), pixels(view))
        host.prepareShutdown()
        host.detach()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9000))
        assertTrue(pixels(view).all { it == 0 })
    }

    @Test fun dragging_during_closed_eyes_cancels_late_blink_and_mode_change_restores_full_body() = withDock { host, view, _ ->
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8000))
        assertFrame(reference("pet_dock_right_closed"), pixels(view))
        host.onInteractionStart()
        host.onDrag(150, 300)
        val body = reference("", standing = true)
        assertFrame(body, pixels(view))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9000))
        assertFrame(body, pixels(view))
        host.onDragCancel()
        host.setMode(PresenceMode.ACTIVE)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9000))
        assertFrame(body, pixels(view))
    }

    @Test fun opened_panel_prevents_eight_second_collapse_until_explicit_close() = withDock { host, view, clock ->
        host.setPresence(true, true)
        clock.advanceBy(240)
        host.panel.open()
        clock.advanceBy(20000)
        assertFrame(reference("", standing = true), pixels(view))
        host.panel.reset()
        clock.advanceBy(8240)
        assertFrame(reference("pet_dock_right_open"), pixels(view))
    }

    @Test fun approved_analysis_and_interaction_actions_are_visible_even_while_docked() = withDock { host, view, clock ->
        host.play(PetAnimation.THINKING)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
        val thinking = reference("pet_action_think_02", standing = true)
        assertFrame(thinking, pixels(view))
        host.onBoundsChanged()
        assertFrame(thinking, pixels(view))
        host.setPresence(true, true)
        clock.advanceBy(80)
        assertFrame(thinking, pixels(view)) // Expansion must not replay frame 1 of the cached action.
        host.play(PetAnimation.IDLE)
        clock.advanceBy(8400)
        assertFrame(reference("pet_dock_right_open"), pixels(view))
    }

    @Test fun shutdown_freezes_full_body_action_before_waiting_for_window_detach() = withDock(mode = PresenceMode.ACTIVE) { host, view, _ ->
        host.play(PetAnimation.THINKING)
        host.prepareShutdown()
        val stopped = pixels(view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertFrame(stopped, pixels(view))
        host.play(PetAnimation.HAPPY) // Late runtime delivery also cannot revive this surface.
        assertFrame(stopped, pixels(view))
    }

    @Test fun shutdown_docked_idle_ignores_late_actions_without_changing_the_held_pose() = withDock { host, view, _ ->
        host.prepareShutdown()
        val stopped = pixels(view)
        host.play(PetAnimation.HAPPY)
        assertFrame(stopped, pixels(view))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9000))
        assertFrame(stopped, pixels(view))
    }
}
