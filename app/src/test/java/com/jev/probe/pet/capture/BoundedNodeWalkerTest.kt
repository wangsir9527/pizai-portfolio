package com.jev.probe.pet.capture

import com.jev.probe.capture.adapter.BoundedNodeWalker
import org.junit.Assert.*
import org.junit.Test

class BoundedNodeWalkerTest {
    private class Node(val children: List<Node> = emptyList()) { var released = 0 }
    private val walker = BoundedNodeWalker<Node>({ it.children.size }, { node, index -> node.children[index] },
        { it.released++ })

    @Test fun normal_walk_releases_every_child_but_not_borrowed_root() {
        val a = Node(); val b = Node(); val root = Node(listOf(a, b))
        walker.walk(root, 10) { true }
        assertEquals(0, root.released)
        assertEquals(1, a.released)
        assertEquals(1, b.released)
    }

    @Test fun early_stop_limit_and_exception_release_queued_children() {
        for (mode in 0..2) {
            val a = Node(); val b = Node(); val root = Node(listOf(a, b))
            try {
                walker.walk(root, if (mode == 0) 1 else 10) {
                    if (it === b && mode == 2) error("visit")
                    !(it === b && mode == 1)
                }
            } catch (_: IllegalStateException) { assertEquals(2, mode) }
            assertEquals(0, root.released)
            assertEquals(1, a.released)
            assertEquals(1, b.released)
        }
    }
}
