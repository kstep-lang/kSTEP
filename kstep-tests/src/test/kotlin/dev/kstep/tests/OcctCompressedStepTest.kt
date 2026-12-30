package dev.kstep.tests

import dev.kstep.cli.McpDrawingRunner
import dev.kstep.cli.McpMeasureReader
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.tools.registerDrawingTool
import dev.kstep.mcp.tools.registerMeasureTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val SCRIPT =
    """stepFile(fileName = "x.step") {
    part("A", "a") { result(OcctKernel.makeBox(20.0, 30.0, 40.0)) }
    export { step("packed.stpZ"); stl("box.stl") }
}
"""

// the header names the written file and the time; both differ between two runs
private fun neutral(step: ByteArray): String =
    String(step, Charsets.UTF_8).replace(Regex("FILE_NAME\\('[^']*',\\s*'[^']*'"), "FILE_NAME('n','t'")

/** Compressed STEP files (ADR-0241) with real OCCT: written by `export`, read by import, drawing and the MCP tools. */
@OptIn(ExperimentalMcpApi::class)
class OcctCompressedStepTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 240.seconds
        val dir = Files.createTempDirectory("kstep-compressed-occt").toFile().canonicalFile
        val runner = CliProcessRunner(dir)

        afterSpec { dir.deleteRecursively() }

        fun json(text: String): JsonObject = Json.parseToJsonElement(text.trim()).jsonObject

        fun exportBoth() {
            if (File(dir, "box.stpZ").exists()) return
            File(dir, "s.kstep.kts").writeText(SCRIPT)
            runner.run("export", "s.kstep.kts", "--out", "box.step").exitCode shouldBe 0
            runner.run("export", "s.kstep.kts", "--out", "box.stpZ").exitCode shouldBe 0
        }

        "export writes .stpZ as one archive entry with the content of the .step export".config(
            enabled = available,
            timeout = limit,
        ) {
            exportBoth()
            val packed = File(dir, "box.stpZ").readBytes()
            packed.copyOfRange(0, 2).toString(Charsets.US_ASCII) shouldBe "PK"
            val content = StepContainer.decompress(packed)
            neutral(content) shouldBe neutral(File(dir, "box.step").readBytes())
        }

        "import, import --validate and drawing give the same as for the .step file".config(
            enabled = available,
            timeout = limit,
        ) {
            exportBoth()

            fun imported(name: String): JsonObject {
                val result = runner.run("import", name, "--validate", "--output", "json")
                result.exitCode shouldBe 0
                return json(result.stdout)
            }
            val plain = imported("box.step")
            val packed = imported("box.stpZ")
            packed["parts"] shouldBe plain["parts"]
            packed["validation"] shouldBe plain["validation"]

            for (name in listOf("box.step", "box.stpZ")) {
                val out = name.replace('.', '-') + ".svg"
                runner.run("drawing", name, "--out", out, timeoutSeconds = 180).exitCode shouldBe 0
            }
            File(dir, "box-stpZ.svg").readText() shouldBe File(dir, "box-step.svg").readText()
        }

        "a declared .stpZ target is written by --all-targets with its compressed length".config(
            enabled = available,
            timeout = limit,
        ) {
            File(dir, "s.kstep.kts").writeText(SCRIPT)
            val result = runner.run("export", "s.kstep.kts", "--all-targets", "--output", "json")
            result.exitCode shouldBe 0
            val step = json(result.stdout)["targets"]!!.jsonArray.first().jsonObject
            step["byteLength"]!!.jsonPrimitive.int shouldBe File(dir, "packed.stpZ").length().toInt()
            StepContainer
                .decompress(File(dir, "packed.stpZ").readBytes())
                .copyOfRange(0, 13)
                .toString(Charsets.US_ASCII) shouldBe "ISO-10303-21;"
        }

        "the MCP tools measure and drawing read a .stpZ file".config(enabled = available, timeout = limit) {
            exportBoth()

            suspend fun call(
                tool: String,
                path: String,
            ): CallToolResult {
                val server =
                    Server(
                        serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                    )
                registerMeasureTool(server, McpMeasureReader(), dir.toPath())
                registerDrawingTool(server, McpDrawingRunner(), dir.toPath())
                val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
                server.createSession(serverTransport)
                val client = Client(clientInfo = Implementation(name = "compressed-test", version = "test"))
                client.connect(clientTransport)
                return client.callTool(tool, mapOf("path" to path), options = RequestOptions(timeout = limit))!!
            }

            val plain = call("measure", "box.step")
            val packed = call("measure", "box.stpZ")
            packed.isError shouldBe null
            packed.structuredContent!!["totals"] shouldBe plain.structuredContent!!["totals"]
            packed.structuredContent!!["totals"]!!.jsonObject["volume"].toString() shouldContain "24000"

            val drawn = call("drawing", "box.stpZ")
            drawn.isError shouldBe null
        }
    })
