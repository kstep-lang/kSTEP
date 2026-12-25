package dev.kstep.desktop.ai.provider

import dev.kstep.desktop.ai.extract.Extraction
import dev.kstep.desktop.ai.extract.ResponseExtractor
import dev.kstep.desktop.ai.keys.Secret
import dev.kstep.desktop.ai.llm.FailureKind
import dev.kstep.desktop.ai.llm.LlmReply
import dev.kstep.desktop.ai.llm.LlmRequest
import dev.kstep.desktop.ai.prompt.PromptBuilder
import dev.kstep.desktop.ai.repair.AiLimits
import dev.kstep.desktop.ai.repair.CandidateCompiler
import dev.kstep.desktop.ai.repair.CompileOutcome
import dev.kstep.desktop.ai.repair.RepairMachine
import dev.kstep.desktop.ai.repair.RepairSession
import dev.kstep.desktop.ai.repair.RepairState
import dev.kstep.desktop.ai.repair.Verdict
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.time.Duration

private fun client(
    transport: HttpTransport,
    modelId: String = "claude-sonnet-5",
) = AnthropicMessagesClient(
    ProviderCatalog.modelById(AiProvider.ANTHROPIC, modelId),
    Secret.fromEnv(FAKE_KEY),
    transport,
    AiLimits(),
)

private fun complete(
    transport: HttpTransport,
    request: LlmRequest = KoogFixtures.SIMPLE,
): LlmReply = runBlocking { client(transport).complete(request) }

private fun message(
    content: String,
    extra: String = "",
) = """{"type":"message","role":"assistant","content":$content$extra}"""

private const val TEXT = """[{"type":"text","text":"ok"}]"""

class AnthropicMessagesClientTest :
    FunSpec({
        test("a normal answer is decoded; request goes to the fixed https host with the key header") {
            val t = FakeTransport()
            val r = complete(t)
            r.shouldBeInstanceOf<LlmReply.Text>()
            (r as LlmReply.Text).text shouldBe "```kotlin\nval x = 1\n```"
            r.outputTokens shouldBe 7
            t.uri.toString() shouldBe "https://api.anthropic.com/v1/messages"
            t.headers shouldBe
                mapOf(
                    "x-api-key" to FAKE_KEY,
                    "anthropic-version" to "2026-10-21",
                    "content-type" to "application/json",
                )
            t.sent shouldNotContain FAKE_KEY
        }

        test("the request body equals the one Koog 1.3.0 sent, apart from the empty tool list") {
            listOf(
                Triple("sonnet-5", "claude-sonnet-5", KoogFixtures.SIMPLE),
                Triple("opus-5", "claude-opus-5", KoogFixtures.SIMPLE),
                Triple("haiku-4-5", "claude-haiku-4-5", KoogFixtures.SIMPLE),
                Triple("dialog", "claude-sonnet-5", KoogFixtures.DIALOG),
            ).forEach { (fixture, model, request) ->
                val t = FakeTransport()
                runBlocking { client(t, model).complete(request) }
                val recorded = Json.parseToJsonElement(KoogFixtures.load(fixture)).jsonObject
                recorded["tools"] shouldBe JsonArray(emptyList())
                Json.parseToJsonElement(t.sent) shouldBe JsonObject(recorded - "tools")
            }
        }

        test("Haiku is sent with its dated wire id, the settings id stays") {
            val haiku = ProviderCatalog.modelById(AiProvider.ANTHROPIC, "claude-haiku-4-5")
            haiku.id shouldBe "claude-haiku-4-5"
            haiku.apiId shouldBe "claude-haiku-4-5-20251001"
            ProviderCatalog.models(AiProvider.ANTHROPIC).filter { it != haiku }.all { it.apiId == it.id } shouldBe true
        }

        test("several text blocks are joined; thinking blocks and unknown fields are skipped") {
            val body =
                message(
                    """[{"type":"thinking","thinking":"","signature":"s"},{"type":"redacted_thinking","data":"d"},
                        {"type":"text","text":"a","citations":null},{"type":"text","text":"b","new_field":{"x":[1]}}]""",
                    ""","stop_reason":"something_new","usage":{"output_tokens":3,"new":true},"new_top":[1,2]""",
                )
            complete(FakeTransport(body = body)) shouldBe LlmReply.Text("a\nb", 3)
        }

        test("a missing or negative token count is null") {
            complete(FakeTransport(body = message(TEXT))) shouldBe LlmReply.Text("ok", null)
            complete(FakeTransport(body = message(TEXT, ""","usage":{"output_tokens":-5}"""))) shouldBe
                LlmReply.Text("ok", null)
            complete(FakeTransport(body = message(TEXT, ""","usage":{}"""))) shouldBe LlmReply.Text("ok", null)
        }

        test("status codes map to failure kinds without content, over the real transport too") {
            val leak = "{\"error\":\"$FAKE_KEY /Users/x/secret.txt\"}"
            listOf(
                302 to FailureKind.PROVIDER_ERROR,
                400 to FailureKind.PROVIDER_ERROR,
                401 to FailureKind.KEY_REJECTED,
                402 to FailureKind.PROVIDER_ERROR,
                403 to FailureKind.KEY_REJECTED,
                404 to FailureKind.PROVIDER_ERROR,
                413 to FailureKind.PROVIDER_ERROR,
                429 to FailureKind.RATE_LIMITED,
                500 to FailureKind.PROVIDER_ERROR,
                504 to FailureKind.PROVIDER_ERROR,
                529 to FailureKind.PROVIDER_ERROR,
            ).forEach { (status, kind) ->
                complete(FakeTransport(status, leak)) shouldBe LlmReply.Failed(kind, status)
                FakeAnthropicServer.answer(status, leak).use { s ->
                    val r = complete(LoopbackTransport(s.uri()))
                    r shouldBe LlmReply.Failed(kind, status)
                    r.toString() shouldNotContain FAKE_KEY
                    r.toString() shouldNotContain "/Users"
                }
            }
        }

        test("transport failures map to kinds; an unexpected exception is a provider error without its text") {
            listOf(FailureKind.TIMEOUT, FailureKind.UNREACHABLE).forEach {
                complete(FakeTransport(throwKind = it)) shouldBe LlmReply.Failed(it)
            }
            complete(FakeTransport(bodyBytes = ByteArray(300 * 1024) { 'a'.code.toByte() })) shouldBe
                LlmReply.Failed(FailureKind.RESPONSE_TOO_LARGE)
            val broken = HttpTransport { _, _, _, _, _ -> error("boom $FAKE_KEY") }
            complete(broken) shouldBe LlmReply.Failed(FailureKind.PROVIDER_ERROR)
        }

        test("hostile or unexpected answers are MALFORMED") {
            val tool = """{"type":"tool_use","id":"t","name":"run","input":{"cmd":"rm"}}"""
            val bodies =
                listOf(
                    "not json",
                    "",
                    "[]",
                    "[${message(TEXT)}]",
                    "null",
                    message("[$tool]"),
                    message("""[{"type":"text","text":"hi"},$tool]"""),
                    message(TEXT, ""","stop_reason":"tool_use""""),
                    "event: message_start\ndata: ${message(TEXT)}\n\n",
                    message("""[{"type":"text","text":"hi"},{"type":"server_tool_use"}]"""),
                    """{"type":"message","role":"user","content":$TEXT}""",
                    """{"type":"error","role":"assistant","content":$TEXT}""",
                    """{"role":"assistant","content":$TEXT}""",
                    message("null"),
                    message("\"ok\""),
                    message("""[{"type":"text"}]"""),
                    message("""[{"type":"text","text":null}]"""),
                    message("""[{"type":"text","text":5}]"""),
                    message("""[{"type":"text","text":["a"]}]"""),
                    message(TEXT, ""","usage":{"output_tokens":99999999999999999999}"""),
                    message(TEXT, ""","usage":[]"""),
                    "{type:message,role:assistant,content:[]}",
                )
            bodies.forEach {
                complete(FakeTransport(body = it)) shouldBe LlmReply.Failed(FailureKind.MALFORMED, 200)
            }
            val invalidUtf8 = message(TEXT).toByteArray().also { it[it.size - 8] = 0xFF.toByte() }
            complete(FakeTransport(bodyBytes = invalidUtf8)) shouldBe LlmReply.Failed(FailureKind.MALFORMED, 200)
        }

        test("an answer without text, such as a refusal, is MALFORMED") {
            listOf(
                message("[]", ""","stop_reason":"refusal""""),
                message("""[{"type":"thinking","thinking":"x"}]""", ""","stop_reason":"max_tokens""""),
                message("""[{"type":"text","text":"  "}]"""),
            ).forEach {
                complete(FakeTransport(body = it)) shouldBe LlmReply.Failed(FailureKind.MALFORMED)
            }
        }

        test("a very deeply nested unknown field does not overflow the stack") {
            val deep = "[".repeat(100_000) + "]".repeat(100_000)
            complete(FakeTransport(body = message(TEXT, ""","unknown":$deep"""))) shouldBe LlmReply.Text("ok", null)
            val objects = "{\"a\":".repeat(30_000) + "1" + "}".repeat(30_000)
            complete(FakeTransport(body = message(TEXT, ""","unknown":$objects"""))) shouldBe LlmReply.Text("ok", null)
        }

        test("a cut-off answer is passed on and the extractor refuses the open code block") {
            val body = message("""[{"type":"text","text":"```kotlin\nval x = "}]""", ""","stop_reason":"max_tokens"""")
            val r = complete(FakeTransport(body = body)) as LlmReply.Text
            ResponseExtractor.extract(r.text, AiLimits()).shouldBeInstanceOf<Extraction.Rejected>()
        }

        test("toString shows the host only") {
            client(FakeTransport()).toString() shouldBe "AnthropicMessagesClient(api.anthropic.com)"
        }

        test("cancelling while the answer hangs propagates the cancellation and closes the connection") {
            RawSocketServer { socket, _ -> awaitClose(socket) }.use { s ->
                var reply: LlmReply? = null
                var cancelled = false
                runBlocking {
                    val call =
                        async(Dispatchers.Default) {
                            try {
                                reply = client(LoopbackTransport(s.uri())).complete(KoogFixtures.SIMPLE)
                            } catch (e: CancellationException) {
                                cancelled = true
                                throw e
                            }
                        }
                    s.requestRead.await()
                    delay(200)
                    withTimeout(30_000) { call.cancelAndJoin() }
                }
                cancelled shouldBe true
                reply shouldBe null
                s.sawClientClose() shouldBe true
            }
        }

        test("a repair run with the real client against a local server ends in a proposal") {
            FakeAnthropicServer.answer(200, FakeTransport.OK_BODY).use { server ->
                session(server.uri()).use { s ->
                    runBlocking {
                        s.generate("make a box", "old", false)
                        withTimeout(60_000) { while (s.state.value !is RepairState.Proposal) delay(10) }
                    }
                    (s.state.value as RepairState.Proposal).verdict shouldBe Verdict.COMPILES
                    server.requests.single().first shouldBe "/v1/messages"
                }
            }
        }

        test("stopping a repair run with the real client aborts the request") {
            RawSocketServer { socket, _ -> awaitClose(socket) }.use { server ->
                session(server.uri()).use { s ->
                    s.generate("make a box", "old", false)
                    server.requestRead.await()
                    s.stop()
                    s.state.value shouldBe RepairState.Stopped
                    server.sawClientClose() shouldBe true
                }
            }
        }
    })

private fun session(server: URI): RepairSession {
    val limits = AiLimits()
    val transport = LoopbackTransport(server, JdkHttpTransport(Duration.ofSeconds(30)))
    return RepairSession(
        RepairMachine(limits, PromptBuilder(limits, "G")),
        limits,
        { client(transport) },
        CandidateCompiler { _, _ -> CompileOutcome.Ok },
        { true },
        CoroutineScope(Dispatchers.Default),
    )
}
