package com.jev.probe.capture.adapter

import android.content.res.Resources
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.jev.probe.capture.ChatAppAdapter
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg

/** WeChat (com.tencent.mm). Message bubbles carry a stable id; sender side is
 *  the bubble's horizontal position (right = me, left = other).
 *
 *  "In a chat window" = a `id/bkl` bubble container exists (even with its text
 *  stripped by the obfuscation) — nothing else counts, so a list screen's
 *  editable search box can no longer pass for a chat window (v1.3 fix: it was
 *  triggering OCR fallback on the conversation list). WeChat 8.0.52+ hides
 *  node text from ordinary services, so an empty read here (a `bkl` with no
 *  text) is exactly the case OCR fallback exists for. */
class WeChatAdapter : ChatAppAdapter {
    override val pkg = "com.tencent.mm"

    override fun extract(root: AccessibilityNodeInfo, res: Resources): ChatSnapshot? {
        val width = res.displayMetrics.widthPixels
        val bubbles = ArrayList<Triple<Int, Int, String>>() // top, centerX, text
        var firstBubbleTop = Int.MAX_VALUE
        var isChat = false

        accessibilityNodeWalker.walk(root, 5000) { node ->
            val id = node.viewIdResourceName
            val text = node.text?.toString()
            if (id == BUBBLE_ID) {
                isChat = true
                if (!text.isNullOrBlank()) {
                    val b = Rect(); node.getBoundsInScreen(b)
                    bubbles.add(Triple(b.top, b.centerX(), text))
                    if (b.top < firstBubbleTop) firstBubbleTop = b.top
                }
            }
            true
        }
        val title = findWeChatTitle(root, firstBubbleTop, width, res)
        // In a chat but nothing readable → empty snapshot, the OCR fallback cue.
        if (bubbles.isEmpty()) return if (isChat) ChatSnapshot(title, emptyList()) else null
        bubbles.sortBy { it.first }
        val msgs = bubbles.map { (_, cx, text) ->
            Msg(if (cx > width / 2) "me" else "other", text)
        }
        return ChatSnapshot(title, msgs)
    }

    companion object {
        private const val BUBBLE_ID = "com.tencent.mm:id/bkl"
    }
}
