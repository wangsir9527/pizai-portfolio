package com.jev.probe.capture.adapter

import com.jev.probe.capture.ChatAppAdapter

class ChatAdapterRegistry(
    adapters: List<ChatAppAdapter>,
) {
    private val byPackage = adapters.associateBy { it.pkg }

    fun forPackage(pkg: String?): ChatAppAdapter? = byPackage[pkg]

    fun packages(): Set<String> = byPackage.keys
}
