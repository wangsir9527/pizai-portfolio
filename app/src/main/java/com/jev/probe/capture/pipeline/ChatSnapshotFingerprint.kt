package com.jev.probe.capture.pipeline

import com.jev.probe.core.ChatSnapshot

object ChatSnapshotFingerprint {
    fun of(snapshot: ChatSnapshot): String =
        snapshot.messages.takeLast(6).joinToString("|") { "${it.side}:${it.text}" }
}
