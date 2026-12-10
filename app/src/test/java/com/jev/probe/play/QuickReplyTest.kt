package com.jev.probe.play

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickReplyTest {
    @Test
    fun missingConfigurationDoesNotBecomeAFakeReply() = runBlocking {
        val client = QuickReply { _, _ -> error("unconfigured request must not reach the network") }
        assertTrue(runCatching { client.draft(ReplyConfig("", "", ""), "今天好累", null) }
            .exceptionOrNull() is com.jev.probe.pet.integration.model.MissingModelConfiguration)
    }

    @Test
    fun retryProvidesPreviousLineAndReturnsOneEditableReply() = runBlocking {
        val cfg = ReplyConfig("https://example.org/v1/chat/completions", "test-model", "test-key")
        val input = "你是不是偷偷想我了？"
        val client = QuickReply { request, body ->
            assertEquals(cfg, request)
            assertEquals("test-model", body.getString("model"))
            val messages = body.getJSONArray("messages")
            assertEquals(2, messages.length())
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertTrue(messages.getJSONObject(0).getString("content").contains("仅输出一条"))
            val user = messages.getJSONObject(1)
            assertEquals("user", user.getString("role"))
            assertEquals(input, JSONObject(user.getString("content")).getString("对方发来的话"))
            assertEquals("想你了", JSONObject(user.getString("content")).getString("请避开这一句"))
            response("“没有偷偷，挺光明正大的。”")
        }
        assertEquals("没有偷偷，挺光明正大的。", client.draft(cfg, input, "想你了"))
    }

    @Test
    fun missingModelContentDoesNotBecomeAFakeReply() = runBlocking {
        val cfg = ReplyConfig("https://example.org/v1/chat/completions", "test-model", "test-key")
        val client = QuickReply { _, _ -> response("") }
        assertTrue(runCatching { client.draft(cfg, "今天好累。", null) }.isFailure)
    }

    private fun response(text: String) = JSONObject().put("choices",
        JSONArray().put(JSONObject().put("message", JSONObject().put("content", text))))
}
