package dev.kstep.tests

import dev.kstep.cli.ImportWorkerSupervisor
import dev.kstep.cli.McpInterferenceRunner
import dev.kstep.mcp.tools.registerInterferenceTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private fun CallToolResult.allText(): String =
    content.joinToString("") { (it as? TextContent)?.text ?: "" } + structuredContent.toString()

private fun CallToolResult.value(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

/**
 * The MCP tool `interference` (ADR-0216) with the real runner and a real child process whose OCCT bridge is missing, so
 * it runs on every platform.
 */
@OptIn(ExperimentalMcpApi::class)
class McpInterferenceIntegrationTest :
    StringSpec({
        val workDir = Files.createTempDirectory("kstep-mcp-interference").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "without the OCCT bridge it is geometry_unavailable, and the script does not run".config(
            timeout = 180.seconds,
        ) {
            val marker = File(workDir, "marker.txt")
            File(workDir, "v.kstep.kts")
                .writeText("java.io.File(\"${marker.invariantSeparatorsPath}\").writeText(\"ran\")\n")
            val before = workDir.walkTopDown().map { it.path }.toSet()
            val runner =
                McpInterferenceRunner(
                    supervisorFactory = { timeout, stdout ->
                        ImportWorkerSupervisor(
                            timeout,
                            maxStdoutBytes = stdout,
                            start = { built ->
                                val at = built.indexOf("-cp")
                                val broken = "-Dkstep.occt.bridge.library=/nonexistent/libkstep-none"
                                ProcessBuilder(built.take(at) + SHORT_LIVED_JVM_ARGS + broken + built.drop(at)).start()
                            },
                        )
                    },
                )
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerInterferenceTool(server, runner, workDir.toPath())
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "interference-it", version = "test"))
            client.connect(clientTransport)
            val answer =
                client.callTool(
                    "interference",
                    mapOf("path" to "v.kstep.kts"),
                    options = RequestOptions(timeout = 160.seconds),
                )!!
            answer.isError shouldBe true
            answer.value("errorKind") shouldBe "geometry_unavailable"
            answer.value("code") shouldBe "KSTEP-X-004"
            answer.structuredContent!!["verdict"] shouldBe null
            for (folder in listOf(workDir.absolutePath, System.getProperty("user.home"), "/nonexistent")) {
                answer.allText() shouldNotContain folder
            }
            marker.exists() shouldBe false
            workDir.walkTopDown().map { it.path }.toSet() shouldBe before
        }
    })
