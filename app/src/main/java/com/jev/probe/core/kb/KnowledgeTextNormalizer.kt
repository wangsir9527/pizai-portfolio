package com.jev.probe.core.kb

object KnowledgeTextNormalizer {
    private val zeroWidth = runCatching { Regex("[\\u200B-\\u200D\\uFEFF]") }.getOrNull()
    private val trailingCount = runCatching {
        Regex("\\s*(?:\\(|\\uFF08)\\s*\\d+\\s*(?:\\)|\\uFF09)\\s*$")
    }.getOrNull()

    fun normalizeName(raw: String?): String = displayName(raw).lowercase()

    fun displayName(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val withoutZeroWidth = zeroWidth?.replace(raw.trim(), "") ?: raw.trim()
        return (trailingCount?.replace(withoutZeroWidth, "") ?: withoutZeroWidth).trim()
    }

    fun normalizeText(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return (zeroWidth?.replace(raw, "") ?: raw).trim().lowercase()
    }
}
