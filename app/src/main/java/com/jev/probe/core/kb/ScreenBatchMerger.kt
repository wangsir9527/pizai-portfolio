package com.jev.probe.core.kb

data class ScreenMergePlan(
    val append: List<LogEntry>,
    val nextLastScreenKeys: List<String>?,
    val skippedScrollBack: Boolean,
    val trimHeadCount: Int
)

object ScreenBatchMerger {
    fun plan(
        existing: List<LogEntry>,
        lastScreenKeys: List<String>,
        incoming: List<LogEntry>,
        screenBatch: Boolean
    ): ScreenMergePlan {
        val screen = incoming.filter { it.text.isNotBlank() }
        if (screen.isEmpty()) return ScreenMergePlan(emptyList(), null, false, 0)
        val keys = screen.map(::key)
        if (screenBatch && lastScreenKeys.isNotEmpty() && lastScreenKeys == keys) {
            return ScreenMergePlan(emptyList(), null, false, 0)
        }

        var overlap = 0
        for (candidate in minOf(existing.size, keys.size) downTo 1) {
            if ((0 until candidate).all { index ->
                    key(existing[existing.size - candidate + index]) == keys[index]
                }) {
                overlap = candidate
                break
            }
        }
        val scrollBack = screenBatch && existing.isNotEmpty() && overlap == 0 &&
            lastScreenKeys.isNotEmpty() && keys.none { it in lastScreenKeys }
        if (scrollBack) return ScreenMergePlan(emptyList(), null, true, 0)

        val append = when {
            !screenBatch || existing.isEmpty() -> screen
            overlap > 0 -> screen.drop(overlap)
            else -> screen
        }
        val nextKeys = if (screenBatch && (append.isNotEmpty() || overlap > 0)) keys else null
        val trim = (existing.size + append.size - MAX_LOG).coerceAtLeast(0)
        return ScreenMergePlan(append, nextKeys, false, trim)
    }

    private fun key(entry: LogEntry) = entry.side + "\u0000" + entry.text

    const val MAX_LOG = 300
}
