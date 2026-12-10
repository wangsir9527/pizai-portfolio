package com.jev.probe.play

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.TextView
import com.jev.probe.MainActivity
import com.jev.probe.SettingsActivity
import com.jev.probe.settings.AppSettings
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayIntegrationTest {
    @Test fun playHasRouteToExistingPermissionsAndSettings() {
        val controller = Robolectric.buildActivity(PlayActivity::class.java).setup()
        try {
            val activity = controller.get()
            views(activity).filterIsInstance<Button>().single { it.text == "设置" }.performClick()
            assertEquals(MainActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun replySettingsUsesExistingModelSettingsInsteadOfAnotherKeyStore() {
        val controller = Robolectric.buildActivity(ReplyActivity::class.java).setup()
        try {
            val activity = controller.get()
            views(activity).filterIsInstance<Button>().single { it.text == "回复设置" }.performClick()
            assertEquals(SettingsActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun soundControlPersistsInExistingSettingsWithoutChangingOtherOptions() {
        val controller = Robolectric.buildActivity(PlayActivity::class.java).setup()
        try {
            val activity = controller.get()
            val settings = AppSettings(activity)
            val before = settings.currentDraft()
            val toggle = views(activity).filterIsInstance<CompoundButton>().single { it.text == "音效" }
            toggle.isChecked = true
            val after = settings.currentDraft()
            assertTrue(after.petSound.interaction)
            assertFalse(after.petSound.muted)
            assertTrue(after.petSound.volumePercent > 0)
            assertEquals(before, after.copy(petSound = before.petSound))
            toggle.isChecked = false
            assertFalse(settings.petSound.interaction)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sleepHasVisibleBreathingLightAndChangesGuideAtExhale() {
        val controller = Robolectric.buildActivity(SleepActivity::class.java).setup()
        try {
            val activity = controller.get()
            val scene = views(activity).single { it.javaClass.simpleName == "SleepScene" }
            scene.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            scene.layout(0, 0, 400, 480)
            views(activity).filterIsInstance<Button>().single { it.text == "开始 · 3 分钟" }.performClick()
            fun frame(): Bitmap = Bitmap.createBitmap(400, 480, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.drawColor(Color.rgb(23, 30, 39))
                scene.draw(canvas)
            }
            val dim = frame()
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
            val bright = frame()
            var visiblePixels = 0
            // Above the cat: changes must come from the light, not sprite motion.
            for (y in 60 until 120) for (x in 40 until 360) {
                val a = dim.getPixel(x, y)
                val b = bright.getPixel(x, y)
                if ((Color.red(b) + Color.green(b) + Color.blue(b) -
                            Color.red(a) - Color.green(a) - Color.blue(a)) / 3 > 35) visiblePixels++
            }
            assertTrue("breathing glow must visibly change outside the cat, changed=$visiblePixels", visiblePixels > 300)
            assertTrue(views(activity).filterIsInstance<TextView>().any { it.text.toString().contains("呼气") })
            dim.recycle()
            bright.recycle()
        } finally { controller.pause().stop().destroy() }
    }

    private fun views(activity: Activity): Sequence<View> {
        fun descend(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descend(view.getChildAt(i)))
        }
        return descend(activity.window.decorView)
    }
}
