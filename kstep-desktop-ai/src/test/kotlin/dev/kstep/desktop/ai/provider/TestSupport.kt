package dev.kstep.desktop.ai.provider

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kstep.desktop.ai.llm.FailureKind
import dev.kstep.desktop.ai.llm.LlmMessage
import dev.kstep.desktop.ai.llm.LlmRequest
import kotlinx.serialization.json.JsonPrimitive
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// Test helpers. No test ever talks to the real API: servers listen on the loopback address only.

const val FAKE_KEY = "sk-ant-TEST-0000000000000000000000"

/** The requests of the recorded fixtures `anthropic/koog-1.3.0-request-*.json`. */
object KoogFixtures {
    val SIMPLE =
        LlmRequest(
            "You write kSTEP scripts.",
            listOf(LlmMessage(LlmMessage.Role.USER, "make a box")),
            8192,
        )

    val DIALOG =
        LlmRequest(
            "Du schreibst kSTEP-Skripte für Körper.",
            listOf(
                LlmMessage(LlmMessage.Role.USER, "Bitte ein Gehäuse \"Ölwanne\" bauen 🚗\nmit Deckel"),
                LlmMessage(LlmMessage.Role.ASSISTANT, "```kotlin\nval name = \"Ölwanne\"\n```"),
                LlmMessage(LlmMessage.Role.USER, "Größer, bitte – ß, \\ und 🛠️"),
            ),
            8192,
        )

    fun load(name: String): String =
        checkNotNull(KoogFixtures::class.java.getResource("/anthropic/koog-1.3.0-request-$name.json")) {
            "fixture $name"
        }.readText()
}

class FakeTransport(
    private val status: Int = 200,
    private val body: String = OK_BODY,
    private val throwKind: FailureKind? = null,
    private val bodyBytes: ByteArray? = null,
) : HttpTransport {
    var uri: URI? = null
    var headers: Map<String, String> = emptyMap()
    var sent: String = ""
    var calls = 0

    override fun send(
        uri: URI,
        headers: Map<String, String>,
        bodyJson: String,
        timeout: Duration,
        maxBytes: Int,
    ): TransportResponse {
        calls++
        this.uri = uri
        this.headers = headers
        sent = bodyJson
        throwKind?.let { throw AiTransportException(it) }
        val b = bodyBytes ?: body.toByteArray()
        if (b.size > maxBytes) throw AiTransportException(FailureKind.RESPONSE_TOO_LARGE)
        return TransportResponse(status, b)
    }

    companion object {
        fun okBody(text: String) =
            """{"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-5",
                "content":[{"type":"text","text":${JsonPrimitive(text)}}],
                "stop_reason":"end_turn","usage":{"input_tokens":3,"output_tokens":7}}"""

        val OK_BODY = okBody("```kotlin\nval x = 1\n```")
    }
}

/** A JDK [HttpServer] on the loopback address; [handler] answers every request. */
class FakeAnthropicServer(
    private val handler: (HttpExchange) -> Unit,
) : AutoCloseable {
    val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val port: Int get() = server.address.port

    init {
        server.executor = pool
        server.createContext("/") { ex ->
            requests += ex.requestURI.path to ex.requestBody.readBytes().decodeToString()
            try {
                handler(ex)
            } finally {
                ex.close()
            }
        }
        server.start()
    }

    fun uri(path: String = "/v1/messages"): URI =
        URI("http", null, InetAddress.getLoopbackAddress().hostAddress, port, path, null, null)

    override fun close() {
        server.stop(0)
        pool.shutdownNow()
    }

    companion object {
        fun answer(
            status: Int,
            body: String,
            headers: Map<String, String> = emptyMap(),
        ) = FakeAnthropicServer { ex -> reply(ex, status, body, headers) }

        fun reply(
            ex: HttpExchange,
            status: Int,
            body: String,
            headers: Map<String, String> = emptyMap(),
        ) {
            headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
        }
    }
}

/**
 * For answers a well-behaved server cannot give (truncated, trickling, hanging). Reads one request per connection and
 * hands the socket to [respond]. [clientClosed] is counted down when [awaitClose] sees the client close the connection.
 */
class RawSocketServer(
    private val respond: RawSocketServer.(Socket, OutputStream) -> Unit,
) : AutoCloseable {
    private val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    private val sockets = CopyOnWriteArrayList<Socket>()
    val requestRead = CountDownLatch(1)
    val clientClosed = CountDownLatch(1)

    fun uri(): URI =
        URI("http", null, InetAddress.getLoopbackAddress().hostAddress, server.localPort, "/v1/messages", null, null)

    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                sockets += socket
                thread(isDaemon = true) {
                    runCatching {
                        readRequest(socket.getInputStream())
                        requestRead.countDown()
                        respond(socket, socket.getOutputStream())
                    }
                    runCatching { socket.close() }
                }
            }
        }
    }

    private fun readRequest(input: InputStream) {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            check(b >= 0) { "request ended early" }
            head.append(b.toChar())
        }
        val length =
            Regex("(?i)content-length:\\s*(\\d+)")
                .find(head)
                ?.groupValues
                ?.get(1)
                ?.toInt() ?: 0
        input.readNBytes(length)
    }

    /** Blocks until the client closes (or resets) the connection. */
    fun awaitClose(socket: Socket) {
        runCatching { while (socket.getInputStream().read() >= 0) Unit }
        clientClosed.countDown()
    }

    fun sawClientClose(): Boolean = clientClosed.await(30, TimeUnit.SECONDS)

    override fun close() {
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
    }
}

/**
 * Sends what the production code wants to send to a local server instead, through the real [JdkHttpTransport]. It first
 * insists on the exact production address. There is deliberately no switch for host or scheme in production code.
 */
class LoopbackTransport(
    private val target: URI,
    private val inner: HttpTransport = JdkHttpTransport(),
) : HttpTransport {
    override fun send(
        uri: URI,
        headers: Map<String, String>,
        bodyJson: String,
        timeout: Duration,
        maxBytes: Int,
    ): TransportResponse {
        check(uri.toString() == "https://api.anthropic.com/v1/messages") { "unexpected address" }
        return inner.send(target, headers, bodyJson, timeout, maxBytes)
    }
}
