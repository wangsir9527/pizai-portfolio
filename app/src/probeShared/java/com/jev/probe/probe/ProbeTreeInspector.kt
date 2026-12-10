package com.jev.probe.probe

/** Raw observations exist only during one in-memory inspection. */
data class ProbeObservedNode(
    val text: String?,
    val contentDescription: String?,
    val side: String?,
    val isTitle: Boolean = false,
    val isInput: Boolean = false
)

data class ProbeTreeMetrics(
    val nodeCount: Int,
    val textNodeCount: Int,
    val expectedNodeMatches: Int,
    val nodeSideCorrect: Int,
    val titleAvailable: Boolean,
    val inputAvailable: Boolean,
    val nodeLimitReached: Boolean,
    val excludedNodeCount: Int = 0
)

object ProbeTreeInspector {
    const val MAX_NODES = 6000

    fun inspect(
        nodes: List<ProbeObservedNode>,
        truncated: Boolean = false,
        targetKind: TargetKind = TargetKind.WECHAT_CHAT
    ): ProbeTreeMetrics {
        var textNodes = 0
        val matched = BooleanArray(ProbeFixture.expectedMessages.size)
        val correctSide = BooleanArray(ProbeFixture.expectedMessages.size)
        val expectedTitles = when (targetKind) {
            TargetKind.WECHAT_CHAT, TargetKind.WECHAT_WINDOWS -> setOf(ProbeFixture.expectedConversationTitle)
            TargetKind.SYSTEM_SETTINGS -> ProbeFixture.expectedSettingsTitles
        }
        var title = false
        var input = false
        nodes.take(MAX_NODES).forEach { node ->
            if (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) textNodes++
            val index = ProbeFixture.expectedMessages.indexOfFirst {
                it.text == node.text || it.text == node.contentDescription
            }
            if (index >= 0) {
                matched[index] = true
                if (ProbeFixture.expectedMessages[index].side == node.side) correctSide[index] = true
            }
            if (node.isTitle && (node.text in expectedTitles || node.contentDescription in expectedTitles)) title = true
            if (node.isInput) input = true
        }
        return ProbeTreeMetrics(
            nodeCount = nodes.size.coerceAtMost(MAX_NODES),
            textNodeCount = textNodes,
            expectedNodeMatches = matched.count { it },
            nodeSideCorrect = correctSide.count { it },
            titleAvailable = title,
            inputAvailable = input,
            nodeLimitReached = truncated || nodes.size > MAX_NODES
        )
    }
}
