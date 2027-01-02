package dev.kstep.mcp.tools

import dev.kstep.core.io.PrivateFileException
import dev.kstep.mcp.ScriptRunRequest
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files

private class CountingRunner : ScriptRunner {
    var calls = 0

    override suspend fun run(request: ScriptRunRequest): ScriptRunResponse {
        calls++
        return ScriptRunResponse(null)
    }
}

@OptIn(ExperimentalMcpApi::class)
class NoRunDirectoryTest :
    StringSpec({
        val secret = "/secret/folder"
        listOf<IOException>(
            IOException("cannot create $secret"),
            PrivateFileException(PrivateFileException.Reason.NO_PERMISSION_MODEL),
        ).forEach { failure ->
            "run_script and set_parameters answer io_error without a path: ${failure::class.simpleName}" {
                val root = Files.createTempDirectory("mcp-no-run-dir").toRealPath()
                Files.writeString(root.resolve("a.kstep.kts"), "val x = 1\n")
                val runner = CountingRunner()
                val server =
                    Server(
                        serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                        options =
                            ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                    )
                registerRunScriptTool(server, runner, root, null) { throw failure }
                registerParameterTools(server, runner, root) { throw failure }
                val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
                server.createSession(serverTransport)
                val client = Client(clientInfo = Implementation(name = "test", version = "test"))
                client.connect(clientTransport)

                listOf(
                    "run_script" to mapOf("path" to "a.kstep.kts"),
                    "list_parameters" to mapOf("script" to "a.kstep.kts"),
                    "set_parameters" to mapOf("script" to "a.kstep.kts", "values" to mapOf("p.k" to 1.0)),
                ).forEach { (tool, arguments) ->
                    val result = client.callTool(tool, arguments)
                    val text = result.content.joinToString("") { (it as? TextContent)?.text ?: "" }
                    result.isError shouldBe true
                    val kind = result.structuredContent?.get("errorKind")
                    kind?.jsonPrimitive?.content shouldBe "io_error"
                    text shouldNotContain "secret"
                    text shouldNotContain root.fileName.toString()
                }
                runner.calls shouldBe 0
                client.close()
            }
        }
    })
