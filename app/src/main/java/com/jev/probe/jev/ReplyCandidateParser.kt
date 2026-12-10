package com.jev.probe.jev

import org.json.JSONArray

object ReplyCandidateParser {
    private const val FALLBACK = "（稍等，我看下）"

    fun parse(content: String): List<String> {
        val parsed = parseJsonArray(content) ?: content.lineSequence()
            .map { it.trim().trimStart('-', '*', '1', '2', '3', '.', ' ', '"') }
            .filter { it.isNotBlank() }
            .take(3)
            .toList()
        return parsed.take(3).map(ModelOutboundBoundary::candidate)
            .toMutableList().apply { while (size < 3) add(FALLBACK) }
    }

    private fun parseJsonArray(content: String): List<String>? {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return runCatching {
            val array = JSONArray(content.substring(start, end + 1))
            List(array.length()) { array.getString(it).trim() }
        }.getOrNull()
    }
}
