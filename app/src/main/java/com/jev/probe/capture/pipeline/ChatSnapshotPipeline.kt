package com.jev.probe.capture.pipeline

import com.jev.probe.capture.ocr.OcrRequestSignature
import com.jev.probe.core.ChatSnapshot

class ChatSnapshotPipeline(private val conversationIds: ConversationIdSource) {
    private var generation = 0L
    private var current: ChatSnapshotEnvelope? = null

    fun observe(window: WindowIdentity, windowEpoch: Long, rawSnapshot: ChatSnapshot): ChatSnapshotDecision {
        if (ConversationTitleStabilizer.isUnconfirmed(rawSnapshot.title)) {
            return ChatSnapshotDecision.UnconfirmedTitle(window, windowEpoch)
        }
        if (rawSnapshot.messages.isEmpty()) {
            return ChatSnapshotDecision.NeedsOcr(
                window, windowEpoch, rawSnapshot,
                OcrRequestSignature.of(window.packageName, rawSnapshot.title, rawSnapshot.bubbleRects)
            )
        }

        val previous = current
        val sameConversation = previous != null && previous.packageName == window.packageName &&
            previous.windowEpoch == windowEpoch && previous.snapshot.title == rawSnapshot.title
        if (sameConversation && previous!!.snapshot == rawSnapshot) {
            return ChatSnapshotDecision.Duplicate(previous)
        }
        val envelope = ChatSnapshotEnvelope(
            conversationId = if (sameConversation) previous!!.conversationId else conversationIds.next(),
            generationId = ++generation,
            packageName = window.packageName,
            snapshot = rawSnapshot,
            windowId = window.windowId,
            windowEpoch = windowEpoch
        )
        current = envelope
        return ChatSnapshotDecision.Accepted(envelope)
    }
}
