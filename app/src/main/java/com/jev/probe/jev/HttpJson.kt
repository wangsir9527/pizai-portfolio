package com.jev.probe.jev

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val HTTP_TRANSPORT_DISPATCHER: CoroutineDispatcher =
    Dispatchers.IO.limitedParallelism(4)

object Route {
    const val JUDGE = "判断接口"
    const val REPLY = "回复接口"
}

enum class ApiFailureReason {
    HTTP_STATUS,
    RATE_LIMITED,
    TIMEOUT,
    DNS,
    CONNECTION,
    TLS,
    IO,
    EMPTY_RESPONSE,
    INVALID_RESPONSE,
    REQUEST_TOO_LARGE,
    RESPONSE_TOO_LARGE,
    UNEXPECTED
}

class ApiException(
    val route: String,
    val status: Int?,
    val reason: ApiFailureReason
) : RuntimeException("$route failed status=${status ?: "none"} reason=${reason.name}")

internal class RawHttpResponse(val status: Int, val bodyUtf8: ByteArray)

internal interface BlockingJsonCall {
    fun execute(maxResponseBytes: Int): RawHttpResponse
    fun disconnect()
}

internal fun interface BlockingJsonCallFactory {
    fun open(
        url: String,
        key: String,
        bodyUtf8: ByteArray,
        headers: Map<String, String>
    ): BlockingJsonCall
}

internal class ResponseTooLargeException : IOException()

internal class HttpUrlConnectionCall(
    private val connection: HttpURLConnection,
    private val bodyUtf8: ByteArray,
    key: String,
    headers: Map<String, String>
) : BlockingJsonCall {
    private val disconnected = AtomicBoolean()

    init {
        connection.requestMethod = "POST"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.doOutput = true
        connection.instanceFollowRedirects = false
        connection.setFixedLengthStreamingMode(bodyUtf8.size)
        connection.setRequestProperty("Authorization", "Bearer $key")
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
    }

    override fun execute(maxResponseBytes: Int): RawHttpResponse {
        connection.outputStream.use { it.write(bodyUtf8) }
        val status = connection.responseCode
        if (status !in 200..299) return RawHttpResponse(status, byteArrayOf())
        val response = connection.inputStream.use { stream ->
            val output = ByteArrayOutputStream(minOf(maxResponseBytes, BUFFER_SIZE))
            val buffer = ByteArray(minOf(BUFFER_SIZE, maxResponseBytes + 1))
            var total = 0
            while (total <= maxResponseBytes) {
                val count = stream.read(buffer, 0, minOf(buffer.size, maxResponseBytes + 1 - total))
                if (count < 0) break
                output.write(buffer, 0, count)
                total += count
            }
            if (total > maxResponseBytes) throw ResponseTooLargeException()
            output.toByteArray()
        }
        return RawHttpResponse(status, response)
    }

    override fun disconnect() {
        if (disconnected.compareAndSet(false, true)) connection.disconnect()
    }

    object Factory : BlockingJsonCallFactory {
        override fun open(
            url: String,
            key: String,
            bodyUtf8: ByteArray,
            headers: Map<String, String>
        ): BlockingJsonCall = HttpUrlConnectionCall(
            URL(url).openConnection() as HttpURLConnection,
            bodyUtf8,
            key,
            headers
        )
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 40_000
        private const val BUFFER_SIZE = 8 * 1024
    }
}

internal class CancellableJsonHttpClient(
    private val calls: BlockingJsonCallFactory,
    private val ioDispatcher: CoroutineDispatcher = HTTP_TRANSPORT_DISPATCHER,
    private val backoff: suspend (Long) -> Unit = { delay(it) },
    private val maxResponseBytes: Int = 1 * 1024 * 1024
) {
    init { require(maxResponseBytes > 0) }

    suspend fun post(
        url: String,
        key: String,
        body: JSONObject,
        route: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): JSONObject {
        val requestBody = body.toString().toByteArray(Charsets.UTF_8)
        if (requestBody.size > MAX_REQUEST_BYTES) {
            throw ApiException(route, null, ApiFailureReason.REQUEST_TOO_LARGE)
        }
        var lastFailure = ApiException(route, null, ApiFailureReason.UNEXPECTED)
        repeat(MAX_ATTEMPTS) { zeroBasedAttempt ->
            currentCoroutineContext().ensureActive()
            val call = try {
                calls.open(url, key, requestBody, extraHeaders)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = ApiException(route, null, transportReason(error))
                lastFailure = failure
                if (!failure.retryable() || zeroBasedAttempt == MAX_ATTEMPTS - 1) throw failure
                backoff(backoffMillis(zeroBasedAttempt))
                return@repeat
            }
            val response = try {
                executeAttempt(call)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = ApiException(route, null, transportReason(error))
                lastFailure = failure
                if (!failure.retryable() || zeroBasedAttempt == MAX_ATTEMPTS - 1) throw failure
                backoff(backoffMillis(zeroBasedAttempt))
                return@repeat
            }
            currentCoroutineContext().ensureActive()
            val failure = classifyStatus(route, response.status)
            if (failure != null) {
                lastFailure = failure
                if (!failure.retryable() || zeroBasedAttempt == MAX_ATTEMPTS - 1) throw failure
                backoff(backoffMillis(zeroBasedAttempt))
                return@repeat
            }
            try {
                val parsed = parseSuccess(route, response)
                currentCoroutineContext().ensureActive()
                return parsed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiException) {
                lastFailure = failure
                if (!failure.retryable() || zeroBasedAttempt == MAX_ATTEMPTS - 1) throw failure
                backoff(backoffMillis(zeroBasedAttempt))
            }
        }
        throw lastFailure
    }

    private suspend fun executeAttempt(call: BlockingJsonCall): RawHttpResponse {
        val disconnected = AtomicBoolean()
        fun disconnectOnce() {
            if (disconnected.compareAndSet(false, true)) runCatching { call.disconnect() }
        }
        val cancellationHook = Job(currentCoroutineContext()[Job])
        val registration = cancellationHook.invokeOnCompletion { cause ->
            if (cause is CancellationException) disconnectOnce()
        }
        return try {
            runInterruptible(ioDispatcher) { call.execute(maxResponseBytes) }
        } finally {
            registration.dispose()
            cancellationHook.complete()
            disconnectOnce()
        }
    }

    private fun parseSuccess(route: String, response: RawHttpResponse): JSONObject {
        if (response.bodyUtf8.size > maxResponseBytes)
            throw ApiException(route, response.status, ApiFailureReason.RESPONSE_TOO_LARGE)
        if (response.bodyUtf8.isEmpty())
            throw ApiException(route, response.status, ApiFailureReason.EMPTY_RESPONSE)
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(response.bodyUtf8))
                .toString()
        } catch (_: Exception) {
            throw ApiException(route, response.status, ApiFailureReason.INVALID_RESPONSE)
        }
        if (text.isBlank()) throw ApiException(route, response.status, ApiFailureReason.EMPTY_RESPONSE)
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            throw ApiException(route, response.status, ApiFailureReason.INVALID_RESPONSE)
        }
    }

    private fun classifyStatus(route: String, status: Int): ApiException? = when {
        status in 200..299 -> null
        status == 408 -> ApiException(route, status, ApiFailureReason.TIMEOUT)
        status == 429 || status == 529 -> ApiException(route, status, ApiFailureReason.RATE_LIMITED)
        else -> ApiException(route, status, ApiFailureReason.HTTP_STATUS)
    }

    private fun ApiException.retryable(): Boolean = when (reason) {
        ApiFailureReason.RATE_LIMITED,
        ApiFailureReason.TIMEOUT,
        ApiFailureReason.DNS,
        ApiFailureReason.CONNECTION,
        ApiFailureReason.TLS,
        ApiFailureReason.IO,
        ApiFailureReason.EMPTY_RESPONSE,
        ApiFailureReason.INVALID_RESPONSE -> true
        ApiFailureReason.HTTP_STATUS -> status != null && status in 500..599
        ApiFailureReason.REQUEST_TOO_LARGE,
        ApiFailureReason.RESPONSE_TOO_LARGE,
        ApiFailureReason.UNEXPECTED -> false
    }

    private fun transportReason(error: Throwable): ApiFailureReason = when (error) {
        is ResponseTooLargeException -> ApiFailureReason.RESPONSE_TOO_LARGE
        is SocketTimeoutException -> ApiFailureReason.TIMEOUT
        is UnknownHostException -> ApiFailureReason.DNS
        is ConnectException -> ApiFailureReason.CONNECTION
        is SSLException -> ApiFailureReason.TLS
        is IOException -> ApiFailureReason.IO
        else -> ApiFailureReason.UNEXPECTED
    }

    private fun backoffMillis(zeroBasedAttempt: Int): Long = if (zeroBasedAttempt == 0) 1_000L else 2_000L

    companion object {
        private const val MAX_ATTEMPTS = 3
        private const val MAX_REQUEST_BYTES = 64 * 1024
    }
}

object HttpJson {
    private val client = CancellableJsonHttpClient(HttpUrlConnectionCall.Factory)

    suspend fun post(
        url: String,
        key: String,
        body: JSONObject,
        route: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): JSONObject = client.post(url, key, body, route, extraHeaders)

    fun headersFor(url: String): Map<String, String> =
        if (url.contains("openrouter.ai", ignoreCase = true))
            mapOf("HTTP-Referer" to "https://jev-assistant.local", "X-Title" to "Jev Assistant")
        else emptyMap()
}
