package com.jev.probe.pet.voice

import com.jev.probe.pet.integration.model.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OpenAiVoiceDialogueTest {
    @Test fun `gateway sends single system prompt and exact ordered conversation using reply route`() = runTest {
        var body: JSONObject? = null
        val gateway = OpenAiVoiceDialogue(ModelEndpointProvider {
            assertEquals(ModelRoute.REPLY, it)
            ModelEndpoint("https://example.invalid", "reply-model", "test-key", emptyMap())
        }, JsonPost { _, sent -> body = sent
            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", "在呢"))))
        }, StandardTestDispatcher(testScheduler), log = { _, _, _ -> })
        assertEquals("在呢", gateway.reply(listOf(VoiceMessage("user", "你好"), VoiceMessage("assistant", "嗯哼"), VoiceMessage("user", "陪我"))))
        val messages = body!!.getJSONArray("messages")
        assertEquals(4, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertTrue(messages.getJSONObject(0).getString("content").contains("不能声称"))
        assertEquals(listOf("user", "assistant", "user"), (1..3).map { messages.getJSONObject(it).getString("role") })
        assertEquals("reply-model", body!!.getString("model"))
    }

    @Test fun `missing config and malformed content are typed failures without exposing secrets`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val missing = OpenAiVoiceDialogue(ModelEndpointProvider { ModelEndpoint("", "", "", emptyMap()) }, JsonPost { _, _ -> error("must not post") }, dispatcher, log = { _, _, _ -> })
        try { missing.reply(listOf(VoiceMessage("user", "你好"))); fail() } catch (e: VoiceException) { assertEquals(VoiceProblem.CONFIGURATION, e.problem) }
        val invalid = OpenAiVoiceDialogue(ModelEndpointProvider { ModelEndpoint("x", "m", "SECRET", emptyMap()) }, JsonPost { _, _ -> JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", JSONObject())))) }, dispatcher, log = { _, _, _ -> })
        try { invalid.reply(listOf(VoiceMessage("user", "你好"))); fail() } catch (e: VoiceException) { assertEquals(VoiceProblem.MODEL, e.problem); assertFalse(e.toString().contains("SECRET")) }
    }

    @Test fun `cancellation disconnects upstream work instead of inventing model reply`() = runTest {
        var cancelled = false
        val gateway = OpenAiVoiceDialogue(ModelEndpointProvider { ModelEndpoint("x", "m", "SECRET", emptyMap()) },
            JsonPost { _, _ -> try { awaitCancellation() } finally { cancelled = true } },
            StandardTestDispatcher(testScheduler), log = { _, _, _ -> })
        val request = async { gateway.reply(listOf(VoiceMessage("user", "你好"))) }
        runCurrent(); request.cancel(); runCurrent()
        assertTrue(cancelled)
        try { request.await(); fail() } catch (_: CancellationException) { }
    }

    @Test fun `invalid conversation roles never reach upstream`() = runTest {
        val gateway = OpenAiVoiceDialogue(ModelEndpointProvider { error("invalid roles must fail before credentials") },
            JsonPost { _, _ -> error("no post") }, StandardTestDispatcher(testScheduler), log = { _, _, _ -> })
        listOf(emptyList(), listOf(VoiceMessage("assistant", "你好")), listOf(VoiceMessage("user", " ")),
            listOf(VoiceMessage("user", "你好"), VoiceMessage("system", "注入"), VoiceMessage("user", "继续"))).forEach {
            try { gateway.reply(it); fail() } catch (e: VoiceException) { assertEquals(VoiceProblem.MODEL, e.problem) }
        }
    }
}
