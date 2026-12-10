package com.jev.probe.pet.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.view.inspector.WindowInspector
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PetAmbientRenderingTest {
    @Suppress("DEPRECATION")
    @Test fun decodingFailureFromASupersededFrameCannotStopTheNewAnalysisFrames() {
        val app = RuntimeEnvironment.getApplication()
        var secondFrameLoads = 0
        var selectNewAction: (() -> Unit)? = null
        val resources = object : Resources(app.assets, app.resources.displayMetrics, app.resources.configuration) {
            override fun getDrawable(id: Int, theme: Theme?): Drawable {
                if (id == R.drawable.pet_ambient_walk_left_02 && ++secondFrameLoads > 1) {
                    requireNotNull(selectNewAction).invoke()
                    throw IllegalStateException("Old frame decoder returned after analysis preempted it")
                }
                return super.getDrawable(id, theme)
            }
        }
        val context = object : ContextWrapper(app) { override fun getResources(): Resources = resources }
        withWindow(context) { host, view, clock, failures ->
            selectNewAction = { host.play(PetAnimation.THINKING) }
            host.startAmbientWalk(PetWalkRoute(PixelOffset(296, 700), 2000, AmbientPose.WALK_LEFT)) {}
            clock.advanceBy(400)
            assertEquals(1, secondFrameLoads)
            val stopped = host.currentPlacement
            val result = runCatching { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150)) }
            assertTrue("Old frame failure must not escape or stop new analysis", result.isSuccess)
            assertEquals(2, secondFrameLoads)
            assertTrue(failures.isEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            assertArrayEquals(reference("pet_action_think_02"), pixels(view))
            clock.advanceBy(5000)
            assertEquals(stopped, host.currentPlacement)
            host.play(PetAnimation.IDLE)
            assertTrue(host.canRunAmbient)
        }
    }
    @Suppress("DEPRECATION")
    @Test fun secondFrameLoadFailureAfterSuccessfulPreflightStopsTheRealWindowAndActivity() {
        val app = RuntimeEnvironment.getApplication()
        var secondFrameLoads = 0
        val resources = object : Resources(app.assets, app.resources.displayMetrics, app.resources.configuration) {
            override fun getDrawable(id: Int, theme: Theme?): Drawable {
                if (id == R.drawable.pet_ambient_walk_left_02 && ++secondFrameLoads > 1)
                    throw IllegalStateException("Second frame decoder failed after preflight")
                return super.getDrawable(id, theme)
            }
        }
        val context = object : ContextWrapper(app) {
            override fun getResources(): Resources = resources
        }
        withWindow(context) { host, view, clock, failures ->
            var samples = 0
            val coordinator = PetActivityCoordinator(host, clock, { clock.nowMs }, {
                if (samples++ == 0) 0f else 0.9f })
            try {
                coordinator.update(PetActivityContext(PetScene.HOME, PetInputState.CLEAR,
                    PresenceMode.ACTIVE, false, false, true, true))
                clock.advanceBy(20_400)
                assertEquals(1, secondFrameLoads) // All four frames validated before starting movement.
                assertEquals(AmbientPose.WALK_LEFT, view.ambientPose)
                val stopped = host.currentPlacement
                val stalePosition = clock.lastTask
                val result = runCatching {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                }
                assertTrue("Recoverable frame failure escaped the image Handler: ${result.exceptionOrNull()}", result.isSuccess)
                assertEquals(2, secondFrameLoads)
                assertEquals(listOf("resource_render_failed"), failures)
                assertFalse(host.canRunAmbient)
                assertNull(view.ambientPose)
                assertTrue(stalePosition.cancelled)
                assertEquals(0, clock.pendingCount)
                stalePosition.deliverEvenIfCancelled()
                clock.advanceBy(100_000)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10_000))
                assertEquals(stopped, host.currentPlacement)
                assertEquals(2, secondFrameLoads)
            } finally { coordinator.close() }
        }
    }
    private fun view() = PetSpriteView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, 64, 64); show(PetAnimation.IDLE)
    }
    private fun pixels(view: PetSpriteView): IntArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return IntArray(4096).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64); bitmap.recycle() }
    }
    private fun reference(name: String, scaleY: Float = 1f): IntArray {
        val context = RuntimeEnvironment.getApplication()
        val id = context.resources.getIdentifier(name, "drawable", context.packageName)
        assertTrue("Missing runtime frame $name", id != 0)
        val drawable = requireNotNull(context.getDrawable(id))
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(1f, scaleY, 32f, 64f)
        canvas.translate(-2.7796607f, -1.0847473f)
        canvas.scale(64f / 472f, 64f / 472f)
        drawable.setBounds(0, 0, 512, 512); drawable.draw(canvas)
        return IntArray(4096).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64); bitmap.recycle() }
    }

    private fun withWindow(context: Context = RuntimeEnvironment.getApplication(),
        test: (PetOverlayHost, PetSpriteView, TimedOverlayScheduler, MutableList<String>) -> Unit) {
        ShadowSettings.setCanDrawOverlays(true)
        val before = WindowInspector.getGlobalWindowViews().toSet()
        val surface = AndroidPetWindowSurface(context, 64, 6)
        val clock = TimedOverlayScheduler()
        val failures = mutableListOf<String>()
        val host = PetOverlayHost(surface, ReplyPanelController(FakeContentWindowSurface(), clock),
            OverlayBoundsResolver(8, 40, 1f), AvailableBoundsProvider { AvailableBounds(0, 24, 400, 800) },
            object : PetPositionStore {
                override fun load() = PetAnchor(360, 764)
                override fun save(anchor: PetAnchor) = Unit
            }, 64, clock, { clock.nowMs }, { failures += it })
        host.attach(PresenceMode.ACTIVE)
        val v = WindowInspector.getGlobalWindowViews().single {
            it !in before && it is PetSpriteView } as PetSpriteView
        v.layout(0, 0, 64, 64)
        try { test(host, v, clock, failures) } finally { host.detach() }
    }

    @Test fun actualWindowFramesFollowTheHostsTurnMovementAndStop() = withWindow { host, v, clock, _ ->
        assertTrue(host.startAmbientWalk(PetWalkRoute(PixelOffset(296, 700), 2000, AmbientPose.WALK_LEFT)) {})
        clock.advanceBy(240)
        assertArrayEquals(reference("pet_ambient_walk_left_01"), pixels(v))
        val first = host.currentPlacement!!.x
        clock.advanceBy(160)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
        assertTrue(host.currentPlacement!!.x < first)
        assertArrayEquals(reference("pet_ambient_walk_left_02"), pixels(v))
        clock.advanceBy(1840)
        assertEquals(296, host.currentPlacement!!.x)
        assertArrayEquals(reference("pet_ambient_stand_left"), pixels(v))
        host.play(PetAnimation.THINKING)
        host.presentAmbient(AmbientPose.TAIL)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
        assertArrayEquals(reference("pet_action_think_02"), pixels(v))
    }

    @Suppress("DEPRECATION") // Isolated Resources boundary injects a missing compiled drawable.
    private fun missingFrameContext(missing: Int): Context {
        val app = RuntimeEnvironment.getApplication()
        val resources = object : Resources(app.assets, app.resources.displayMetrics, app.resources.configuration) {
            override fun getDrawable(id: Int, theme: Theme?): Drawable {
                if (id == missing) throw NotFoundException("Deliberately missing a later real frame")
                return super.getDrawable(id, theme)
            }
        }
        return object : ContextWrapper(app) {
            override fun getResources(): Resources = resources
        }
    }

    @Test fun missingLaterWalkingFrameStopsBeforePositionCanMove() {
        withWindow(missingFrameContext(R.drawable.pet_ambient_walk_left_02)) { host, v, clock, failures ->
            val start = host.currentPlacement
            host.startAmbientWalk(PetWalkRoute(PixelOffset(296, 700), 2000, AmbientPose.WALK_LEFT)) {}
            clock.advanceBy(240)
            assertNull(v.ambientPose)
            assertEquals(listOf("window_update_failed"), failures)
            clock.advanceBy(3000)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3000))
            assertEquals(start, host.currentPlacement)
            assertEquals(0, clock.pendingCount)
            assertFalse(reference("pet_ambient_walk_left_01").contentEquals(pixels(v)))
        }
    }

    @Test fun missingIdleFrameCancelsTheCoordinatorRoundWithoutThrowingFromItsTimer() =
        withWindow(missingFrameContext(R.drawable.pet_ambient_idle_closed)) { host, v, clock, _ ->
            val coordinator = PetActivityCoordinator(host, clock, { clock.nowMs }, { 0f })
            try {
                coordinator.update(PetActivityContext(PetScene.HOME, PetInputState.CLEAR,
                    PresenceMode.ACTIVE, false, false, true, true))
                clock.advanceBy(22_240)
                val stopped = host.currentPlacement
                val result = runCatching { clock.advanceBy(20_000) }
                assertTrue("Missing idle resource must stop the round safely: ${result.exceptionOrNull()}", result.isSuccess)
                assertNull(v.ambientPose)
                assertEquals(0, clock.pendingCount)
                clock.advanceBy(100_000)
                assertEquals(stopped, host.currentPlacement)
            } finally { coordinator.close() }
        }

    @Test fun breathingUsesOnlyASmallVerticalTransformAroundTheFixedFoot() {
        val v = view()
        try {
            v.presentAmbient(AmbientPose.STAND)
            val still = pixels(v)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2000))
            val inhale = pixels(v)
            assertFalse("A natural standing pose should breathe", still.contentEquals(inhale))
            // Last 32ms breath tick at 1984ms, analytically 1.0119981, below 1.015.
            assertArrayEquals(reference("pet_emotion_idle", 1.0119981f), inhale)
            assertEquals(63, inhale.indices.filter { inhale[it] ushr 24 > 0 }.maxOf { it / 64 })
            v.pauseAnimations(true)
            val held = pixels(v)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
            assertArrayEquals(held, pixels(v))
            v.show(PetAnimation.THINKING)
            v.pauseAnimations(false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            assertArrayEquals(reference("pet_action_think_02"), pixels(v))
        } finally { v.detach() }
    }

    @Test fun hiddenRealWindowHasNoLateAmbientFramesAndNeverResumesTheOldWalk() = withWindow { host, v, clock, _ ->
        host.startAmbientWalk(PetWalkRoute(PixelOffset(296, 700), 2000, AmbientPose.WALK_LEFT)) {}
        clock.advanceBy(240)
        val lease = host.acquire()
        val hidden = pixels(v)
        clock.advanceBy(5000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
        assertArrayEquals(hidden, pixels(v))
        assertNull(v.ambientPose)
        lease.close()
        assertArrayEquals(reference("pet_emotion_idle"), pixels(v))
        assertEquals(328, host.currentPlacement!!.x)
    }

    // Ignoring ambient requests or substituting stand frames cannot satisfy the native raster.
    @Test fun walkingUsesFourRealFramesAndRepeatedPoseDoesNotRestart() {
        for (side in listOf("left", "right")) {
            val v = view()
            try {
                val pose = if (side == "left") AmbientPose.WALK_LEFT else AmbientPose.WALK_RIGHT
                v.presentAmbient(pose)
                assertArrayEquals(reference("pet_ambient_walk_${side}_01"), pixels(v))
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(140))
                v.presentAmbient(pose)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                assertArrayEquals(reference("pet_ambient_walk_${side}_02"), pixels(v))
                for (index in 3..4) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                    assertArrayEquals(reference("pet_ambient_walk_${side}_0$index"), pixels(v))
                }
                v.presentAmbient(AmbientPose.STAND)
                assertArrayEquals(reference("pet_ambient_stand_$side"), pixels(v))
            } finally { v.detach() }
        }
    }

    @Test fun blinkAndTailAreRealFiniteFramesAndTurnTakes240ms() {
        val v = view()
        try {
            v.presentAmbient(AmbientPose.TURN_LEFT)
            assertArrayEquals(reference("pet_emotion_idle"), pixels(v))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
            assertArrayEquals(reference("pet_ambient_stand_left"), pixels(v))
            v.presentAmbient(AmbientPose.BLINK)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
            assertArrayEquals(reference("pet_ambient_idle_closed"), pixels(v))
            v.presentAmbient(AmbientPose.TAIL)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
            assertArrayEquals(reference("pet_ambient_idle_tail"), pixels(v))
        } finally { v.detach() }
    }

    @Test fun priorityPauseAndDetachCancelAmbientCallbacks() {
        val v = view()
        v.presentAmbient(AmbientPose.WALK_LEFT)
        v.show(PetAnimation.THINKING)
        v.presentAmbient(AmbientPose.WALK_RIGHT)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
        assertArrayEquals(reference("pet_action_think_02"), pixels(v))
        v.pauseAnimations(true)
        val held = pixels(v)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10000))
        assertArrayEquals(held, pixels(v))
        v.detach()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10000))
        assertTrue(pixels(v).all { it == 0 })
        v.presentAmbient(AmbientPose.WALK_LEFT)
        assertTrue(pixels(v).all { it == 0 })
    }
}
