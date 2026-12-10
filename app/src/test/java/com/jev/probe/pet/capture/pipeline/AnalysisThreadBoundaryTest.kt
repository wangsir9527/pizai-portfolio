package com.jev.probe.pet.capture.pipeline

import com.jev.probe.capture.pipeline.*
import com.jev.probe.core.Analysis
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.core.kb.ChatContext
import com.jev.probe.jev.JudgeClient
import com.jev.probe.jev.ReplyClient
import com.jev.probe.pet.integration.model.JsonPost
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class AnalysisThreadBoundaryTest {
    @Test fun context_provider_propagates_cancellation_from_suspend_builder() = runBlocking {
        val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val entered = CompletableDeferred<Unit>()
            val provider = KbAnalysisContextProvider(io) {
                entered.complete(Unit)
                awaitCancellation()
            }
            val job = launch { provider.build(sampleEnvelope()) }
            entered.await()
            job.cancel()
            job.join()
            assertTrue(job.isCancelled)
        } finally {
            io.close()
        }
    }

    @Test fun context_and_http_execute_on_io_while_updates_commit_on_main() = runBlocking {
        val main = Executors.newSingleThreadExecutor { Thread(it, "test-main") }.asCoroutineDispatcher()
        val io = Executors.newSingleThreadExecutor { Thread(it, "test-io") }.asCoroutineDispatcher()
        try {
            val threads = mutableListOf<String>()
            val finished = CompletableDeferred<Unit>()
            val envelope = ChatSnapshotEnvelope("conversation-1", 1, "com.tencent.mm", ChatSnapshot("小王", listOf(Msg("other", "甲"))), 7, 1)
            val endpoint = ModelEndpoint("https://example.invalid", "model", "key", emptyMap())
            val endpoints = ModelEndpointProvider { endpoint }
            val post = JsonPost { _, body ->
                threads.add(Thread.currentThread().name)
                if (body.has("messages")) {
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                        JSONObject().put("content", "[\"A\",\"B\",\"C\"]"))))
                } else {
                    JSONObject().put("answers", JSONObject().put("best_reply", JSONObject().put(
                        "probabilities", JSONObject().put("reply_a", 0.5).put("reply_b", 0.3).put("reply_c", 0.2))))
                }
            }
            val gateway = ConversationModelGateway(
                io,
                JudgeClient(endpoints, post),
                ReplyClient(endpoints, post = post),
                gateDispatcher = main,
                isCurrent = {
                    assertTrue(Thread.currentThread().name.startsWith("test-main"))
                    true
                }
            )
            val context = KbAnalysisContextProvider(io) {
                threads.add(Thread.currentThread().name)
                ChatContext(null, emptyList(), emptyList())
            }
            val coordinator = ConversationAnalysisCoordinator(
                this, main, gateway, context, RequestIdSource { "request-1" },
                object : ChatPipelineObserver {
                    override fun onAnalysis(update: AnalysisUpdate) {
                        threads.add(Thread.currentThread().name)
                        if (update is AnalysisUpdate.Finished) finished.complete(Unit)
                    }
                }
            )
            withContext(main) { coordinator.advanceTo(envelope); coordinator.analyze(envelope, "friend") }
            finished.await()
            assertTrue("threads=$threads", threads.count { it.startsWith("test-io") } == 4)
            assertTrue("threads=$threads", threads.count { it.startsWith("test-main") } >= 4)
            withContext(main) { coordinator.cancel() }
        } finally { main.close(); io.close() }
    }

    private fun sampleEnvelope() = ChatSnapshotEnvelope(
        "conversation-1",
        1,
        "com.tencent.mm",
        ChatSnapshot("小王", listOf(Msg("other", "甲"))),
        7,
        1
    )
}
