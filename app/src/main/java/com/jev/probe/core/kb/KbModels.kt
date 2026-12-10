package com.jev.probe.core.kb

import com.jev.probe.pet.core.SafeTextBoundary

/**
 * Knowledge models persisted through the storage router: legacy JSON before migration and
 * Room v1 afterwards. Selected knowledge and optional history may be sent as analysis context
 * to the user-selected model provider. See docs/pizai-storage-migration.md.
 */

/** One free-text knowledge note the user maintains by hand. */
data class Note(
    val id: String,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    /** Always injected regardless of what the conversation is about. */
    val alwaysOn: Boolean = false,
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * One person (or group) the user chats with. [aliases] is what makes a contact
 * cross-app: the same person shows up as different conversation titles in
 * WeChat / QQ / Feishu, and each of those titles can be listed here.
 */
data class Contact(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    /** Package names this contact has been seen in, e.g. com.tencent.mm. */
    val apps: List<String> = emptyList(),
    val relationship: String = "",
    val notes: String = "",
    /** Reserved for the (deferred) auto-summary; never written in v1.3. */
    val autoSummary: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

/** One remembered chat line. side is "me" / "other", matching [com.jev.probe.core.Msg]. */
data class LogEntry(val side: String, val text: String, val ts: Long, val app: String)

/**
 * What one analysis gets to see beyond the on-screen messages: who the other
 * party is, older history for them, and the knowledge notes that matched.
 */
data class ChatContext(
    val contact: Contact?,
    val history: List<LogEntry>,
    val notes: List<Note>
) {

    /** True when there is nothing extra to inject (then no field is sent at all). */
    fun isEmpty(): Boolean = history.isEmpty() && notes.isEmpty() &&
        (contact == null || (contact.relationship.isBlank() &&
            contact.notes.isBlank() && contact.autoSummary.isBlank()))

    /**
     * The `background` string injected into Jev's state and the reply prompt:
     * contact relationship + always-on notes + contact details + matched notes.
     * Blank when there is nothing to say — callers must then omit the field
     * entirely rather than send an empty one.
     *
     * [defaultRelationship] is sent separately, but consumes this same context
     * budget. A contact with no relationship set omits the "关系：" line.
     */
    fun background(defaultRelationship: String, maxContextCodePoints: Int = 1_500): String {
        require(maxContextCodePoints >= 0)
        var remaining = (maxContextCodePoints - codePoints(defaultRelationship)).coerceAtLeast(0)
        val lines = ArrayList<String>()
        fun append(raw: String) {
            if (raw.isBlank() || remaining == 0) return
            val separator = if (lines.isEmpty()) 0 else 1
            if (remaining <= separator) return
            val line = SafeTextBoundary.sanitizeAndTruncate(raw.trim(), remaining - separator)
            if (line.isBlank()) return
            lines += line
            remaining -= separator + codePoints(line)
        }

        contact?.relationship?.takeIf { it.isNotBlank() }?.let { append("关系：$it") }
        notes.filter { it.alwaysOn }.forEach { append("${it.title.trim()}: ${it.content.trim()}") }
        contact?.let { c ->
            if (c.notes.isNotBlank()) append("关于${c.name}：${c.notes}")
            if (c.autoSummary.isNotBlank()) append("过往摘要：${c.autoSummary}")
        }
        notes.filterNot { it.alwaysOn }.forEach { append("${it.title.trim()}: ${it.content.trim()}") }
        return lines.joinToString("\n")
    }

    private fun codePoints(value: String): Int = value.codePointCount(0, value.length)
}
