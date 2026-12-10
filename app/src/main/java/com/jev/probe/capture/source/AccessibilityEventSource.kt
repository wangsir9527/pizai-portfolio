package com.jev.probe.capture.source

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.MainThread
import com.jev.probe.capture.pipeline.WindowIdentity

class AccessibilityEventSource(
    private val service: AccessibilityService,
    private val policy: AccessibilityEventPolicy,
    private val onDecision: (WindowIdentity?, AccessibilityEventDecision) -> Unit
) {
    @MainThread fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val root = service.rootInActiveWindow
        try {
            val packageName = root?.packageName?.toString()
            val window = packageName?.let { WindowIdentity(it, root.windowId) }
            val decision = policy.decide(event.eventType, event.packageName?.toString(), packageName)
            onDecision(window, decision)
        } finally {
            @Suppress("DEPRECATION")
            if (root != null && Build.VERSION.SDK_INT < 33) root.recycle()
        }
    }
}
