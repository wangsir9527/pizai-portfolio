package com.jev.probe.jev

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.concurrent.thread

class HttpJsonTest {
    @Test fun cancellation_disconnects_the_active_attempt_exactly_once_and_propagates() = runBlocking {
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val call = FakeCall {
            entered.countDown()
            released.await()
            RawHttpResponse(200, "{}".toByteArray())
        }.also { it.onDisconnect = { released.countDown() } }
        val backoffCalls = AtomicInteger()
        val client = CancellableJsonHttpClient(
            factoryOf(call),
            Dispatchers.IO,
            backoff = { backoffCalls.incrementAndGet() }
        )

        var observed: CancellationException? = null
        val request = async(Dispatchers.Default) {
            try {
                client.post("https://example.invalid", "secret", JSONObject(), Route.JUDGE)
            } catch (cancelled: CancellationException) {
                observed = cancelled
                throw cancelled
            }
        }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        val expected = CancellationException("caller-cancelled")
        request.cancel(expected)
        val actual = try {
            withTimeout(1_000) { request.await() }
            fail("expected cancellation")
            error("unreachable")
        } catch (cancelled: CancellationException) {
            cancelled
        }

        assertOriginalCancellation(expected, observed)
        assertOriginalCancellation(expected, actual)
        assertEquals(1, call.disconnects.get())
        assertEquals(1, call.executes.get())
        assertEquals(0, backoffCalls.get())
    }

    @Test fun cancellation_during_backoff_never_opens_another_attempt() = runBlocking {
        val backoffEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val opens = AtomicInteger()
        val backoffCalls = AtomicInteger()
        val client = CancellableJsonHttpClient(
            calls = BlockingJsonCallFactory { _, _, _, _ ->
                opens.incrementAndGet()
                FakeCall { RawHttpResponse(500, byteArrayOf()) }
            },
            ioDispatcher = Dispatchers.IO,
            backoff = {
                backoffCalls.incrementAndGet()
                backoffEntered.complete(Unit)
                awaitCancellation()
            }
        )
        var observed: CancellationException? = null
        val request = async(Dispatchers.Default) {
            try {
                client.post("https://example.invalid", "secret", JSONObject(), Route.JUDGE)
            } catch (cancelled: CancellationException) {
                observed = cancelled
                throw cancelled
            }
        }
        withTimeout(1_000) { backoffEntered.await() }
        val expected = CancellationException("cancel-during-backoff")
        request.cancel(expected)
        val actual = try {
            withTimeout(1_000) { request.await() }
            fail("expected cancellation")
            error("unreachable")
        } catch (cancelled: CancellationException) {
            cancelled
        }
        assertOriginalCancellation(expected, observed)
        assertOriginalCancellation(expected, actual)
        assertEquals(1, opens.get())
        assertEquals(1, backoffCalls.get())
    }

    @Test fun default_transport_dispatcher_bounds_actual_blocking_executes_across_clients() = runBlocking {
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val firstFourEntered = CountDownLatch(4)
        val overflowEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val factory = BlockingJsonCallFactory { _, _, _, _ ->
            FakeCall {
                val now = active.incrementAndGet()
                maxActive.updateAndGet { previous -> maxOf(previous, now) }
                if (now > 4) overflowEntered.countDown()
                firstFourEntered.countDown()
                try {
                    release.await()
                    RawHttpResponse(200, "{}".toByteArray())
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        val clients = listOf(
            CancellableJsonHttpClient(factory, backoff = {}),
            CancellableJsonHttpClient(factory, backoff = {})
        )
        val requests = List(12) { index ->
            async(Dispatchers.Default) {
                clients[index % clients.size].post(
                    "https://example.invalid", "k", JSONObject(), Route.JUDGE)
            }
        }
        try {
            assertTrue(firstFourEntered.await(1, TimeUnit.SECONDS))
            assertFalse("actual blocking concurrency exceeded four", overflowEntered.await(300, TimeUnit.MILLISECONDS))
            assertTrue(maxActive.get() <= 4)
        } finally {
            release.countDown()
            withTimeout(2_000) { requests.awaitAll() }
        }
    }

    @Test fun normal_completion_racing_cancellation_never_disconnects_twice() = runBlocking {
        repeat(100) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val call = FakeCall {
                entered.countDown()
                release.await()
                RawHttpResponse(200, "{}".toByteArray())
            }
            val request = async(Dispatchers.Default) {
                client(factoryOf(call)).post("https://example.invalid", "k", JSONObject(), Route.JUDGE)
            }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            release.countDown()
            request.cancel()
            request.cancelAndJoin()
            assertEquals(1, call.disconnects.get())
        }
    }

    @Test fun successful_bytes_cannot_return_after_parent_is_cancelled_during_attempt() = runBlocking {
        lateinit var requestJob: Job
        val call = FakeCall {
            requestJob.cancel(CancellationException("cancel-at-return"))
            RawHttpResponse(200, "{}".toByteArray())
        }
        val request = async(Dispatchers.Default) {
            requestJob = kotlinx.coroutines.currentCoroutineContext()[Job]!!
            client(factoryOf(call)).post("https://example.invalid", "k", JSONObject(), Route.JUDGE)
        }
        withTimeout(1_000) { request.join() }
        assertTrue(request.isCancelled)
        assertEquals(1, call.disconnects.get())
    }

    @Test fun disconnect_failure_never_overrides_success_or_cancellation() = runBlocking {
        val success = FakeCall { RawHttpResponse(200, "{}".toByteArray()) }
        success.disconnectFailure = IOException("secret disconnect failure")
        assertEquals(0, client(factoryOf(success)).post("https://example.invalid", "k", JSONObject(), Route.JUDGE).length())

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = FakeCall {
            entered.countDown()
            release.await()
            RawHttpResponse(200, "{}".toByteArray())
        }.also {
            it.onDisconnect = { release.countDown() }
            it.disconnectFailure = IOException("secret disconnect failure")
        }
        val request = async(Dispatchers.Default) {
            client(factoryOf(cancelled)).post("https://example.invalid", "k", JSONObject(), Route.JUDGE)
        }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        request.cancel(CancellationException("original"))
        withTimeout(1_000) { request.join() }
        assertTrue(request.isCancelled)
        assertEquals(1, cancelled.disconnects.get())
    }

    @Test fun status_retry_matrix_is_explicit_for_informational_redirect_timeout_rate_limit_and_server_errors() = runBlocking {
        data class Case(val status: Int, val attempts: Int, val reason: ApiFailureReason, val backoffs: List<Long>)
        val cases = listOf(
            Case(100, 1, ApiFailureReason.HTTP_STATUS, emptyList()),
            Case(302, 1, ApiFailureReason.HTTP_STATUS, emptyList()),
            Case(401, 1, ApiFailureReason.HTTP_STATUS, emptyList()),
            Case(408, 3, ApiFailureReason.TIMEOUT, listOf(1_000, 2_000)),
            Case(429, 3, ApiFailureReason.RATE_LIMITED, listOf(1_000, 2_000)),
            Case(529, 3, ApiFailureReason.RATE_LIMITED, listOf(1_000, 2_000)),
            Case(500, 3, ApiFailureReason.HTTP_STATUS, listOf(1_000, 2_000))
        )
        cases.forEach { case ->
            val calls = mutableListOf<FakeCall>()
            val delays = mutableListOf<Long>()
            val client = CancellableJsonHttpClient(
                calls = BlockingJsonCallFactory { _, _, _, _ ->
                    FakeCall { RawHttpResponse(case.status, byteArrayOf()) }.also(calls::add)
                },
                ioDispatcher = Dispatchers.IO,
                backoff = delays::add
            )
            val error = failure { client.post("https://example.invalid", "secret", JSONObject(), Route.JUDGE) }
            assertEquals("status=${case.status}", case.status, error.status)
            assertEquals("status=${case.status}", case.reason, error.reason)
            assertEquals("status=${case.status}", case.attempts, calls.size)
            assertEquals("status=${case.status}", case.backoffs, delays)
            assertTrue(calls.all { it.disconnects.get() == 1 })
        }
    }

    @Test fun transport_empty_invalid_and_size_failures_map_to_safe_reasons() = runBlocking {
        val transport = listOf(
            SocketTimeoutException("secret") to ApiFailureReason.TIMEOUT,
            UnknownHostException("secret") to ApiFailureReason.DNS,
            java.net.ConnectException("secret") to ApiFailureReason.CONNECTION,
            SSLException("secret") to ApiFailureReason.TLS,
            IOException("secret") to ApiFailureReason.IO
        )
        transport.forEach { (transportError, reason) ->
            var attempts = 0
            val client = client(BlockingJsonCallFactory { _, _, _, _ ->
                FakeCall { attempts++; throw transportError }
            })
            assertEquals(reason, failure { client.post("https://example.invalid", "k", JSONObject(), Route.REPLY) }.reason)
            assertEquals(3, attempts)
        }

        assertFailure(byteArrayOf(), ApiFailureReason.EMPTY_RESPONSE, attempts = 3)
        assertFailure("not-json".toByteArray(), ApiFailureReason.INVALID_RESPONSE, attempts = 3)
        assertFailure(byteArrayOf(0xC3.toByte()), ApiFailureReason.INVALID_RESPONSE, attempts = 3)
        assertEquals(1, client(factoryOf(FakeCall { RawHttpResponse(200, "{\"a\":1}".toByteArray()) }), maxBytes = 7)
            .post("https://example.invalid", "k", JSONObject(), Route.REPLY).getInt("a"))
        assertFailure("{\"a\":1}x".toByteArray(), ApiFailureReason.RESPONSE_TOO_LARGE, attempts = 1, maxBytes = 7)
    }

    @Test fun request_body_utf8_limit_is_checked_before_transport_is_opened() = runBlocking {
        val emoji = "\uD83D\uDE3C"
        val opens = AtomicInteger()
        val client = client(BlockingJsonCallFactory { _, _, _, _ ->
            opens.incrementAndGet()
            FakeCall { RawHttpResponse(200, "{}".toByteArray()) }
        })

        client.post(
            "https://example.invalid",
            "k",
            JSONObject().put("x", emoji.repeat(16_382)),
            Route.REPLY
        )
        assertEquals(1, opens.get())

        val error = failure {
            client.post(
                "https://example.invalid",
                "k",
                JSONObject().put("x", emoji.repeat(16_383)),
                Route.REPLY
            )
        }
        assertEquals("REQUEST_TOO_LARGE", error.reason.name)
        assertEquals(1, opens.get())
    }

    @Test fun api_exception_never_contains_response_body_or_transport_message() = runBlocking {
        val sentinels = listOf("Bearer secret-123", "https://internal.example", "聊天正文")
        val statusError = failure {
            client(factoryOf(FakeCall { RawHttpResponse(401, byteArrayOf()) }))
                .post("https://example.invalid", "secret", JSONObject(), Route.JUDGE)
        }
        val transportError = failure {
            client(factoryOf(FakeCall { throw IOException(sentinels.joinToString()) }))
                .post("https://example.invalid", "secret", JSONObject(), Route.JUDGE)
        }
        listOf(statusError, transportError).forEach { error ->
            sentinels.forEach { sentinel ->
                assertFalse(error.message.orEmpty().contains(sentinel))
                assertFalse(error.toString().contains(sentinel))
            }
        }
    }

    @Test fun fatal_vm_and_linkage_errors_are_never_normalized_or_retried() = runBlocking {
        val fatal = LinkageError("fatal")
        val call = FakeCall { throw fatal }
        try {
            client(factoryOf(call)).post("https://example.invalid", "k", JSONObject(), Route.JUDGE)
            fail("expected fatal error")
        } catch (actual: LinkageError) {
            assertEquals("fatal", actual.message)
        }
        assertEquals(1, call.executes.get())
        assertEquals(1, call.disconnects.get())
    }

    @Test fun production_call_disables_redirects_and_never_reads_non_success_body() {
        val connection = FakeConnection(302, successBody = "ignored", errorBody = "Bearer secret")
        val call = HttpUrlConnectionCall(connection, "{}".toByteArray(), "secret", emptyMap())
        val response = call.execute(1024)
        assertFalse(connection.instanceFollowRedirects)
        assertEquals(0, response.bodyUtf8.size)
        assertEquals(0, connection.inputReads.get())
        assertEquals(0, connection.errorReads.get())
    }

    @Test fun production_call_streams_exact_limit_and_rejects_one_extra_byte() {
        val exact = "{\"a\":1}".toByteArray()
        val exactCall = HttpUrlConnectionCall(
            FakeConnection(200, String(exact), "ignored"), byteArrayOf(), "secret", emptyMap())
        assertArrayEquals(exact, exactCall.execute(exact.size).bodyUtf8)

        val oversized = exact + 'x'.code.toByte()
        val oversizedCall = HttpUrlConnectionCall(
            FakeConnection(200, String(oversized), "ignored"), byteArrayOf(), "secret", emptyMap())
        try {
            oversizedCall.execute(exact.size)
            fail("expected ResponseTooLargeException")
        } catch (_: ResponseTooLargeException) {
            // The production stream reader must inspect max + 1 bytes.
        }
    }

    @Test fun real_socket_is_closed_promptly_when_response_wait_is_cancelled() = runBlocking {
        ServerSocket(0).use { server ->
            val bodyRead = CountDownLatch(1)
            val sawEof = AtomicBoolean(false)
            val serverThread = thread(isDaemon = true, name = "http-cancel-server") {
                server.accept().use { socket ->
                    socket.soTimeout = 2_000
                    val input = socket.getInputStream()
                    var contentLength = 0
                    while (true) {
                        val line = readAsciiLine(input)
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true))
                            contentLength = line.substringAfter(':').trim().toInt()
                    }
                    var remaining = contentLength
                    while (remaining > 0 && input.read() >= 0) remaining--
                    if (remaining > 0) return@thread
                    bodyRead.countDown()
                    sawEof.set(runCatching { input.read() == -1 }.getOrDefault(false))
                }
            }
            val request = async(Dispatchers.Default) {
                CancellableJsonHttpClient(HttpUrlConnectionCall.Factory)
                    .post("http://127.0.0.1:${server.localPort}/hang", "dummy", JSONObject().put("dummy", true), Route.JUDGE)
            }
            assertTrue(bodyRead.await(2, TimeUnit.SECONDS))
            request.cancel()
            withTimeout(2_000) { request.join() }
            serverThread.join(2_000)
            assertFalse(serverThread.isAlive)
            assertTrue(sawEof.get())
        }
    }

    private fun client(factory: BlockingJsonCallFactory, maxBytes: Int = 1024) =
        CancellableJsonHttpClient(factory, Dispatchers.IO, backoff = {}, maxResponseBytes = maxBytes)

    private fun factoryOf(call: FakeCall) = BlockingJsonCallFactory { _, _, _, _ -> call }

    private suspend fun failure(block: suspend () -> Unit): ApiException = try {
        block()
        fail("expected ApiException")
        error("unreachable")
    } catch (error: ApiException) {
        error
    }

    private suspend fun assertFailure(bytes: ByteArray, reason: ApiFailureReason, attempts: Int, maxBytes: Int = 1024) {
        var actualAttempts = 0
        val error = failure {
            client(BlockingJsonCallFactory { _, _, _, _ ->
                FakeCall { actualAttempts++; RawHttpResponse(200, bytes) }
            }, maxBytes).post("https://example.invalid", "k", JSONObject(), Route.REPLY)
        }
        assertEquals(reason, error.reason)
        assertEquals(attempts, actualAttempts)
    }

    private fun assertOriginalCancellation(
        expected: CancellationException,
        actual: CancellationException?
    ) {
        assertEquals(expected.message, actual?.message)
        assertTrue("original cancellation identity was lost",
            generateSequence(actual as Throwable?) { it.cause }.any { it === expected })
    }

    private class FakeCall(private val result: () -> RawHttpResponse) : BlockingJsonCall {
        val executes = AtomicInteger()
        val disconnects = AtomicInteger()
        var onDisconnect: () -> Unit = {}
        var disconnectFailure: Exception? = null
        override fun execute(maxResponseBytes: Int): RawHttpResponse {
            executes.incrementAndGet()
            return result()
        }
        override fun disconnect() {
            disconnects.incrementAndGet()
            onDisconnect()
            disconnectFailure?.let { throw it }
        }
    }

    private class FakeConnection(
        private val code: Int,
        successBody: String,
        errorBody: String
    ) : HttpURLConnection(URL("http://localhost")) {
        val inputReads = AtomicInteger()
        val errorReads = AtomicInteger()
        private val success = successBody.toByteArray()
        private val error = errorBody.toByteArray()
        private val request = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = request
        override fun getResponseCode() = code
        override fun getInputStream() = ByteArrayInputStream(success).also { inputReads.incrementAndGet() }
        override fun getErrorStream() = ByteArrayInputStream(error).also { errorReads.incrementAndGet() }
    }

    private fun readAsciiLine(input: java.io.InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0 || value == '\n'.code) break
            if (value != '\r'.code) bytes.write(value)
        }
        return bytes.toString(Charsets.US_ASCII.name())
    }
}
