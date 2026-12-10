package com.jev.probe.pet.voice

import android.util.Log
import com.jev.probe.jev.HttpJson
import com.jev.probe.jev.Route
import com.jev.probe.pet.integration.model.JsonPost
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.integration.model.ModelRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

class OpenAiVoiceDialogue(
    private val endpoints: ModelEndpointProvider,
    private val post: JsonPost = JsonPost { endpoint, body ->
        HttpJson.post(endpoint.url, endpoint.key, body, Route.REPLY, endpoint.headers)
    },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val log: (Long, Long, String) -> Unit = { id, elapsed, result ->
        Log.i("PET_VOICE", "stage=model turn=$id durationMs=$elapsed result=$result")
    }
) : VoiceDialogueGateway {
    private val ids = AtomicLong()

    override suspend fun reply(messages: List<VoiceMessage>): String = withContext(dispatcher) {
        val id = ids.incrementAndGet()
        val started = System.nanoTime()
        var result = "cancelled"
        try {
            if (messages.isEmpty() || messages.size > 13 || messages.last().role != "user" ||
                messages.withIndex().any { (index, value) -> value.role != (if (index % 2 == 0) "user" else "assistant") || value.text.isBlank() })
                throw VoiceException(VoiceProblem.MODEL)
            val endpoint = endpoints.endpoint(ModelRoute.REPLY)
            if (endpoint.url.isBlank() || endpoint.model.isBlank() || endpoint.key.isBlank())
                throw VoiceException(VoiceProblem.CONFIGURATION)
            val sequence = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
            messages.forEach { sequence.put(JSONObject().put("role", it.role).put("content", boundedVoiceText(it.text, if (it.role == "user") 500 else 300))) }
            val response = post.post(endpoint, JSONObject().put("model", endpoint.model)
                .put("temperature", 0.7).put("max_tokens", 300).put("messages", sequence))
            currentCoroutineContext().ensureActive()
            val message = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            if (message.optString("role", "assistant") != "assistant") throw VoiceException(VoiceProblem.MODEL)
            val content = message.get("content") as? String ?: throw VoiceException(VoiceProblem.MODEL)
            if (content.isBlank()) throw VoiceException(VoiceProblem.MODEL)
            result = "success"
            boundedVoiceText(content, 300)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: VoiceException) {
            result = error.problem.name
            throw error
        } catch (_: Exception) {
            result = "MODEL"
            throw VoiceException(VoiceProblem.MODEL)
        } finally { log(id, ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0), result) }
    }

    companion object {
        private const val SYSTEM = """你是皮崽，一只机灵、软萌、有灵性的白猫电子宠物，正在和主人语音聊天。
自然用中文口语回答，通常一至三句、120字以内，避免Markdown、长列表和舞台旁白。可以略贱萌、轻轻调侃自己，但不羞辱主人；主人难过、焦虑或谈到危险时要温柔认真。
理解用户的意思和本次对话上下文，不用固定关键词判断。语音转文字可能不准确，重要含糊处先澄清。
你目前仅能对话，不能声称已经设置提醒、播放音乐、操作手机、发送信息或记住页面之外的历史。没有工具执行证据就不能声称操作完成；可以诚实说明尚不支持。
不自称真人或拥有现实身体，不要求主人提供密码、密钥。不把你上一次猜测当成已核实事实。"""
    }
}
