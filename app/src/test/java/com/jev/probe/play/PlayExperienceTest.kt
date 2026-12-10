package com.jev.probe.play

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.widget.Button
import android.widget.TextView
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayExperienceTest {
    @Test
    fun threeTouchZonesPlayDifferentReactions() {
        val controller = Robolectric.buildActivity(PlayActivity::class.java).setup()
        try {
            val activity = controller.get()
            val scene = views(activity).filterIsInstance<PetScene>().single()
            scene.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
            )
            scene.layout(0, 0, 400, 480)

            touch(scene, MotionEvent.ACTION_DOWN, 199f, 180f)
            touch(scene, MotionEvent.ACTION_MOVE, 247f, 180f)
            touch(scene, MotionEvent.ACTION_UP, 247f, 180f)
            assertTrue(texts(activity).contains("嗯？"))

            touch(scene, MotionEvent.ACTION_DOWN, 200f, 320f)
            touch(scene, MotionEvent.ACTION_UP, 200f, 320f)
            assertTrue(texts(activity).contains("呜哇！"))

            touch(scene, MotionEvent.ACTION_DOWN, 316f, 432f)
            touch(scene, MotionEvent.ACTION_MOVE, 240f, 310f)
            touch(scene, MotionEvent.ACTION_UP, 240f, 310f)
            assertTrue(texts(activity).contains("（瞄一眼）"))
            assertTrue(views(activity).filterIsInstance<Button>().any { it.text == "帮我回一句" })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun sleepTimerReleasesScreenAndRestoresBrightnessOnBackground() {
        val controller = Robolectric.buildActivity(SleepActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = .31f }
            button(activity, "开始 · 3 分钟").performClick()
            assertTrue(activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
            assertEquals(.18f, activity.window.attributes.screenBrightness, .001f)
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            assertTrue(texts(activity).any { it.startsWith("2:59") })
            controller.pause()
            assertFalse(activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
            assertEquals(.31f, activity.window.attributes.screenBrightness, .001f)
        } finally {
            controller.stop().destroy()
        }
    }

    @Test
    fun sleepTimerEndsAndLetsDisplaySleep() {
        val controller = Robolectric.buildActivity(SleepActivity::class.java).setup()
        try {
            val activity = controller.get()
            button(activity, "开始 · 3 分钟").performClick()
            shadowOf(Looper.getMainLooper()).idleFor(180, TimeUnit.SECONDS)
            assertTrue(texts(activity).contains("皮崽睡着啦。晚安。"))
            assertFalse(activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun touch(scene: View, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(1, 120, action, x, y, 0)
        try {
            scene.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun button(activity: Activity, title: String) =
        views(activity).filterIsInstance<Button>().single { it.text == title }

    private fun texts(activity: Activity) = views(activity).filterIsInstance<TextView>().map { it.text.toString() }

    private fun views(activity: Activity): Sequence<View> {
        fun descend(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descend(view.getChildAt(i)))
        }
        return descend(activity.window.decorView)
    }
}
