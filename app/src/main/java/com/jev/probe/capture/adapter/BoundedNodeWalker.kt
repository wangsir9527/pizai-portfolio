package com.jev.probe.capture.adapter

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

/** Root is borrowed; every child acquired during the walk belongs to this lease. */
internal class BoundedNodeWalker<N : Any>(
    private val childCount: (N) -> Int,
    private val child: (N, Int) -> N?,
    private val release: (N) -> Unit
) {
    fun walk(root: N, limit: Int, visit: (N) -> Boolean) {
        val stack = ArrayDeque<N>()
        stack.addLast(root)
        var count = 0
        try {
            while (stack.isNotEmpty() && count < limit) {
                val node = stack.removeLast()
                try {
                    count++
                    if (!visit(node)) return
                    for (i in childCount(node) - 1 downTo 0) child(node, i)?.let(stack::addLast)
                } finally {
                    if (node !== root) release(node)
                }
            }
        } finally {
            while (stack.isNotEmpty()) {
                val node = stack.removeLast()
                if (node !== root) release(node)
            }
        }
    }
}

internal val accessibilityNodeWalker = BoundedNodeWalker<AccessibilityNodeInfo>(
    { it.childCount }, { node, index -> node.getChild(index) },
    { node ->
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }
)
