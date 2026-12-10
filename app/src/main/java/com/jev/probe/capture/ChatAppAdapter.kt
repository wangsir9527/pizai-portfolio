package com.jev.probe.capture

import android.content.res.Resources
import android.view.accessibility.AccessibilityNodeInfo
import com.jev.probe.core.ChatSnapshot

/**
 * Per-app capture rules. [extract] has three states:
 * - `null`: this is not an open chat window; do not capture.
 * - empty messages: a chat window with no accessible message text; OCR may be used.
 * - non-empty messages: a normal tree capture.
 */
interface ChatAppAdapter {
    val pkg: String
    fun extract(root: AccessibilityNodeInfo, res: Resources): ChatSnapshot?
}
