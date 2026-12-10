package com.jev.probe.pet.integration.chat

import com.jev.probe.capture.pipeline.*
import com.jev.probe.core.ChatSnapshot
import org.junit.Assert.*
import org.junit.Test

class ChatRuntimeContextMapperTest {
    private val envelope = ChatSnapshotEnvelope(
        conversationId = "conversation-a",
        generationId = 17,
        packageName = "com.tencent.mm",
        snapshot = ChatSnapshot("title", emptyList()),
        windowId = 31,
        windowEpoch = 9
    )

    @Test fun `snapshot projection preserves all Plan02 identity fields and has no request`() {
        val key = snapshotKey(envelope)
        assertEquals(envelope.packageName, key.windowPackage)
        assertEquals(envelope.windowId, key.windowId)
        assertEquals(envelope.windowEpoch, key.windowEpoch)
        assertEquals(envelope.conversationId, key.conversationId)
        assertEquals(envelope.generationId, key.generationId)
        assertNull(key.requestId)
    }

    @Test fun `analysis projection preserves opaque request without allocating or ordering it`() {
        val request = AnalysisRequest(
            AnalysisToken(envelope.conversationId, envelope.generationId, "opaque-z-before-a"),
            envelope,
            "friend"
        )
        val key = analysisKey(request)
        assertEquals("opaque-z-before-a", key.requestId)
        assertEquals(snapshotKey(envelope), key.copy(requestId = null))
    }

    @Test fun `analysis projection rejects mismatched token and blank request`() {
        listOf(
            AnalysisToken("other", envelope.generationId, "r"),
            AnalysisToken(envelope.conversationId, envelope.generationId + 1, "r"),
            AnalysisToken(envelope.conversationId, envelope.generationId, " ")
        ).forEach { token ->
            assertThrows(IllegalArgumentException::class.java) {
                analysisKey(AnalysisRequest(token, envelope, "friend"))
            }
        }
    }
}
