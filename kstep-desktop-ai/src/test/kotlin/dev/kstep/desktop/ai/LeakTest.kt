package dev.kstep.desktop.ai

import dev.kstep.desktop.ai.keys.KEY
import dev.kstep.desktop.ai.keys.Secret
import dev.kstep.desktop.ai.llm.FailureKind
import dev.kstep.desktop.ai.llm.LlmMessage
import dev.kstep.desktop.ai.llm.LlmRequest
import dev.kstep.desktop.ai.provider.AiProvider
import dev.kstep.desktop.ai.provider.AnthropicMessagesClient
import dev.kstep.desktop.ai.provider.ContentBlock
import dev.kstep.desktop.ai.provider.FakeAnthropicServer
import dev.kstep.desktop.ai.provider.FakeTransport
import dev.kstep.desktop.ai.provider.HttpTransport
import dev.kstep.desktop.ai.provider.LoopbackTransport
import dev.kstep.desktop.ai.provider.MessagesRequest
import dev.kstep.desktop.ai.provider.MessagesResponse
import dev.kstep.desktop.ai.provider.ProviderCatalog
import dev.kstep.desktop.ai.provider.TextBlock
import dev.kstep.desktop.ai.provider.TransportResponse
import dev.kstep.desktop.ai.provider.WireMessage
import dev.kstep.desktop.ai.repair.AiLimits
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.PrintStream

private const val PROMPT_MARKER = "PROMPT-MARKER-7731"
private const val SCRIPT_MARKER = "SCRIPT-MARKER-9912"

/** Runs with the DEBUG default of the test task and the levels Main sets (see build.gradle.kts). */
class LeakTest :
    FunSpec({
        test("a full run with failures leaves neither key, prompt nor script in the output or any toString") {
            val buf = ByteArrayOutputStream()
            val oldOut = System.out
            val oldErr = System.err
            val shown = StringBuilder()
            System.setOut(PrintStream(buf, true))
            System.setErr(PrintStream(buf, true))
            try {
                val req =
                    LlmRequest("sys", listOf(LlmMessage(LlmMessage.Role.USER, "$PROMPT_MARKER $SCRIPT_MARKER")), 8192)
                val model = ProviderCatalog.defaultModel(AiProvider.ANTHROPIC)

                fun run(t: HttpTransport) {
                    val c = AnthropicMessagesClient(model, Secret.fromEnv(KEY), t, AiLimits())
                    val reply = runBlocking { c.complete(req) }
                    shown.appendLine(c).appendLine(reply)
                }

                listOf(
                    FakeTransport(),
                    FakeTransport(401, "{\"error\":\"$KEY\"}"),
                    FakeTransport(500, "boom $PROMPT_MARKER"),
                    FakeTransport(throwKind = FailureKind.UNREACHABLE),
                    FakeTransport(body = "garbage $SCRIPT_MARKER"),
                ).forEach(::run)

                // the real transport, against a local server
                listOf(200 to FakeTransport.OK_BODY, 401 to "{\"error\":\"$KEY\"}", 200 to "garbage $KEY")
                    .forEach { (status, body) ->
                        FakeAnthropicServer.answer(status, body).use { run(LoopbackTransport(it.uri())) }
                    }
                // an illegal key makes the JDK quote the header value in its own exception
                FakeAnthropicServer.answer(200, FakeTransport.OK_BODY).use { server ->
                    val c =
                        AnthropicMessagesClient(
                            model,
                            Secret.fromEnv("$KEY\nbroken"),
                            LoopbackTransport(server.uri()),
                            AiLimits(),
                        )
                    shown.appendLine(runBlocking { c.complete(req) })
                }

                val text = listOf(TextBlock(text = PROMPT_MARKER))
                shown
                    .appendLine(
                        MessagesRequest("m", 1, system = text, messages = listOf(WireMessage("user", text))),
                    ).appendLine(
                        MessagesResponse("message", "assistant", listOf(ContentBlock("text", SCRIPT_MARKER))),
                    ).appendLine(text.single())
                    .appendLine(TransportResponse(200, "$PROMPT_MARKER$KEY".toByteArray()))
            } finally {
                System.setOut(oldOut)
                System.setErr(oldErr)
            }
            listOf(buf.toString(), shown.toString()).forEach {
                it shouldNotContain KEY
                it shouldNotContain "PROMPT-MARKER"
                it shouldNotContain "SCRIPT-MARKER"
            }
            AiLogging.QUIET_PROPERTIES.keys.all { System.getProperty(it) != null } shouldBe true
        }
    })
