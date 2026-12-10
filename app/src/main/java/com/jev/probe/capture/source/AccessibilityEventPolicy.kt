package com.jev.probe.capture.source

import android.view.accessibility.AccessibilityEvent

enum class AccessibilityEventDecision { CAPTURE, HIDE_OVERLAY, PARK_IDLE, IGNORE }

class AccessibilityEventPolicy(
    private val adaptedPackages: Set<String>,
    private val ownPackage: String,
    private val homePackages: Set<String> = emptySet()
) {
    fun decide(eventType: Int, eventPackage: String?, foregroundPackage: String?): AccessibilityEventDecision {
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) return AccessibilityEventDecision.IGNORE

        val foreground = foregroundPackage ?: return AccessibilityEventDecision.PARK_IDLE
        if (foreground == ownPackage || foreground == "com.android.systemui")
            return AccessibilityEventDecision.HIDE_OVERLAY
        if (foreground in homePackages) return AccessibilityEventDecision.PARK_IDLE
        if (foreground == "com.miui.home" || foreground.contains("launcher", ignoreCase = true))
            return AccessibilityEventDecision.HIDE_OVERLAY
        if (foreground in adaptedPackages) return AccessibilityEventDecision.CAPTURE
        return AccessibilityEventDecision.PARK_IDLE
    }
}
