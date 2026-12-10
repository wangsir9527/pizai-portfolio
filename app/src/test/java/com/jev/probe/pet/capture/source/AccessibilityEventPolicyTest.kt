package com.jev.probe.pet.capture.source

import android.view.accessibility.AccessibilityEvent
import com.jev.probe.capture.source.AccessibilityEventDecision
import com.jev.probe.capture.source.AccessibilityEventPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityEventPolicyTest {
    @Test fun resolvedVendorHomeParksButSystemAndSelfStayHiddenEvenInHomeSet() {
        val resolved = AccessibilityEventPolicy(setOf("com.tencent.mm"), "com.jev.probe",
            setOf("com.miui.home", "example.launcher", "com.android.systemui", "com.jev.probe"))
        for (pkg in listOf("com.miui.home", "example.launcher")) assertEquals(
            AccessibilityEventDecision.PARK_IDLE,
            resolved.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, pkg, pkg))
        for (pkg in listOf("com.android.systemui", "com.jev.probe")) assertEquals(
            AccessibilityEventDecision.HIDE_OVERLAY,
            resolved.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, pkg, pkg))
        assertEquals(AccessibilityEventDecision.CAPTURE, resolved.decide(
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "ime", "com.tencent.mm"))
    }
    private val policy = AccessibilityEventPolicy(setOf("com.tencent.mm", "com.tencent.mobileqq", "com.twitter.android", "com.ss.android.lark"), "com.jev.probe")

    @Test fun ime_event_keeps_capture_when_root_is_adapted_chat() {
        assertEquals(AccessibilityEventDecision.CAPTURE,
            policy.decide(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.tencent.wetype", "com.tencent.mm"))
    }

    @Test fun own_app_launcher_and_system_ui_hide_but_unknown_foreground_parks_idle() {
        listOf("com.jev.probe", "com.miui.home", "com.android.systemui", "com.example.launcher").forEach { pkg ->
            assertEquals(AccessibilityEventDecision.HIDE_OVERLAY,
                policy.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, pkg, pkg))
        }
        assertEquals(AccessibilityEventDecision.PARK_IDLE,
            policy.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "org.telegram.messenger", "org.telegram.messenger"))
    }

    @Test fun null_root_window_change_parks_instead_of_reusing_old_chat() {
        assertEquals(AccessibilityEventDecision.PARK_IDLE,
            policy.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.tencent.mm", null))
    }

    @Test fun unrelated_event_does_not_change_current_capture() {
        assertEquals(AccessibilityEventDecision.IGNORE,
            policy.decide(AccessibilityEvent.TYPE_VIEW_CLICKED, "com.tencent.mm", "com.tencent.mm"))
    }
}
