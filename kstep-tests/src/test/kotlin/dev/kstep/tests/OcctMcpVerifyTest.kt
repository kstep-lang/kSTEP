package dev.kstep.tests

import dev.kstep.cli.McpVerifyRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerVerifyTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.time.Duration.Companion.seconds

/** The MCP tool `verify` (ADR-0199) with real geometry. */
@OptIn(ExperimentalMcpApi::class)
class OcctMcpVerifyTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir =
            File("build/mcp-verify-occt-test")
                .apply {
                    deleteRecursively()
                    mkdirs()
                }.canonicalFile

        // Volume of the box: 6000 mm3.
        suspend fun verify(maximum: Double): CallToolResult {
            File(workDir, "v.kstep.kts").writeText(
                "val box = OcctKernel.makeBox(10.0, 20.0, 30.0)\nstepFile(fileName = \"v.step\") {\n" +
                    "requirement(\"R\", \"t\", shape = box) { volume() lessOrEqual $maximum }\n}\n",
            )
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerVerifyTool(server, McpVerifyRunner(), workDir.toPath())
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "verify-occt", version = "test"))
            client.connect(clientTransport)
            return client.callTool("verify", mapOf("path" to "v.kstep.kts"))!!
        }

        "a satisfied requirement passes".config(enabled = available, timeout = limit) {
            verify(7000.0).structuredContent!!["verdict"]!!.jsonPrimitive.content shouldBe "passed"
        }

        "a violated requirement is violated".config(enabled = available, timeout = limit) {
            verify(1.0).structuredContent!!["verdict"]!!.jsonPrimitive.content shouldBe "violated"
        }
    })
