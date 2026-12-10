package com.jev.probe.pet.overlay

import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.EditText
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ActivityScenario
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jev.probe.SettingsActivity
import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.pet.core.PresenceMode
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Requires a real Android device and the target app's special overlay permission. */
@RunWith(AndroidJUnit4::class)
class RealOverlayWindowInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test fun cross_uid_bubble_passes_touch_to_button_and_removed_panel_stops_intercepting() {
        assumeTrue("Android 12+ untrusted-overlay behavior required", android.os.Build.VERSION.SDK_INT >= 31)
        assumeTrue("Grant display-over-other-apps to run this device test", Settings.canDrawOverlays(app))
        val foreignPackage = instrumentation.context.packageName
        assertNotEquals("Test APK must be a separate package", app.packageName, foreignPackage)
        val nonce = UUID.randomUUID().toString()
        val events = LinkedBlockingQueue<Pair<String, Intent>>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getStringExtra("nonce") == nonce)
                    events.offer(intent.getStringExtra("kind").orEmpty() to intent)
            }
        }
        val filter = IntentFilter(CrossUidTouchTargetActivity.EVENT_ACTION)
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            val component = "$foreignPackage/${CrossUidTouchTargetActivity::class.java.name}"
            instrumentation.uiAutomation.executeShellCommand(
                "am start -W -n $component --es nonce $nonce --es target ${app.packageName}").close()
            val ready = events.poll(10, TimeUnit.SECONDS)
            assertNotNull("Foreign touch target did not start", ready)
            assertEquals("ready", ready!!.first)
            assertNotEquals("Touch target must have another Linux UID", Process.myUid(),
                ready.second.getIntExtra("uid", Process.myUid()))
            val under = Rect(ready.second.getIntExtra("left", 0), ready.second.getIntExtra("top", 0),
                ready.second.getIntExtra("right", 0), ready.second.getIntExtra("bottom", 0))
            val fixture = fixture()
            try {
                onMain {
                    fixture.host.attach(PresenceMode.ACTIVE)
                    fixture.panel.showPetBubble("test", BubbleStyle.NORMAL)
                }
                instrumentation.waitForIdleSync()
                val bubble = onMainValue { fixture.content.windowBoundsOnScreen() }
                assertNotNull(bubble)
                assertTrue("Bubble must cover the foreign button", under.contains(bubble!!.centerX(), bubble.centerY()))
                tap(bubble.centerX(), bubble.centerY())
                assertEquals("click", events.poll(5, TimeUnit.SECONDS)?.first)

                onMain { fixture.panel.open() }
                instrumentation.waitForIdleSync()
                val panelBounds = onMainValue { fixture.content.windowBoundsOnScreen() }
                assertNotNull(panelBounds)
                assertTrue(onMainValue { fixture.pet.isAttached && fixture.content.isAttached })
                val petBounds = onMainValue { fixture.host.currentPlacement!!.let {
                    Rect(it.x, it.y, it.x + it.width, it.y + it.height) } }
                val panelPoint = panelOnlyPoint(panelBounds!!, petBounds, under)
                assumeTrue("No panel-only button region with 8dp safety inset on this display", panelPoint != null)
                tap(panelPoint!!.x, panelPoint.y)
                assertNull("Interactive panel must block the foreign button", events.poll(500, TimeUnit.MILLISECONDS))
                onMain { fixture.panel.close() }
                assertFalse(onMainValue { fixture.content.isAttached })
                tap(panelPoint.x, panelPoint.y)
                assertEquals("click", events.poll(5, TimeUnit.SECONDS)?.first)
            } finally { onMain { fixture.close() } }
        } finally {
            app.sendBroadcast(Intent(CrossUidTouchTargetActivity.CLOSE_ACTION)
                .setPackage(foreignPackage).putExtra("nonce", nonce))
            app.unregisterReceiver(receiver)
        }
    }

    @Test fun panel_only_hit_point_exists_on_a_narrow_phone_even_when_windows_overlap() {
        val panel = Rect(8, 300, 324, 620)
        val pet = Rect(284, 450, 348, 514)
        val button = Rect(0, 24, 360, 740)
        assertTrue(Rect.intersects(panel, pet))
        val point = panelOnlyPoint(panel, pet, button)
        assertNotNull(point)
        assertTrue(panel.contains(point!!.x, point.y))
        assertFalse(pet.contains(point.x, point.y))
        assertTrue(button.contains(point.x, point.y))
        assertNull(panelOnlyPoint(Rect(10, 10, 50, 50), Rect(0, 0, 100, 100),
            Rect(0, 0, 100, 100)))
    }

    @Test fun real_window_refuses_new_add_after_overlay_appop_is_revoked() {
        assumeTrue(Settings.canDrawOverlays(app))
        val appOps = app.getSystemService(AppOpsManager::class.java)
        val original = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
            Process.myUid(), app.packageName)
        try {
            setOverlayAppOp("ignore")
            assumeTrue("App-op revocation unsupported on this device", !Settings.canDrawOverlays(app))
            val fixture = fixture()
            val failed = runCatching { onMain { fixture.host.attach(PresenceMode.ACTIVE) } }.isFailure
            assertTrue(failed)
            assertFalse(onMainValue { fixture.pet.isAttached })
        } finally {
            setOverlayAppOp(when (original) {
                AppOpsManager.MODE_ALLOWED -> "allow"
                AppOpsManager.MODE_IGNORED -> "ignore"
                AppOpsManager.MODE_ERRORED -> "deny"
                else -> "default"
            })
        }
    }

    @Test fun real_surfaces_reclamp_after_rotation_and_ime_visible_area_change() {
        assumeTrue(Settings.canDrawOverlays(app))
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            val fixture = fixture()
            try {
                onMain { fixture.host.attach(PresenceMode.ACTIVE); fixture.panel.open() }
                val before = fixture.bounds.current()
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                instrumentation.waitForIdleSync()
                val rotated = fixture.bounds.current()
                assumeTrue("Rotation not provided by this device", rotated.width != before.width)
                // Mirrors ChatCaptureService.onConfigurationChanged -> watcher's signal seam.
                onMain { fixture.watcher.signal() }
                val rotatedPlacement = onMainValue { fixture.host.currentPlacement!! }
                assertTrue(rotatedPlacement.anchor.x in rotated.left..rotated.right)
                assertTrue(rotatedPlacement.anchor.y in rotated.top..rotated.bottom)
                scenario.onActivity { activity ->
                    val input = EditText(activity)
                    activity.findViewById<ViewGroup>(android.R.id.content).addView(input)
                    input.requestFocus()
                    (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                }
                instrumentation.waitForIdleSync()
                val withIme = fixture.bounds.current()
                assumeTrue("IME available-bottom change not reported on this device", withIme.bottom < rotated.bottom)
                // IME should arrive through the pet View's global-layout/insets listener.
                assertTrue(onMainValue { fixture.host.currentPlacement!!.anchor.y } <= withIme.bottom)
                assertTrue(onMainValue { fixture.content.isAttached })
            } finally { onMain { fixture.close() } }
        }
    }

    private data class Fixture(val pet: AndroidPetWindowSurface, val content: AndroidContentWindowSurface,
        val host: PetOverlayHost, val panel: ReplyPanelController, val bounds: AvailableBoundsProvider,
        val watcher: OverlayBoundsWatcher) {
        fun close() { watcher.close(); pet.onAvailableBoundsChanged = null; host.detach() }
    }

    private fun fixture(): Fixture {
        val density = app.resources.displayMetrics.density
        val size = (64 * density).toInt()
        val pet = AndroidPetWindowSurface(app, size, (6 * density).toInt())
        val bounds = AndroidAvailableBoundsProvider(app, pet::visibleFrameBottomPx)
        val resolver = OverlayBoundsResolver((8 * density).toInt(), (40 * density).toInt(),
            SpriteEnvelope.footYRatio, (48 * density).toInt())
        lateinit var host: PetOverlayHost
        val content = AndroidContentWindowSurface(app, bounds, resolver,
            { host.currentPlacement }, { 0.92f })
        val handler = Handler(Looper.getMainLooper())
        val frameScheduler = FrameScheduler { delay, block ->
            val runnable = Runnable(block)
            handler.postDelayed(runnable, delay)
            ScheduledFrame { handler.removeCallbacks(runnable) }
        }
        val panel = ReplyPanelController(content, frameScheduler, bubbleDurationMs = 60_000)
        val area = bounds.current()
        host = PetOverlayHost(pet, panel, resolver, bounds, object : PetPositionStore {
            override fun load() = PetAnchor(area.left + area.width * 3 / 4, area.bottom - size)
            override fun save(anchor: PetAnchor) = Unit
        }, size, frameScheduler, SystemClock::uptimeMillis, { error(it) })
        panel.onInteractionChanged = host::onPanelInteractionChanged
        val watcher = OverlayBoundsWatcher(bounds, host::onBoundsChanged)
        watcher.prime()
        pet.onAvailableBoundsChanged = watcher::signal
        return Fixture(pet, content, host, panel, bounds, watcher)
    }

    /** Select a stable center in panel∩button minus the pet window; overlap itself is allowed. */
    private fun panelOnlyPoint(panel: Rect, pet: Rect, button: Rect): Point? {
        val region = Rect(panel)
        if (!region.intersect(button)) return null
        val candidates = listOf(
            Rect(region.left, region.top, minOf(region.right, pet.left), region.bottom),
            Rect(maxOf(region.left, pet.right), region.top, region.right, region.bottom),
            Rect(region.left, region.top, region.right, minOf(region.bottom, pet.top)),
            Rect(region.left, maxOf(region.top, pet.bottom), region.right, region.bottom)
        )
        val inset = (8 * app.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        return candidates.filter { it.width() > inset * 2 && it.height() > inset * 2 }
            .maxByOrNull { it.width().toLong() * it.height() }
            ?.let { Point(it.centerX(), it.centerY()) }
    }

    private fun tap(x: Int, y: Int) {
        val down = android.os.SystemClock.uptimeMillis()
        fun event(action: Int, time: Long) = MotionEvent.obtain(down, time, action,
            x.toFloat(), y.toFloat(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val automation = instrumentation.uiAutomation
        assumeTrue(automation.injectInputEvent(event(MotionEvent.ACTION_DOWN, down), true))
        assumeTrue(automation.injectInputEvent(event(MotionEvent.ACTION_UP, down + 80), true))
    }

    private fun setOverlayAppOp(mode: String) {
        instrumentation.uiAutomation.executeShellCommand(
            "appops set ${app.packageName} SYSTEM_ALERT_WINDOW $mode").close()
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun <T> onMainValue(block: () -> T): T {
        var value: T? = null
        onMain { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }
}
