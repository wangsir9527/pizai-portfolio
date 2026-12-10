package com.jev.probe.core.kb

import com.jev.probe.core.ChatSnapshot
import com.jev.probe.pet.memory.ContextHistorySettings
import com.jev.probe.pet.memory.KnowledgeRepository
import com.jev.probe.pet.core.SafeTextBoundary

/** Builds one bounded analysis context from the repository selected by the router. */
class ContextBuilder(
    private val knowledge: KnowledgeRepository,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    suspend fun build(
        snapshot: ChatSnapshot,
        appPackage: String,
        history: ContextHistorySettings
    ): ChatContext {
        val contact = knowledge.findContact(snapshot.title.orEmpty(), appPackage)
        val remembered = if (history.enabled && contact != null) {
            historyFor(contact, snapshot, appPackage, history.count)
        } else {
            emptyList()
        }
        val enabled = knowledge.notes().filter { it.enabled }
        val alwaysOn = boundAlwaysOn(enabled.filter { it.alwaysOn })
        val hits = matchNotes(enabled.filterNot { it.alwaysOn }, snapshot)

        val trimmedHistory = ArrayList(remembered)
        val trimmedHits = ArrayList(hits)
        while (cost(alwaysOn + trimmedHits, trimmedHistory) > BUDGET_CHARS && trimmedHistory.isNotEmpty()) {
            trimmedHistory.removeAt(0)
        }
        while (cost(alwaysOn + trimmedHits, trimmedHistory) > BUDGET_CHARS && trimmedHits.isNotEmpty()) {
            trimmedHits.removeAt(trimmedHits.lastIndex)
        }
        return ChatContext(contact, trimmedHistory, alwaysOn + trimmedHits)
    }

    private suspend fun historyFor(
        contact: Contact,
        snapshot: ChatSnapshot,
        appPackage: String,
        requestedCount: Int
    ): List<LogEntry> {
        val now = nowMillis()
        knowledge.appendLog(
            contact.id,
            snapshot.messages.map { LogEntry(it.side, it.text, now, appPackage) },
            screenBatch = true
        )
        val count = requestedCount.coerceIn(0, 100)
        if (count == 0) return emptyList()
        val onScreen = snapshot.messages
            .filter { it.text.length >= DEDUPE_MIN_LEN }
            .mapTo(HashSet()) { it.side + " " + it.text }
        return knowledge.recentLog(contact.id, ScreenBatchMerger.MAX_LOG)
            .filter { (it.side + " " + it.text) !in onScreen }
            .takeLast(count)
    }

    private fun matchNotes(candidates: List<Note>, snapshot: ChatSnapshot): List<Note> {
        if (candidates.isEmpty()) return emptyList()
        val haystack = buildString {
            append(KnowledgeTextNormalizer.normalizeText(snapshot.title))
            snapshot.messages.takeLast(MATCH_WINDOW).forEach {
                append('\n').append(KnowledgeTextNormalizer.normalizeText(it.text))
            }
        }
        if (haystack.isBlank()) return emptyList()
        return candidates.asSequence()
            .filter { note ->
                (note.tags + note.title).any { raw ->
                    val needle = KnowledgeTextNormalizer.normalizeText(raw)
                    needle.isNotEmpty() && haystack.contains(needle)
                }
            }
            .sortedByDescending { it.updatedAt }
            .take(MAX_HIT_NOTES)
            .toList()
    }

    private fun cost(notes: List<Note>, history: List<LogEntry>): Int =
        notes.sumOf { codePoints(it.title) + codePoints(it.content) + 2 } +
            history.sumOf { codePoints(it.text) + 3 }

    private fun boundAlwaysOn(notes: List<Note>): List<Note> {
        var remaining = BUDGET_CHARS
        return notes.mapNotNull { note ->
            if (remaining <= 2) return@mapNotNull null
            val title = SafeTextBoundary.sanitizeAndTruncate(note.title, remaining - 2)
            val titleCost = codePoints(title) + 2
            if (titleCost > remaining) return@mapNotNull null
            val content = SafeTextBoundary.sanitizeAndTruncate(note.content, remaining - titleCost)
            remaining -= titleCost + codePoints(content)
            note.copy(title = title, content = content)
        }
    }

    private fun codePoints(value: String): Int = value.codePointCount(0, value.length)

    companion object {
        const val BUDGET_CHARS = 1500
        const val MAX_HIT_NOTES = 5
        private const val MATCH_WINDOW = 6
        private const val DEDUPE_MIN_LEN = 4
    }
}
