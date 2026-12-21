package dev.kstep.tests

import dev.kstep.cli.McpPmiReader
import dev.kstep.cli.McpScriptRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerReadPmiTool
import dev.kstep.mcp.tools.registerRunScriptTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalMcpApi::class)
private suspend fun connect(server: Server): Client {
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "occt-mcp-pmi-test", version = "test"))
    client.connect(clientTransport)
    return client
}

/** The pmi object of `kstep import --output json` has partIndex 0 for a single part; the MCP result has null. */
private fun JsonObject.withoutPartIndex(): JsonObject =
    buildJsonObject {
        for ((key, value) in this@withoutPartIndex) {
            if (key == "items") {
                put(
                    key,
                    kotlinx.serialization.json.JsonArray(
                        value.jsonArray.map { item ->
                            JsonObject(item.jsonObject + ("partIndex" to (JsonNull as JsonElement)))
                        },
                    ),
                )
            } else {
                put(key, value)
            }
        }
    }

/**
 * PMI over MCP with real OCCT (ADR-0164 wave 6h): a script runs in the real worker, `run_script include_pmi` and
 * `read_pmi` give the same JSON as `kstep import --output json` of the written file. The class name carries `Occt` so the
 * CI skip guard covers it; no case skips on purpose, so no case needs a skip marker.
 */
@OptIn(ExperimentalMcpApi::class)
class OcctMcpPmiTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val root = Files.createTempDirectory("kstep-occt-mcp-pmi").toRealPath()
        val runner = CliProcessRunner(root.toFile())

        fun copyFixture(name: String) {
            requireNotNull(OcctMcpPmiTest::class.java.getResourceAsStream("/$name")) { "missing /$name" }
                .use { Files.copy(it, root.resolve(name), StandardCopyOption.REPLACE_EXISTING) }
        }

        suspend fun client(): Client {
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            val reader = McpPmiReader()
            registerRunScriptTool(server, McpScriptRunner(), root, reader)
            registerReadPmiTool(server, reader, root)
            return connect(server)
        }

        fun cliPmi(step: String): JsonObject {
            val result = runner.run("import", step, "--output", "json")
            result.exitCode shouldBe 0
            return Json.parseToJsonElement(result.stdout.trim()).jsonObject["pmi"]!!.jsonObject
        }

        fun CallToolResult.pmiBlock(): JsonObject = structuredContent!!["pmi"]!!.jsonObject

        "run_script include_pmi reports the PMI of a dry run, equal to kstep import of the same script".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("export-pmi-mcp-all.kstep.kts")
            val dry =
                client().callTool(
                    "run_script",
                    mapOf(
                        "path" to "export-pmi-mcp-all.kstep.kts",
                        "include_pmi" to true,
                    ),
                )!!
            dry.isError shouldBe null
            val block = dry.pmiBlock()
            block["status"]!!.jsonPrimitive.content shouldBe "read"
            block["items"]!!.jsonArray shouldHaveSize 10
            block["unrecognised"]!!.jsonPrimitive.content shouldBe "0"
            block["truncated"]!!.jsonPrimitive.content shouldBe "false"
            val kept =
                client().callTool(
                    "run_script",
                    mapOf("path" to "export-pmi-mcp-all.kstep.kts", "out" to "kept.step", "include_pmi" to true),
                )!!
            kept.isError shouldBe null
            kept.pmiBlock() shouldBe block
            Files.exists(root.resolve("kept.step")) shouldBe true
            // the same JSON as the CLI gives for the written file (apart from the part index, which the MCP does not know)
            kept.pmiBlock() shouldBe cliPmi("kept.step").withoutPartIndex()
        }

        "read_pmi on the written file gives the JSON of run_script include_pmi and of kstep import".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("export-pmi-mcp-all.kstep.kts")
            val c = client()
            val ran =
                c.callTool(
                    "run_script",
                    mapOf("path" to "export-pmi-mcp-all.kstep.kts", "out" to "again.step", "include_pmi" to true),
                )!!
            ran.isError shouldBe null
            val read = c.callTool("read_pmi", mapOf("path" to "again.step"))!!
            read.isError shouldBe null
            read.structuredContent shouldBe ran.pmiBlock()
            read.structuredContent shouldBe cliPmi("again.step").withoutPartIndex()
        }

        "a file written without PMI reads as read with no items".config(enabled = available, timeout = 180.seconds) {
            copyFixture("export-sketch-handbuilt.kstep.kts")
            val c = client()
            // a sketch-only script has no OCCT geometry and no PMI; its STEP file is still a valid input
            val ran =
                c.callTool(
                    "run_script",
                    mapOf("path" to "export-sketch-handbuilt.kstep.kts", "out" to "nopmi.step", "include_pmi" to true),
                )!!
            ran.isError shouldBe null
            ran.pmiBlock()["status"]!!.jsonPrimitive.content shouldBe "read"
            ran.pmiBlock()["items"]!!.jsonArray shouldHaveSize 0
            File(root.toFile(), "nopmi.step").exists() shouldBe true
        }
    })
