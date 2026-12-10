package com.jev.probe.capture.pipeline

import com.jev.probe.core.ChatSnapshot

data class WindowIdentity(val packageName: String, val windowId: Int?)

data class ChatSnapshotEnvelope(
    val conversationId: String,
    val generationId: Long,
    val packageName: String,
    val snapshot: ChatSnapshot,
    val windowId: Int?,
    val windowEpoch: Long
) {
    val windowIdentity: WindowIdentity get() = WindowIdentity(packageName, windowId)
}

sealed interface ChatSnapshotDecision {
    data class Accepted(val envelope: ChatSnapshotEnvelope) : ChatSnapshotDecision
    data class Duplicate(val envelope: ChatSnapshotEnvelope) : ChatSnapshotDecision
    data class NeedsOcr(
        val window: WindowIdentity,
        val windowEpoch: Long,
        val snapshot: ChatSnapshot,
        val signature: String
    ) : ChatSnapshotDecision
    data class UnconfirmedTitle(val window: WindowIdentity, val windowEpoch: Long) : ChatSnapshotDecision
}

fun interface ConversationIdSource {
    fun next(): String
}
