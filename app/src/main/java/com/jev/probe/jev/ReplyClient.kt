package com.jev.probe.jev

import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.kb.ChatContext
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.integration.model.ModelRoute
import com.jev.probe.pet.integration.model.JsonPost
import org.json.JSONArray
import org.json.JSONObject

/**
 * The generative route: any OpenAI-compatible `/chat/completions` endpoint.
 * Drafts the 3 candidate replies, and (D stage) summarizes text.
 */
class ReplyClient(
    private val endpoints: ModelEndpointProvider,
    private val contextHistoryCount: () -> Int = { 30 },
    private val post: JsonPost = JsonPost { endpoint, body ->
        HttpJson.post(endpoint.url, endpoint.key, body, Route.REPLY, endpoint.headers)
    }
) {

    /**
     * Exactly 3 varied candidate replies in Chinese.
     *
     * @param ctx D-stage knowledge context. When present its background and
     *        history are prepended to the prompt with an instruction to stay
     *        consistent with them and invent nothing beyond them.
     */
    suspend fun draft(snapshot: ChatSnapshot, relationship: String, ctx: ChatContext? = null): List<String> {
        val outbound = ModelOutboundBoundary.context(
            relationship,
            ctx,
            contextHistoryCount().coerceIn(0, 100)
        )
        val convo = ModelOutboundBoundary.currentMessages(snapshot.messages).joinToString("\n") {
            (if (it.side == "me") "我" else "对方") + "：" + it.text
        }
        val sys = "你是中文即时通讯回复助手。只输出一个 JSON 数组，含且仅含 3 条候选回复文本，" +
            "三条策略要有区别（例如：一条稳妥承接、一条给具体行动或承诺、一条简短低姿态）。" +
            "每条不超过 40 字，口语、自然、像真人在聊天软件里发消息。不要解释，不要加引号以外的内容，直接输出 JSON 数组。"
        val user = ModelOutboundBoundary.replyContext(outbound) +
            "最近对话：\n$convo\n\n请给出 3 条候选回复。"
        return ReplyCandidateParser.parse(chat(sys, user, temperature = 0.8))
    }

    /**
     * One plain chat round trip for the settings connectivity test. Deliberately
     * NOT [summarize]: the test should exercise the ordinary path, not whatever
     * the summary prompt happens to be.
     */
    suspend fun ping(): String =
        chat("你是连通性测试助手，只按要求回答，不要解释。", "请只回复两个字：收到", temperature = 0.0).trim()

    /** Condense a block of text (used by the D-stage contact auto-summary). */
    suspend fun summarize(text: String): String {
        if (text.isBlank()) return ""
        val sys = "你是中文摘要助手。把给到的聊天记录压缩成不超过 120 字的第三人称要点摘要，" +
            "只保留事实、偏好、承诺和待办，不要评论，不要编造。直接输出摘要正文。"
        return chat(sys, text, temperature = 0.2).trim()
    }

    /** One chat-completions round trip; returns the assistant message content. */
    private suspend fun chat(system: String, user: String, temperature: Double): String {
        val endpoint = endpoints.endpoint(ModelRoute.REPLY)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject()
            .put("model", endpoint.model)
            .put("messages", messages)
            .put("temperature", temperature)
        val resp = post.post(endpoint, body)
        return resp.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content") ?: ""
    }

}
