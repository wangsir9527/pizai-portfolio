package com.jev.probe.jev

import com.jev.probe.core.Msg
import com.jev.probe.core.kb.ChatContext
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.pet.core.SafeTextBoundary
import org.json.JSONArray
import org.json.JSONObject

/** Single hard boundary for user-controlled text before it enters a model request. */
internal object ModelOutboundBoundary {
    const val CONTEXT_CODE_POINTS = 1_500
    const val RELATIONSHIP_CODE_POINTS = 512
    const val CURRENT_MESSAGE_CODE_POINTS = 2_000
    const val CURRENT_MESSAGES_CODE_POINTS = 8_000
    const val CANDIDATE_CODE_POINTS = 160

    data class Context(
        val relationship: String,
        val background: String,
        val history: List<LogEntry>
    )

    fun relationship(value: String): String =
        SafeTextBoundary.sanitizeAndTruncate(value, RELATIONSHIP_CODE_POINTS)

    fun candidate(value: String): String =
        SafeTextBoundary.sanitizeAndTruncate(value, CANDIDATE_CODE_POINTS).trim()

    /** Keeps the newest part of the last-ten window while enforcing both message limits. */
    fun currentMessages(messages: List<Msg>): List<Msg> {
        var remaining = CURRENT_MESSAGES_CODE_POINTS
        val bounded = ArrayList<Msg>()
        messages.takeLast(10).asReversed().forEach { message ->
            if (remaining == 0) return@forEach
            val text = SafeTextBoundary.sanitizeAndTruncate(
                message.text,
                minOf(CURRENT_MESSAGE_CODE_POINTS, remaining)
            )
            if (text.isNotEmpty()) {
                bounded.add(0, message.copy(text = text))
                remaining -= codePoints(text)
            }
        }
        return bounded
    }

    /** Shares one final-rendered 1,500-code-point budget between all context fields. */
    fun context(
        rawRelationship: String,
        context: ChatContext?,
        historyLimit: Int = 100
    ): Context = allocateContext(
        rawRelationship,
        context?.background("", CONTEXT_CODE_POINTS).orEmpty(),
        context?.history.orEmpty().takeLast(historyLimit.coerceIn(0, 100))
    )

    /** Defensive boundary for already-flattened callers such as fixtures and compatibility code. */
    fun context(
        relationship: String,
        background: String,
        history: List<LogEntry>
    ): Context = allocateContext(relationship, background, history)

    /** Exact context prefix inserted by [ReplyClient], excluding the current-message section. */
    fun replyContext(context: Context): String = buildString {
        if (context.background.isNotBlank() || context.history.isNotEmpty()) {
            append(KNOWLEDGE_INTRO)
            if (context.background.isNotBlank()) append(context.background).append('\n')
            if (context.history.isNotEmpty()) {
                append('\n').append(HISTORY_INTRO)
                context.history.forEach { entry ->
                    append(if (entry.side == "me") "我：" else "对方：")
                        .append(entry.text)
                        .append('\n')
                }
            }
            append('\n')
        }
        append("关系：").append(context.relationship).append("\n\n")
    }

    private fun allocateContext(
        rawRelationship: String,
        rawBackground: String,
        rawHistory: List<LogEntry>
    ): Context {
        var result = Context(relationship(rawRelationship), "", emptyList())
        result = result.copy(relationship = fitText(result.relationship) { result.copy(relationship = it) })

        val background = fitText(rawBackground.trim()) { result.copy(background = it) }
        if (background.isNotBlank()) result = result.copy(background = background)

        rawHistory.asReversed().forEach { entry ->
            val text = fitText(entry.text) {
                result.copy(history = listOf(entry.copy(text = it)) + result.history)
            }
            if (text.isNotEmpty()) {
                result = result.copy(history = listOf(entry.copy(text = text)) + result.history)
            }
        }
        return result
    }

    private fun fitText(raw: String, withText: (String) -> Context): String {
        var limit = minOf(CONTEXT_CODE_POINTS, codePoints(raw))
        while (limit > 0) {
            val text = SafeTextBoundary.sanitizeAndTruncate(raw, limit)
            val overflow = renderedSize(withText(text)) - CONTEXT_CODE_POINTS
            if (overflow <= 0) return text
            limit = (limit - maxOf(1, overflow)).coerceAtLeast(0)
        }
        return ""
    }

    private fun renderedSize(context: Context): Int = maxOf(
        codePoints(replyContext(context)),
        codePoints(judgeContextJson(context))
    )

    private fun judgeContextJson(context: Context): String {
        val json = JSONObject().put(
            "chat",
            JSONObject().put("relationship", context.relationship)
        )
        if (context.background.isNotBlank()) json.put("background", context.background)
        if (context.history.isNotEmpty()) {
            json.put("history", JSONArray().also { history ->
                context.history.forEach { entry ->
                    history.put(JSONObject().put("from", entry.side).put("text", entry.text))
                }
            })
        }
        return json.toString()
    }

    private fun codePoints(value: String): Int = value.codePointCount(0, value.length)

    private const val KNOWLEDGE_INTRO =
        "以下是关于我和对方的背景与知识库，回复必须与之一致，可以直接引用其中事实，不要编造知识库里没有的事实。\n"
    private const val HISTORY_INTRO = "更早的聊天记录（越靠下越新）：\n"
}
