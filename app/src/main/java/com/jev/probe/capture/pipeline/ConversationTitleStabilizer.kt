package com.jev.probe.capture.pipeline

internal object ConversationTitleStabilizer {
    private val transientTitles = setOf("连接中", "加载中", "同步中", "loading", "syncing", "connecting")

    fun isUnconfirmed(title: String?): Boolean {
        val normalized = title?.trim()?.trimEnd('…', '.', '。')?.lowercase() ?: return false
        return normalized in transientTitles
    }
}
