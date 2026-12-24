package dev.kstep.tests

import dev.kstep.mcp.DrawingRunResponse
import dev.kstep.mcp.DrawingRunner
import dev.kstep.mcp.EntityStore
import dev.kstep.mcp.PmiReadResponse
import dev.kstep.mcp.PmiReader
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import dev.kstep.mcp.buildServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import kotlinx.serialization.json.jsonObject

/** ADR-0186 D2: each opt-in flag registers exactly its own tool family. */
@OptIn(ExperimentalMcpApi::class)
class McpToolFamiliesTest :
    StringSpec({
        val scripts = ScriptRunner { ScriptRunResponse(null) }
        val pmi = PmiReader { PmiReadResponse(null) }
        val drawing = DrawingRunner { DrawingRunResponse(null, null) }

        suspend fun toolsOf(server: Server) =
            run {
                val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
                server.createSession(serverTransport)
                val client = Client(clientInfo = Implementation(name = "families-test", version = "test"))
                client.connect(clientTransport)
                client.listTools().tools
            }

        "only the script runner: run_script without include_pmi, no read_pmi, no drawing" {
            val tools = toolsOf(buildServer(EntityStore(), scripts, null, null))
            val names = tools.map { it.name }
            names shouldContain "run_script"
            names shouldNotContain "read_pmi"
            names shouldNotContain "drawing"
            val props =
                tools
                    .single { it.name == "run_script" }
                    .inputSchema.properties!!
                    .jsonObject
            props.containsKey("include_pmi") shouldBe false
        }

        "only the PMI reader: just read_pmi" {
            val names = toolsOf(buildServer(EntityStore(), null, pmi, null)).map { it.name }
            names shouldContain "read_pmi"
            names shouldNotContain "run_script"
            names shouldNotContain "drawing"
        }

        "only the drawing runner: just drawing" {
            val names = toolsOf(buildServer(EntityStore(), null, null, drawing)).map { it.name }
            names shouldContain "drawing"
            names shouldNotContain "run_script"
            names shouldNotContain "read_pmi"
        }
    })
