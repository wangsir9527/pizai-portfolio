package com.jev.probe.pet.overlay

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import com.jev.probe.pet.core.BubbleStyle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidContentBoundsTest {
    @Test fun open_panel_remeasures_on_smaller_bounds_and_keeps_scroll_and_close_reachable() {
        ShadowSettings.setCanDrawOverlays(true)
        var area = AvailableBounds(0, 24, 400, 900)
        val content = AndroidContentWindowSurface(RuntimeEnvironment.getApplication(),
            AvailableBoundsProvider { area }, OverlayBoundsResolver(8, 40, 1f), { null }, { 0.92f })
        var closes = 0
        content.onClose = { closes++ }
        content.show(ContentWindowMode.INTERACTIVE_PANEL,
            ContentWindowModel.Panel(ReplyPanelUiModel(candidates = List(3) { "测试候选".repeat(20) })), true)
        try {
            val root = WindowInspector.getGlobalWindowViews().single() as ViewGroup
            val scroll = root.getChildAt(0) as ScrollView
            area = AvailableBounds(10, 20, 190, 260)
            content.reposition()
            val p = root.layoutParams as WindowManager.LayoutParams
            assertTrue(p.width <= area.width - 16)
            assertTrue(p.height <= (area.height * 0.4f).toInt())
            assertTrue(p.x >= area.left && p.x + p.width <= area.right)
            assertTrue(p.y >= area.top && p.y + p.height <= area.bottom)
            root.measure(View.MeasureSpec.makeMeasureSpec(p.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(p.height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, p.width, p.height)
            assertSame(scroll, root.getChildAt(0))
            assertTrue("Candidates remain scrollable inside the reduced window", scroll.canScrollVertically(1))
            val close = requireNotNull(findClose(root))
            val location = IntArray(2)
            close.getLocationInWindow(location)
            assertTrue(location[0] >= 0 && location[0] + close.width <= p.width)
            assertTrue(location[1] >= 0 && location[1] + close.height <= p.height)
            close.performClick()
            assertEquals(1, closes)
            val reducedWidth = p.width
            area = AvailableBounds(0, 24, 400, 900)
            content.reposition()
            assertTrue((root.layoutParams as WindowManager.LayoutParams).width > reducedWidth)
        } finally { content.remove() }
    }

    @Test fun bubble_art_rebuilds_to_the_new_safe_width() {
        ShadowSettings.setCanDrawOverlays(true)
        var area = AvailableBounds(0, 24, 400, 900)
        val content = AndroidContentWindowSurface(RuntimeEnvironment.getApplication(),
            AvailableBoundsProvider { area }, OverlayBoundsResolver(8, 40, 1f), { null }, { 0.92f })
        content.show(ContentWindowMode.NON_TOUCHABLE_BUBBLE,
            ContentWindowModel.Bubble("测试气泡", BubbleStyle.NORMAL), true)
        try {
            val root = WindowInspector.getGlobalWindowViews().single() as ViewGroup
            area = AvailableBounds(10, 20, 190, 260)
            content.reposition()
            val p = root.layoutParams as WindowManager.LayoutParams
            assertTrue(p.width <= 164)
            assertTrue(p.height <= 82)
            val art = root.getChildAt(0) as ViewGroup
            assertEquals(p.width, art.getChildAt(0).layoutParams.width)
        } finally { content.remove() }
    }

    private fun findClose(view: View): View? {
        if (view.contentDescription == "关闭皮崽分析") return view
        if (view is ViewGroup) for (i in 0 until view.childCount)
            findClose(view.getChildAt(i))?.let { return it }
        return null
    }
}
