package com.jev.probe.pet.probe

import com.jev.probe.probe.ProbeObservedNode
import com.jev.probe.probe.ProbeCaptureRunner
import com.jev.probe.probe.ProbeTreeInspector
import com.jev.probe.probe.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeTreeInspectorTest {
    @Test fun counts_each_fixed_message_once_and_does_not_match_partial_text() {
        val metrics = ProbeTreeInspector.inspect(listOf(
            ProbeObservedNode("探针甲一号", "探针甲一号", "other", isTitle = true),
            ProbeObservedNode("探针甲一号", null, "me"),
            ProbeObservedNode("探针乙二号", null, "me", isInput = true),
            ProbeObservedNode("前缀探针丙三号", null, "other")
        ))
        assertEquals(4, metrics.nodeCount)
        assertEquals(4, metrics.textNodeCount)
        assertEquals(2, metrics.expectedNodeMatches)
        assertEquals(2, metrics.nodeSideCorrect)
        assertFalse(metrics.titleAvailable)
        assertTrue(metrics.inputAvailable)
    }

    @Test fun only_exact_fixture_title_in_header_counts_as_wechat_title() {
        val upper = ProbeObservedNode("返回", null, null, isTitle = true)
        val body = ProbeObservedNode("皮崽探针会话", null, null, isTitle = false)
        assertFalse(ProbeTreeInspector.inspect(listOf(upper, body), targetKind = TargetKind.WECHAT_CHAT).titleAvailable)
        assertTrue(ProbeTreeInspector.inspect(
            listOf(upper, ProbeObservedNode("皮崽探针会话", null, null, isTitle = true)),
            targetKind = TargetKind.WECHAT_CHAT
        ).titleAvailable)
    }

    @Test fun settings_title_uses_its_own_fixed_label() {
        val settingsHeader = ProbeObservedNode("无障碍", null, null, isTitle = true)
        assertTrue(ProbeTreeInspector.inspect(listOf(settingsHeader), targetKind = TargetKind.SYSTEM_SETTINGS).titleAvailable)
        assertFalse(ProbeTreeInspector.inspect(listOf(settingsHeader), targetKind = TargetKind.WECHAT_CHAT).titleAvailable)
        assertFalse(ProbeTreeInspector.inspect(
            listOf(ProbeObservedNode("设置", null, null, isTitle = true)),
            targetKind = TargetKind.SYSTEM_SETTINGS
        ).titleAvailable)
    }

    @Test fun caps_observation_at_six_thousand_nodes() {
        val metrics = ProbeTreeInspector.inspect(
            List(6001) { ProbeObservedNode("nonfixture", null, null) }
        )
        assertEquals(6000, metrics.nodeCount)
        assertTrue(metrics.nodeLimitReached)
    }

    @Test fun reports_truncation_when_queue_has_unvisited_nodes() {
        val metrics = ProbeTreeInspector.inspect(
            List(6000) { ProbeObservedNode(null, null, null) }, truncated = true
        )
        assertEquals(6000, metrics.nodeCount)
        assertTrue(metrics.nodeLimitReached)
    }

    @Test fun infers_side_only_when_node_stays_within_one_half() {
        assertEquals("other", ProbeCaptureRunner.sideOf(10, 90, 200))
        assertEquals("me", ProbeCaptureRunner.sideOf(110, 190, 200))
        assertEquals(null, ProbeCaptureRunner.sideOf(80, 120, 200))
    }
}
