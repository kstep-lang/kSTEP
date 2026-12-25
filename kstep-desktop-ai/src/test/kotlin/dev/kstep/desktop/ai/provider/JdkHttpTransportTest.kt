package dev.kstep.desktop.ai.provider

import dev.kstep.desktop.ai.llm.FailureKind
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class JdkHttpTransportTest :
    FunSpec({
        val long = Duration.ofSeconds(60)

        fun send(
            uri: URI,
            maxBytes: Int = 1000,
            timeout: Duration = long,
            headers: Map<String, String> = mapOf("x-api-key" to FAKE_KEY),
        ) = JdkHttpTransport().send(uri, headers, "{\"a\":1}", timeout, maxBytes)

        fun failure(block: () -> Unit): AiTransportException = shouldThrow<AiTransportException> { block() }

        fun head(extra: String) = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n$extra\r\n\r\n".toByteArray()

        test("a normal answer is returned with status and body") {
            FakeAnthropicServer.answer(200, "hello").use { s ->
                val r = send(s.uri())
                r.status shouldBe 200
                r.body.decodeToString() shouldBe "hello"
                s.requests.single() shouldBe ("/v1/messages" to "{\"a\":1}")
                r.toString() shouldNotContain "hello"
            }
        }

        test("a redirect is not followed") {
            FakeAnthropicServer.answer(200, "secret target").use { second ->
                FakeAnthropicServer.answer(302, "", mapOf("Location" to second.uri().toString())).use { first ->
                    send(first.uri()).status shouldBe 302
                    first.requests.size shouldBe 1
                    second.requests.size shouldBe 0
                }
            }
        }

        test("the body of a non-2xx answer is dropped, even if it is larger than the cap") {
            FakeAnthropicServer.answer(401, "x".repeat(100_000)).use { s ->
                val r = send(s.uri(), maxBytes = 100)
                r.status shouldBe 401
                r.body.size shouldBe 0
            }
        }

        test("a declared length above the cap is refused") {
            RawSocketServer { socket, out ->
                out.write(head("Content-Length: 1000000"))
                out.flush()
                awaitClose(socket)
            }.use { s ->
                val e = failure { send(s.uri()) }
                e.kind shouldBe FailureKind.RESPONSE_TOO_LARGE
                e.httpStatus shouldBe 200
                e.cause shouldBe null
                s.sawClientClose() shouldBe true
            }
        }

        test("a chunked body above the cap is refused") {
            FakeAnthropicServer { ex ->
                ex.sendResponseHeaders(200, 0)
                repeat(100) { ex.responseBody.write(ByteArray(1024)) }
            }.use { s ->
                failure { send(s.uri()) }.kind shouldBe FailureKind.RESPONSE_TOO_LARGE
            }
        }

        test("a body of exactly the cap is accepted, one byte more is not") {
            FakeAnthropicServer.answer(200, "y".repeat(50_000)).use { s ->
                send(s.uri(), maxBytes = 50_000).body.size shouldBe 50_000
                failure { send(s.uri(), maxBytes = 49_999) }.kind shouldBe FailureKind.RESPONSE_TOO_LARGE
            }
        }

        test("a truncated body is unreachable, not a shorter answer") {
            RawSocketServer { _, out ->
                out.write(head("Content-Length: 100"))
                out.write("only ten b".toByteArray())
                out.flush()
            }.use { s ->
                failure { send(s.uri()) }.kind shouldBe FailureKind.UNREACHABLE
            }
        }

        test("a trickling body is bounded by the deadline of the whole exchange") {
            RawSocketServer { _, out ->
                out.write(head("Content-Length: 900"))
                out.flush()
                runCatching {
                    repeat(900) {
                        out.write('a'.code)
                        out.flush()
                        Thread.sleep(100)
                    }
                }.onFailure { clientClosed.countDown() }
            }.use { s ->
                val started = System.nanoTime()
                failure { send(s.uri(), timeout = Duration.ofSeconds(2)) }.kind shouldBe FailureKind.TIMEOUT
                (System.nanoTime() - started) / 1_000_000 shouldBeLessThan 30_000L
                s.sawClientClose() shouldBe true
            }
        }

        test("headers that never arrive are a timeout") {
            RawSocketServer { socket, _ -> awaitClose(socket) }.use { s ->
                failure { send(s.uri(), timeout = Duration.ofSeconds(2)) }.kind shouldBe FailureKind.TIMEOUT
                s.sawClientClose() shouldBe true
            }
        }

        test("a refused connection is unreachable") {
            val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
            val uri = URI("http", null, InetAddress.getLoopbackAddress().hostAddress, port, "/", null, null)
            failure { send(uri) }.kind shouldBe FailureKind.UNREACHABLE
        }

        test("an interrupt ends the call soon and closes the connection, also while the body is read") {
            listOf(false, true).forEach { withHeaders ->
                RawSocketServer { socket, out ->
                    if (withHeaders) {
                        out.write(head("Content-Length: 100"))
                        out.flush()
                    }
                    awaitClose(socket)
                }.use { s ->
                    val outcome = AtomicReference<Throwable?>()
                    val caller = thread { outcome.set(runCatching { send(s.uri()) }.exceptionOrNull()) }
                    s.requestRead.await()
                    Thread.sleep(200)
                    caller.interrupt()
                    caller.join(30_000)
                    caller.isAlive shouldBe false
                    (outcome.get() is InterruptedException) shouldBe true
                    s.sawClientClose() shouldBe true
                }
            }
        }

        test("an illegal header value never puts the key into message, cause or stack trace") {
            FakeAnthropicServer.answer(200, "no").use { s ->
                val e = failure { send(s.uri(), headers = mapOf("x-api-key" to "$FAKE_KEY\r\nx-evil: 1")) }
                e.kind shouldBe FailureKind.PROVIDER_ERROR
                e.cause shouldBe null
                e.stackTraceToString() shouldNotContain FAKE_KEY
                s.requests.size shouldBe 0
            }
        }
    })
