package com.jev.probe.pet.probe

import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.accessibility.AccessibilityEvent
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.view.ViewGroup
import com.jev.probe.R
import com.jev.probe.probe.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidProbeWindowScanTest {
    private lateinit var service: WindowService
    private lateinit var operations: AndroidProbeCaptureOperations

    @Before fun setup() {
        service = Robolectric.buildService(WindowService::class.java).get()
        operations = AndroidProbeCaptureOperations(service, ProbeReportWriter(service.filesDir))
    }

    @After fun teardown() { operations.close(); service.onDestroy() }

    @Test fun empty_active_root_does_not_hide_test_messages_in_another_accessible_window() {
        val empty = node("com.tencent.mm")
        val messages = node("com.tencent.mm")
        listOf("探针甲一号", "探针乙二号", "探针丙三号").forEach {
            shadowOf(messages).addChild(node("com.tencent.mm", it))
        }
        service.currentRoot = empty
        service.availableWindows = listOf(window(7, empty, active = true), window(8, messages))

        val scan = operations.observeWindows()
        assertNotNull("The active root must be included in the comparison", scan.activeRoot)
        assertEquals(0, scan.activeRoot!!.metrics!!.textNodeCount)
        assertEquals(2, scan.listedWindowCount)
        assertEquals(3, scan.windows[1].metrics!!.expectedNodeMatches)
        assertEquals(4, scan.windows[1].metrics!!.nodeCount)
    }

    @Test fun other_application_content_is_excluded_even_if_it_contains_test_words() {
        val target = node("com.tencent.mm")
        service.currentRoot = target
        service.availableWindows = listOf(window(7, target),
            window(9, node("com.other.private", "探针甲一号")))
        val scan = operations.observeWindows()
        assertEquals("Both accessible window records must be retained", 2, scan.windows.size)
        val other = scan.windows[1]
        assertFalse(other.targetPackageMatched)
        assertNull(other.metrics)
        assertEquals(ProbeWindowFailure.TARGET_MISMATCH, other.failureReason)
    }

    @Test fun missing_window_root_is_distinct_from_an_accessible_empty_root() {
        val target = node("com.tencent.mm")
        service.currentRoot = target
        service.availableWindows = listOf(window(7, target), window(8, null))
        val scan = operations.observeWindows()
        assertEquals("An unavailable root still needs a window record", 2, scan.windows.size)
        assertTrue(scan.windows[0].rootPresent)
        assertEquals(1, scan.windows[0].metrics!!.nodeCount)
        assertFalse(scan.windows[1].rootPresent)
        assertNull(scan.windows[1].metrics)
        assertEquals(ProbeWindowFailure.NO_ROOT, scan.windows[1].failureReason)
    }

    @Test fun foreground_mismatch_skips_window_enumeration_and_all_content_reads() {
        service.currentRoot = node("com.other.private", "Private foreground text")
        service.failEnumeration = true
        val scan = operations.observeWindows()
        assertNotNull("Foreground mismatch needs an explicit record", scan.activeRoot)
        assertEquals(ProbeWindowFailure.TARGET_MISMATCH, scan.activeRoot!!.failureReason)
        assertNull(scan.activeRoot!!.metrics)
        assertNull(scan.listedWindowCount)
        assertFalse(scan.enumerationFailed)
        assertTrue(scan.windows.isEmpty())
    }

    @Test fun enumeration_exception_is_redacted_and_preserves_active_root_metrics() {
        service.currentRoot = node("com.tencent.mm")
        service.failEnumeration = true
        val scan = operations.observeWindows()
        assertTrue(scan.enumerationFailed)
        assertEquals(1, scan.activeRoot!!.metrics!!.nodeCount)
        assertNull(scan.listedWindowCount)
    }

    @Test fun embedded_foreign_or_unattributed_nodes_cannot_contribute_test_message_matches() {
        val target = node("com.tencent.mm")
        shadowOf(target).addChild(node("com.other.private", "探针甲一号"))
        shadowOf(target).addChild(node("", "探针乙二号"))
        service.currentRoot = target
        service.availableWindows = listOf(window(7, target))
        val scan = operations.observeWindows()
        assertEquals("Only verified WeChat nodes may contribute message hits", 0,
            scan.activeRoot!!.metrics!!.expectedNodeMatches)
        assertEquals(2, scan.activeRoot!!.metrics!!.excludedNodeCount)
    }

    @Test fun window_limit_reports_truncation_instead_of_silently_claiming_complete_scan() {
        val target = node("com.tencent.mm")
        service.currentRoot = target
        service.availableWindows = (1..17).map { window(it, node("com.tencent.mm")) }
        val scan = operations.observeWindows()
        assertEquals(17, scan.listedWindowCount)
        assertEquals(16, scan.windows.size)
        assertTrue(scan.windowLimitReached)
    }

    @Test fun shared_node_budget_does_not_become_a_false_empty_window_result() {
        val target = node("com.tencent.mm")
        repeat(6000) { shadowOf(target).addChild(node("com.tencent.mm")) }
        service.currentRoot = target
        service.availableWindows = listOf(window(7, target), window(8, node("com.tencent.mm", "探针甲一号")))
        val scan = operations.observeWindows()
        assertEquals(6000, scan.activeRoot!!.metrics!!.nodeCount)
        assertTrue(scan.activeRoot!!.metrics!!.nodeLimitReached)
        assertEquals(0, scan.windows[1].metrics!!.nodeCount)
        assertEquals(ProbeWindowFailure.NODE_LIMIT_REACHED, scan.windows[1].failureReason)
    }

    @Test fun selected_variant_ui_routes_d_to_nodes_only_and_keeps_other_historical_controls() {
        service.currentRoot = node("com.tencent.mm")
        service.availableWindows = listOf(window(7, service.currentRoot))
        service.connectForTest()
        val controller = Robolectric.buildActivity(ProbeActivity::class.java).setup()
        try {
            val content = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as LinearLayout
            val buttons = (0 until content.childCount).map { content.getChildAt(it) }.filterIsInstance<Button>()
            if (service.getString(R.string.probe_group) != "D") {
                assertEquals(2, buttons.count { it.text.toString().startsWith("采集 ") })
                return
            }
            val capture = buttons.singleOrNull { it.text.toString().contains("不截图") }
            assertNotNull("D must expose only the node-only diagnostic entry", capture)
            assertFalse(buttons.any { it.text.toString().startsWith("采集 ") })
            val reportsDir = File(service.filesDir, "probe/reports")
            val before = reportsDir.listFiles()?.toSet().orEmpty()
            capture!!.performClick()
            assertEquals(before, reportsDir.listFiles()?.toSet().orEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(8, TimeUnit.SECONDS)
            val file = (reportsDir.listFiles()?.toSet().orEmpty() - before).single()
            val report = JSONObject(file.readText())
            assertEquals("WINDOW_NODES_ONLY", report.getString("captureMode"))
            assertEquals("WECHAT_WINDOWS", report.getString("targetKind"))
            assertFalse(report.getBoolean("screenshotSucceeded"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun foreground_change_during_enumeration_invalidates_the_report() {
        val target = node("com.tencent.mm")
        window(7, target)
        service.currentRoot = target
        service.rootAfterEnumeration = node("com.other.private")
        service.availableWindows = listOf(window(8, node("com.other.private")))
        ProbeCaptureRunner(operations).capture(TargetKind.WECHAT_WINDOWS) {}
        assertEquals("TARGET_MISMATCH", savedReport().getString("failureReason"))
    }

    @Test fun switching_to_another_wechat_window_also_invalidates_the_comparison() {
        val target = node("com.tencent.mm")
        window(7, target)
        service.currentRoot = target
        val other = node("com.tencent.mm")
        service.rootAfterEnumeration = other
        service.availableWindows = listOf(window(8, other))
        ProbeCaptureRunner(operations).capture(TargetKind.WECHAT_WINDOWS) {}
        assertEquals("TARGET_MISMATCH", savedReport().getString("failureReason"))
    }

    @Test fun a_late_read_exception_does_not_refund_the_shared_node_budget() {
        val target = node("com.tencent.mm")
        window(7, target)
        service.currentRoot = target
        val failing = node("com.tencent.mm")
        repeat(3999) { shadowOf(failing).addChild(node("com.tencent.mm")) }
        shadowOf(failing).addChild(node("com.tencent.mm", UnreadableText()))
        val next = node("com.tencent.mm")
        repeat(3000) { shadowOf(next).addChild(node("com.tencent.mm")) }
        service.availableWindows = listOf(window(8, failing), window(9, next))
        val scan = operations.observeWindows()
        assertEquals(ProbeWindowFailure.READ_FAILED, scan.windows[0].failureReason)
        assertTrue("Failed node reads still consume the shared allowance",
            scan.windows[1].metrics!!.nodeCount <= 2000)
        assertTrue(scan.windows[1].metrics!!.nodeLimitReached)
        assertTrue(scan.activeRoot!!.attemptedNodeCount + scan.windows.sumOf { it.attemptedNodeCount } <= 6000)
    }

    @Test fun excluded_subtrees_are_not_read_even_when_their_text_would_throw() {
        val target = node("com.tencent.mm")
        shadowOf(target).addChild(node("com.other.private", UnreadableText()))
        service.currentRoot = target
        service.availableWindows = listOf(window(7, target))
        val scan = operations.observeWindows()
        assertNotNull("The foreign child's content must not be requested", scan.activeRoot!!.metrics)
        assertEquals(0, scan.activeRoot!!.metrics!!.textNodeCount)
    }

    @Test fun d_event_logs_do_not_retain_unknown_application_names() {
        if (service.getString(R.string.probe_group) != "D") return
        ShadowLog.clear()
        @Suppress("DEPRECATION")
        val event = AccessibilityEvent.obtain().apply { packageName = "private.application.name" }
        service.onAccessibilityEvent(event)
        assertFalse(ShadowLog.getLogsForTag("JEVPROBE").any { it.msg.contains("private.application.name") })
    }

    @Test fun a_reported_child_that_cannot_be_fetched_is_not_an_accessible_empty_tree() {
        val target = node("com.tencent.mm")
        // Simulate the Android boundary returning childCount=1 but getChild(0)=null.
        ReflectionHelpers.setField(shadowOf(target), "children", listOf<AccessibilityNodeInfo?>(null))
        assertEquals(1, target.childCount)
        assertNull(target.getChild(0))
        service.currentRoot = target
        service.availableWindows = listOf(window(7, target))
        val scan = operations.observeWindows()
        assertEquals(ProbeWindowFailure.READ_FAILED, scan.activeRoot!!.failureReason)
        assertNull(scan.activeRoot!!.metrics)
        assertEquals(1, scan.activeRoot!!.attemptedNodeCount)
    }

    private fun savedReport() = JSONObject(File(service.filesDir, "probe/reports").listFiles()!!.single().readText())

    private class UnreadableText : CharSequence {
        override val length = 16
        override fun get(index: Int) = '?'
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = this
        override fun toString(): String = error("Private node text must not be logged")
    }

    @Suppress("DEPRECATION")
    private fun node(packageName: String, text: CharSequence? = null) = AccessibilityNodeInfo.obtain().apply {
        this.packageName = packageName
        this.text = text
    }

    @Suppress("DEPRECATION")
    private fun window(id: Int, root: AccessibilityNodeInfo?, active: Boolean = false) =
        AccessibilityWindowInfo.obtain().apply {
            shadowOf(this).setId(id)
            shadowOf(this).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            shadowOf(this).setLayer(id)
            shadowOf(this).setActive(active)
            shadowOf(this).setFocused(active)
            shadowOf(this).setRoot(root)
            root?.let { shadowOf(it).setAccessibilityWindowInfo(this) }
        }

    class WindowService : AccessibilityProbeService() {
        var currentRoot: AccessibilityNodeInfo? = null
        var availableWindows = emptyList<AccessibilityWindowInfo>()
        var failEnumeration = false
        var rootAfterEnumeration: AccessibilityNodeInfo? = null
        fun connectForTest() { onServiceConnected() }
        override fun getRootInActiveWindow() = currentRoot
        override fun getWindows(): List<AccessibilityWindowInfo> {
            if (failEnumeration) error("Private window title must not be logged")
            rootAfterEnumeration?.let { currentRoot = it }
            return availableWindows
        }
    }
}
