package com.jev.probe.pet.capture.input

import com.jev.probe.capture.input.EditableNodeSearch
import org.junit.Assert.*
import org.junit.Test

class EditableNodeSearchTest {
    @Test fun found_node_and_unvisited_siblings_close_after_action() {
        val sibling = Node()
        val edit = Node(editable = true)
        val root = Node(children = listOf(sibling, edit))
        val search = search()
        assertEquals("filled", search.withEditable(root) { assertEquals(0, it.closes); "filled" })
        assertEquals(1, root.closes)
        assertEquals(1, edit.closes)
        assertEquals(1, sibling.closes)
    }

    @Test fun no_editable_and_action_failure_close_every_node_once() {
        val leaf = Node()
        val root = Node(children = listOf(leaf))
        val search = search()
        assertNull(search.withEditable(root) { "unexpected" })
        assertEquals(1, root.closes)
        assertEquals(1, leaf.closes)
        val edit = Node(editable = true)
        try { search.withEditable<Unit>(edit) { error("action failed") }; fail("expected") }
        catch (_: IllegalStateException) { }
        assertEquals(1, edit.closes)
    }

    @Test fun child_enumeration_failure_releases_only_already_acquired_nodes_once() {
        val acquired = Node()
        val neverAcquired = Node()
        val root = Node(children = listOf(neverAcquired, acquired))
        val search = EditableNodeSearch<Node>(
            childCount = { it.children.size },
            child = { node, index ->
                if (index == 0) throw ChildrenFailure()
                node.children[index]
            },
            isEditable = { it.editable },
            release = { it.closes++ }
        )

        assertThrows(ChildrenFailure::class.java) { search.withEditable(root) { "unexpected" } }

        assertEquals(1, root.closes)
        assertEquals(1, acquired.closes)
        assertEquals(0, neverAcquired.closes)
    }

    private fun search() = EditableNodeSearch<Node>(
        childCount = { it.children.size },
        child = { node, index -> node.children[index] },
        isEditable = { it.editable },
        release = { it.closes++ }
    )

    private class Node(val editable: Boolean = false, val children: List<Node> = emptyList()) {
        var closes = 0
    }

    private class ChildrenFailure : RuntimeException()
}
