package com.jev.probe.jev

import com.jev.probe.capture.pipeline.AnalysisRequest
import com.jev.probe.capture.pipeline.AnalysisToken
import com.jev.probe.capture.pipeline.ChatSnapshotEnvelope
import com.jev.probe.capture.pipeline.ConversationModelGateway
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.core.kb.ChatContext
import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.integration.model.JsonPost
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ModelClientsTest {
    private val endpoint = ModelEndpoint("https://example.invalid", "model", "key", emptyMap())
    private val endpoints = ModelEndpointProvider { endpoint }

    @Test fun judge_keeps_seven_question_contract_and_parses_all_answers() = runBlocking {
        var body: JSONObject? = null
        val client = JudgeClient(endpoints, JsonPost { _, request ->
            body = request
            JSONObject().put("answers", sevenAnswers())
        }, { _, _ -> })

        val result = client.judge(snapshot(), "friend")

        assertEquals(JevQuestions.judge().toString(), body!!.getJSONObject("questions").toString())
        assertEquals("casual", result.trueIntent?.choice)
        assertEquals(4.0, result.dangerLevel?.score ?: -1.0, 0.0)
        assertEquals("comfort", result.sheNeeds?.choice)
        assertEquals(0.8, result.shouldReplyNow ?: -1.0, 0.0)
        assertEquals("reply", result.bestAction?.choice)
        assertEquals(0.6, result.tensionResolved ?: -1.0, 0.0)
        assertEquals(0.7, result.literalQuestion ?: -1.0, 0.0)
    }

    @Test fun enriched_payload_rejection_falls_back_plain_only_for_schema_status_allowlist() = runBlocking {
        listOf(400, 413, 422).forEach { status ->
            val bodies = mutableListOf<JSONObject>()
            val client = JudgeClient(endpoints, JsonPost { _, body ->
                bodies += JSONObject(body.toString())
                if (bodies.size == 1) throw ApiException(Route.JUDGE, status, ApiFailureReason.HTTP_STATUS)
                JSONObject().put("answers", sevenAnswers())
            }, { _, _ -> })

            assertEquals("status=$status", "casual", client.judge(snapshot(), "friend", enrichedContext()).trueIntent?.choice)
            assertEquals("status=$status", 2, bodies.size)
            assertTrue("status=$status", bodies.first().getJSONObject("state").has("background"))
            assertFalse("status=$status", bodies.last().getJSONObject("state").has("background"))
        }
    }

    @Test fun enriched_auth_timeout_rate_limit_and_size_failures_never_fall_back_plain() = runBlocking {
        data class Case(val status: Int?, val reason: ApiFailureReason)
        listOf(
            Case(401, ApiFailureReason.HTTP_STATUS),
            Case(403, ApiFailureReason.HTTP_STATUS),
            Case(400, ApiFailureReason.TIMEOUT),
            Case(408, ApiFailureReason.TIMEOUT),
            Case(429, ApiFailureReason.RATE_LIMITED),
            Case(422, ApiFailureReason.REQUEST_TOO_LARGE),
            Case(null, ApiFailureReason.REQUEST_TOO_LARGE),
            Case(200, ApiFailureReason.RESPONSE_TOO_LARGE)
        ).forEach { case ->
            var calls = 0
            val client = JudgeClient(endpoints, JsonPost { _, _ ->
                calls++
                throw ApiException(Route.JUDGE, case.status, case.reason)
            }, { _, _ -> })

            val result = client.judge(snapshot(), "friend", enrichedContext())

            assertEquals(case.toString(), 1, calls)
            assertEquals(case.toString(), "MODEL_REQUEST_FAILED", result.error)
        }
    }

    @Test fun enriched_rate_limit_stays_within_http_transport_three_attempt_cap() = runBlocking {
        val attempts = AtomicInteger()
        val http = CancellableJsonHttpClient(
            BlockingJsonCallFactory { _, _, _, _ ->
                object : BlockingJsonCall {
                    override fun execute(maxResponseBytes: Int): RawHttpResponse {
                        attempts.incrementAndGet()
                        return RawHttpResponse(429, byteArrayOf())
                    }
                    override fun disconnect() = Unit
                }
            },
            Dispatchers.IO,
            backoff = {}
        )
        val client = JudgeClient(endpoints, JsonPost { endpoint, body ->
            http.post(endpoint.url, endpoint.key, body, Route.JUDGE, endpoint.headers)
        }, { _, _ -> })

        val result = client.judge(snapshot(), "friend", enrichedContext())

        assertEquals("MODEL_REQUEST_FAILED", result.error)
        assertEquals(3, attempts.get())
    }

    @Test fun judge_cancellation_never_falls_back() = runBlocking {
        val context = enrichedContext()

        var cancellationCalls = 0
        val expected = CancellationException("cancel")
        val cancelled = JudgeClient(endpoints,
            JsonPost { _, _ -> cancellationCalls++; throw expected }, { _, _ -> })
        try {
            cancelled.judge(snapshot(), "friend", context)
            fail("expected cancellation")
        } catch (actual: CancellationException) {
            assertTrue(actual === expected)
        }
        assertEquals(1, cancellationCalls)
    }

    @Test fun draft_then_rank_preserves_order_and_stale_token_cannot_start_rank() = runBlocking {
        val calls = mutableListOf<String>()
        var current = true
        val post = JsonPost { _, body ->
            if (body.has("messages")) {
                calls += "draft"
                JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", "[\"A\",\"B\",\"C\"]"))))
            } else {
                calls += "rank"
                JSONObject().put("answers", JSONObject().put("best_reply", JSONObject().put(
                    "probabilities", JSONObject().put("reply_a", 0.2).put("reply_b", 0.7).put("reply_c", 0.1))))
            }
        }
        val gateway = ConversationModelGateway(
            ioDispatcher = Dispatchers.Unconfined,
            judgeClient = JudgeClient(endpoints, post, { _, _ -> }),
            replyClient = ReplyClient(endpoints, post = post),
            gateDispatcher = Dispatchers.Unconfined,
            isCurrent = { current }
        )
        val ranked = gateway.draftAndRank(request(), null)
        assertEquals(listOf("draft", "rank"), calls)
        assertEquals(listOf("B", "A", "C"), ranked.map { it.text })
        assertEquals(listOf(0.7, 0.2, 0.1), ranked.map { it.prob })

        calls.clear()
        val stalePost = JsonPost { _, body ->
            if (body.has("messages")) {
                calls += "draft"
                current = false
                JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", "[\"A\",\"B\",\"C\"]"))))
            } else {
                calls += "rank"
                JSONObject()
            }
        }
        val staleGateway = ConversationModelGateway(
            Dispatchers.Unconfined,
            JudgeClient(endpoints, stalePost, { _, _ -> }),
            ReplyClient(endpoints, post = stalePost),
            Dispatchers.Unconfined,
            isCurrent = { current }
        )
        current = true
        try {
            staleGateway.draftAndRank(request(), null)
            fail("expected stale cancellation")
        } catch (_: CancellationException) {
            // Expected.
        }
        assertEquals(listOf("draft"), calls)
    }

    @Test fun draft_cancellation_never_starts_rank() = runBlocking {
        var draftCalls = 0
        var rankCalls = 0
        val expected = CancellationException("cancel-after-draft")
        val post = JsonPost { _, body ->
            if (body.has("messages")) {
                draftCalls++
                currentCoroutineContext()[Job]!!.cancel(expected)
                JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", "[\"A\",\"B\",\"C\"]"))))
            } else {
                rankCalls++
                JSONObject()
            }
        }
        val gateway = ConversationModelGateway(
            Dispatchers.Unconfined,
            JudgeClient(endpoints, post, { _, _ -> }),
            ReplyClient(endpoints, post = post),
            Dispatchers.Unconfined
        )

        try {
            gateway.draftAndRank(request(), null)
            fail("expected cancellation")
        } catch (actual: CancellationException) {
            assertTrue(actual === expected)
        }
        assertEquals(1, draftCalls)
        assertEquals(0, rankCalls)
    }

    @Test fun judge_failure_exposes_only_fixed_safe_error() = runBlocking {
        val result = JudgeClient(endpoints, JsonPost { _, _ ->
            throw ApiException(Route.JUDGE, 401, ApiFailureReason.HTTP_STATUS)
        }, { _, _ -> }).judge(snapshot(), "friend")
        assertEquals("MODEL_REQUEST_FAILED", result.error)
        assertFalse(result.error.orEmpty().contains("401"))
    }

    @Test fun judge_bounds_all_context_sources_and_keeps_always_on_ahead_of_lower_priority_text() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        var body: JSONObject? = null
        val client = JudgeClient(endpoints, JsonPost { _, request ->
            body = JSONObject(request.toString())
            JSONObject().put("answers", sevenAnswers())
        }, { _, _ -> })
        val context = ChatContext(
            Contact(
                "c", "小王",
                relationship = "同事",
                notes = emoji.repeat(1_000) + "contact-tail",
                autoSummary = emoji.repeat(1_000) + "summary-tail"
            ),
            listOf(LogEntry("other", emoji.repeat(1_000) + "history-tail", 1L, "app")),
            listOf(
                Note("always", "常驻", "必须保留", alwaysOn = true),
                Note("hit", "命中", emoji.repeat(1_000) + "hit-tail")
            )
        )

        client.judge(snapshot(), emoji.repeat(512), context)

        val state = body!!.getJSONObject("state")
        val relationship = state.getJSONObject("chat").getString("relationship")
        val background = state.getString("background")
        val history = state.optJSONArray("history")
        var total = relationship.codePointCount(0, relationship.length) +
            background.codePointCount(0, background.length)
        if (history != null) for (index in 0 until history.length()) {
            val text = history.getJSONObject(index).getString("text")
            total += text.codePointCount(0, text.length)
        }
        assertTrue(total <= 1_500)
        assertTrue(background.contains("常驻: 必须保留"))
        assertFalse(background.contains("hit-tail"))
        assertFalse(background.contains("contact-tail"))
        assertFalse(history?.toString().orEmpty().contains("history-tail"))
        val finalContext = JSONObject(state.toString()).apply {
            getJSONObject("chat").remove("messages")
            getJSONObject("chat").remove("latest_from")
        }.toString()
        assertTrue(finalContext.codePointCount(0, finalContext.length) <= 1_500)
        assertTrue(com.jev.probe.pet.core.SafeTextBoundary.isWellFormed(finalContext))
    }

    @Test fun reply_prompt_bounds_relationship_and_current_messages_before_json_construction() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        var body: JSONObject? = null
        val client = ReplyClient(endpoints, post = JsonPost { _, request ->
            body = JSONObject(request.toString())
            JSONObject().put("choices", JSONArray().put(
                JSONObject().put("message", JSONObject().put("content", "[\"A\",\"B\",\"C\"]"))))
        })
        val snapshot = ChatSnapshot("A", (0 until 10).map {
            Msg("other", "current-$it" + emoji.repeat(2_001))
        })
        val context = ChatContext(
            Contact("c", "小王", notes = emoji.repeat(1_000) + "contact-tail"),
            listOf(LogEntry("other", emoji.repeat(1_000) + "history-tail", 1L, "app")),
            listOf(Note("always", "常驻", "必须保留", alwaysOn = true))
        )

        client.draft(snapshot, emoji.repeat(513) + "relationship-tail", context)

        val prompt = body!!.getJSONArray("messages").getJSONObject(1).getString("content")
        assertFalse(prompt.contains("relationship-tail"))
        assertFalse(prompt.contains("current-5"))
        assertTrue(prompt.contains("current-9"))
        assertTrue(prompt.contains("常驻: 必须保留"))
        assertFalse(prompt.contains("contact-tail"))
        assertFalse(prompt.contains("history-tail"))
        assertTrue(com.jev.probe.pet.core.SafeTextBoundary.isWellFormed(prompt))
        val finalContext = prompt.substringBefore("最近对话：")
        assertTrue(finalContext.codePointCount(0, finalContext.length) <= 1_500)
    }

    @Test fun judge_final_context_counts_json_labels_with_background_and_history_both_present() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        var body: JSONObject? = null
        val client = JudgeClient(endpoints, JsonPost { _, request ->
            body = JSONObject(request.toString())
            JSONObject().put("answers", sevenAnswers())
        }, { _, _ -> })
        val context = ChatContext(
            Contact("c", "小王", notes = "联系人备注"),
            listOf(LogEntry("other", emoji.repeat(2_000), 1L, "app")),
            listOf(Note("always", "常驻", "必须保留", alwaysOn = true))
        )

        client.judge(snapshot(), "friend", context)

        val state = body!!.getJSONObject("state")
        assertTrue(state.getString("background").contains("常驻: 必须保留"))
        assertTrue(state.getJSONArray("history").length() > 0)
        val finalContext = JSONObject(state.toString()).apply {
            getJSONObject("chat").remove("messages")
            getJSONObject("chat").remove("latest_from")
        }.toString()
        assertTrue(finalContext.codePointCount(0, finalContext.length) <= 1_500)
        assertTrue(com.jev.probe.pet.core.SafeTextBoundary.isWellFormed(finalContext))
    }

    @Test fun judge_real_nested_state_counts_one_hundred_history_entries_with_emoji() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        var body: JSONObject? = null
        val client = JudgeClient(endpoints, JsonPost { _, request ->
            body = JSONObject(request.toString())
            JSONObject().put("answers", sevenAnswers())
        }, { _, _ -> })
        val history = (0 until 100).map { index ->
            LogEntry(if (index % 2 == 0) "me" else "other", "h$index-${emoji.repeat(10)}", index.toLong(), "app")
        }

        client.judge(snapshot(), "friend", ChatContext(null, history, emptyList()))

        val actualContext = JSONObject(body!!.getJSONObject("state").toString()).apply {
            getJSONObject("chat").remove("messages")
            getJSONObject("chat").remove("latest_from")
        }.toString()
        assertTrue(actualContext.codePointCount(0, actualContext.length) <= 1_500)
        assertTrue(com.jev.probe.pet.core.SafeTextBoundary.isWellFormed(actualContext))
        assertTrue(actualContext.contains("h99-"))
        assertFalse(actualContext.contains("h0-"))
    }

    @Test fun reply_prompt_counts_every_history_speaker_prefix_and_newline_in_context_budget() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        var body: JSONObject? = null
        val client = ReplyClient(endpoints, contextHistoryCount = { 100 }, post = JsonPost { _, request ->
            body = JSONObject(request.toString())
            JSONObject().put("choices", JSONArray().put(
                JSONObject().put("message", JSONObject().put("content", "[\"A\",\"B\",\"C\"]"))))
        })
        val history = (0 until 100).map { index ->
            LogEntry(if (index % 2 == 0) "me" else "other", "h$index-${emoji.repeat(10)}", index.toLong(), "app")
        }

        client.draft(snapshot(), "friend", ChatContext(null, history, emptyList()))

        val prompt = body!!.getJSONArray("messages").getJSONObject(1).getString("content")
        val finalContext = prompt.substringBefore("最近对话：")
        assertTrue(finalContext.codePointCount(0, finalContext.length) <= 1_500)
        assertTrue(com.jev.probe.pet.core.SafeTextBoundary.isWellFormed(finalContext))
        assertTrue(finalContext.contains("h99-"))
        assertFalse(finalContext.contains("h0-"))
    }

    @Test fun rank_truncates_candidates_before_request_and_returns_the_same_bounded_identity() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        var body: JSONObject? = null
        val client = JudgeClient(endpoints, JsonPost { _, request ->
            body = JSONObject(request.toString())
            JSONObject().put("answers", JSONObject().put("best_reply", JSONObject().put(
                "probabilities", JSONObject().put("reply_a", 1.0))))
        }, { _, _ -> })

        val ranked = client.rank(
            snapshot(),
            "friend",
            listOf(emoji.repeat(161) + "tail", "B", "C")
        )

        val sent = body!!.getJSONObject("questions").getJSONObject("best_reply")
            .getJSONObject("criteria").getString("reply_a")
        assertEquals(160, sent.codePointCount(0, sent.length))
        assertFalse(sent.contains("tail"))
        assertEquals(sent, ranked.first().text)
    }

    private fun request(): AnalysisRequest {
        val snapshot = snapshot()
        return AnalysisRequest(
            AnalysisToken("conversation", 1, "request"),
            ChatSnapshotEnvelope("conversation", 1, "com.tencent.mm", snapshot, 1, 1),
            "friend"
        )
    }

    private fun snapshot() = ChatSnapshot("小王", listOf(Msg("other", "你好")))

    private fun enrichedContext() = ChatContext(
        Contact("c", "name", relationship = "friend"),
        emptyList(),
        emptyList()
    )

    private fun sevenAnswers() = JSONObject()
        .put("true_intent", choice("casual"))
        .put("danger_level", JSONObject().put("score", 4).put("confidence", 0.9)
            .put("legend", JSONObject().put("0", "low").put("9", "high")))
        .put("she_needs", choice("comfort"))
        .put("should_reply_now", JSONObject().put("noul", 0.8))
        .put("best_action", choice("reply"))
        .put("tension_resolved", JSONObject().put("noul", 0.6))
        .put("literal_question", JSONObject().put("noul", 0.7))

    private fun choice(value: String) = JSONObject()
        .put("choice", value)
        .put("confidence", 0.9)
        .put("probabilities", JSONObject().put(value, 0.9))
}
