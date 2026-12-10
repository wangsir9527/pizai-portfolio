package com.jev.probe.capture.input

/** Owns the root and every acquired child until a synchronous action completes. */
class EditableNodeSearch<N : Any>(
    private val childCount: (N) -> Int,
    private val child: (N, Int) -> N?,
    private val isEditable: (N) -> Boolean,
    private val release: (N) -> Unit,
    private val maxNodes: Int = 5_000
) {
    fun <R> withEditable(root: N, action: (N) -> R): R? {
        val stack = ArrayDeque<N>()
        stack.addLast(root)
        var visited = 0
        try {
            while (stack.isNotEmpty() && visited++ < maxNodes) {
                val node = stack.removeLast()
                try {
                    if (isEditable(node)) return action(node)
                    for (index in childCount(node) - 1 downTo 0) {
                        child(node, index)?.let(stack::addLast)
                    }
                } finally {
                    release(node)
                }
            }
            return null
        } finally {
            while (stack.isNotEmpty()) release(stack.removeLast())
        }
    }
}
