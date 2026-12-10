package com.jev.probe.pet.capture.input

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.capture.input.AccessibilityChatInputPort
import com.jev.probe.capture.pipeline.WindowIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccessibilityChatInputPortTest {
    @Suppress("DEPRECATION")
    @Test fun mismatched_window_rejects_every_node_mutation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.tencent.mm"
            isEditable = true
        }
        val service = FakeService(root)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val port = AccessibilityChatInputPort(service, clipboard) { WindowIdentity("com.tencent.mobileqq", root.windowId) }

        assertEquals(WindowIdentity("com.tencent.mm", root.windowId), port.currentWindow())
        assertFalse(port.setText("候选回复"))
        assertFalse(port.focusInput())
        assertFalse(port.clearInput())
        assertFalse(port.paste())
    }

    @Suppress("DEPRECATION")
    private class FakeService(private val root: AccessibilityNodeInfo) : AccessibilityService() {
        override fun getRootInActiveWindow(): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain(root)
        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
        override fun onInterrupt() = Unit
    }
}
