package dev.kstep.desktop.ai.provider

import dev.kstep.desktop.ai.llm.FailureKind
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class TransportResponse(
    val status: Int,
    val body: ByteArray,
) {
    // never prints the body
    override fun toString(): String = "TransportResponse(status=$status, ${body.size} bytes)"
}

/** The failure of one call. The message is a fixed text: never a response body, header or key (ADR-0056). */
class AiTransportException(
    val kind: FailureKind,
    val httpStatus: Int? = null,
) : RuntimeException("AI request failed: $kind")

fun interface HttpTransport {
    /** Blocking; one POST. Redirects are never followed. */
    fun send(
        uri: URI,
        headers: Map<String, String>,
        bodyJson: String,
        timeout: Duration,
        maxBytes: Int,
    ): TransportResponse
}

/**
 * The production transport on the JDK client: no redirects, one deadline for the whole exchange (headers and body), a
 * byte cap on the response, the body of a non-2xx answer is never read, no logging of any value (ADR-0056, ADR-0195).
 */
class JdkHttpTransport(
    connectTimeout: Duration = Duration.ofSeconds(15),
) : HttpTransport {
    private val client: HttpClient =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connectTimeout)
            .build()

    override fun send(
        uri: URI,
        headers: Map<String, String>,
        bodyJson: String,
        timeout: Duration,
        maxBytes: Int,
    ): TransportResponse {
        val request = request(uri, headers, bodyJson, timeout)
        // `cancel` aborts the exchange only on the future that sendAsync itself returned, not on a derived one.
        val future =
            client.sendAsync(request) { info ->
                CappedBodySubscriber(
                    status = info.statusCode(),
                    declaredLength = info.headers().firstValueAsLong("content-length").orElse(-1L),
                    maxBytes = maxBytes,
                )
            }
        try {
            // HttpRequest.timeout ends with the response headers; this one also bounds a trickling body.
            val response = future.get(timeout.toNanos(), TimeUnit.NANOSECONDS)
            return TransportResponse(response.statusCode(), response.body())
        } catch (_: TimeoutException) {
            throw AiTransportException(FailureKind.TIMEOUT)
        } catch (e: ExecutionException) {
            throw translate(e)
        } finally {
            // covers the deadline, an interrupt of the caller and every failure
            if (!future.isDone) future.cancel(true)
        }
    }

    private fun request(
        uri: URI,
        headers: Map<String, String>,
        bodyJson: String,
        timeout: Duration,
    ): HttpRequest =
        try {
            val builder =
                HttpRequest
                    .newBuilder(uri)
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(bodyJson))
            headers.forEach { (k, v) -> builder.header(k, v) }
            builder.build()
        } catch (_: IllegalArgumentException) {
            // the JDK's message quotes the header value, i.e. possibly the key: it is dropped, also as cause
            throw AiTransportException(FailureKind.PROVIDER_ERROR)
        }

    /** A new exception without cause, so that nothing of the JDK's messages travels on. */
    private fun translate(e: ExecutionException): AiTransportException {
        val chain = generateSequence(e.cause) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
        val own = chain.filterIsInstance<AiTransportException>().firstOrNull()
        return when {
            own != null -> AiTransportException(own.kind, own.httpStatus)
            chain.any { it is HttpTimeoutException } -> AiTransportException(FailureKind.TIMEOUT)
            else -> AiTransportException(FailureKind.UNREACHABLE)
        }
    }

    private companion object {
        const val MAX_CAUSE_DEPTH = 8
    }
}

/**
 * Collects at most [maxBytes] bytes, one chunk at a time. A non-2xx answer is cancelled at once and yields an empty
 * body, so that error texts never reach the memory of the application.
 */
private class CappedBodySubscriber(
    private val status: Int,
    private val declaredLength: Long,
    private val maxBytes: Int,
) : HttpResponse.BodySubscriber<ByteArray> {
    private val result = CompletableFuture<ByteArray>()
    private val out = ByteArrayOutputStream()
    private var subscription: Flow.Subscription? = null

    override fun getBody(): CompletionStage<ByteArray> = result

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        when {
            status !in 200..299 -> {
                result.complete(ByteArray(0))
                subscription.cancel()
            }
            declaredLength > maxBytes -> tooLarge()
            else -> subscription.request(1)
        }
    }

    override fun onNext(item: List<ByteBuffer>) {
        if (result.isDone) return
        for (buffer in item) {
            if (buffer.remaining() > maxBytes - out.size()) {
                tooLarge()
                return
            }
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            out.writeBytes(bytes)
        }
        subscription?.request(1)
    }

    override fun onError(throwable: Throwable) {
        result.completeExceptionally(throwable)
    }

    override fun onComplete() {
        result.complete(out.toByteArray())
    }

    private fun tooLarge() {
        result.completeExceptionally(AiTransportException(FailureKind.RESPONSE_TOO_LARGE, status))
        subscription?.cancel()
    }
}
