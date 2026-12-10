package com.jev.probe.pet.capture

import com.jev.probe.capture.pipeline.ChatSnapshotFingerprint
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSnapshotFingerprintTest {
    @Test fun uses_only_last_six_messages_with_side() {
        val snapshot = ChatSnapshot("A", (0..6).map {
            Msg(if (it % 2 == 0) "me" else "other", "m$it")
        })
        assertEquals("other:m1|me:m2|other:m3|me:m4|other:m5|me:m6", ChatSnapshotFingerprint.of(snapshot))
        assertEquals(ChatSnapshotFingerprint.of(snapshot), snapshot.signature())
    }
}
