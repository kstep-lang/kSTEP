package dev.kstep.tests

import dev.kstep.cli.McpMeasureReader
import dev.kstep.cli.McpRenderRunner
import dev.kstep.cli.McpScriptRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerMeasureTool
import dev.kstep.mcp.tools.registerRenderTool
import dev.kstep.mcp.tools.registerRunScriptTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/**
 * `measure`, `render` and the measurements of `run_script` / `kstep export --measure` with a real OCCT (ADR-0188). The
 * class name carries `Occt` so the CI skip guard covers it. Negative cases for a missing bridge carry the marker.
 */
@OptIn(ExperimentalMcpApi::class)
class OcctMeasureRenderTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val root = Files.createTempDirectory("kstep-occt-measure-render").toRealPath()
        val runner = CliProcessRunner(root.toFile())

        fun copy(name: String) {
            requireNotNull(OcctMeasureRenderTest::class.java.getResourceAsStream("/$name")) { "missing /$name" }
                .use { Files.copy(it, root.resolve(name), StandardCopyOption.REPLACE_EXISTING) }
        }

        suspend fun client(): Client {
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerRunScriptTool(server, McpScriptRunner(), root)
            registerMeasureTool(server, McpMeasureReader(), root)
            registerRenderTool(server, McpRenderRunner(), root)
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "occt-measure-render", version = "test"))
            client.connect(clientTransport)
            return client
        }

        "kstep export --measure reports the volume of a box in the JSON report".config(
            enabled = available,
            timeout = limit,
        ) {
            copy("hello-box.kstep.kts")
            val result = runner.run("export", "hello-box.kstep.kts", "--out", "e.step", "--measure", "--output", "json")
            result.exitCode shouldBe 0
            val json =
                Json
                    .parseToJsonElement(
                        result.stdout
                            .trim()
                            .lines()
                            .last(),
                    ).jsonObject
            val totals = json["measurements"]!!.jsonObject["totals"]!!.jsonObject
            totals["volume"]!!.jsonPrimitive.double shouldBe (6000.0 plusOrMinus 1e-3)
        }

        "measure reads a written STEP file and agrees with the script's own measurement".config(
            enabled = available,
            timeout = limit,
        ) {
            copy("hello-box.kstep.kts")
            val dry =
                client().callTool("run_script", mapOf("path" to "hello-box.kstep.kts", "out" to "box-m.step"))!!
            dry.isError shouldBe null
            val measured = client().callTool("measure", mapOf("path" to "box-m.step"))!!
            measured.isError shouldBe null
            val parts = measured.structuredContent!!["parts"]!!.jsonArray
            (parts.isNotEmpty()) shouldBe true
            parts[0].jsonObject["volume"]!!.jsonPrimitive.double shouldBe (6000.0 plusOrMinus 1e-3)
            parts[0].jsonObject["area"]!!.jsonPrimitive.double shouldBe (2200.0 plusOrMinus 1e-3)
        }

        "run_script carries measurements in the structured content".config(enabled = available, timeout = limit) {
            copy("hello-box.kstep.kts")
            val result = client().callTool("run_script", mapOf("path" to "hello-box.kstep.kts"))!!
            result.isError shouldBe null
            val shapes = result.structuredContent!!["measurements"]!!.jsonObject["shapes"]!!.jsonArray
            shapes[0].jsonObject["volume"]!!.jsonPrimitive.double shouldBe (6000.0 plusOrMinus 1e-3)
        }

        "render returns an inline PNG for a box script".config(enabled = available, timeout = limit) {
            copy("hello-box.kstep.kts")
            val result =
                client().callTool(
                    "render",
                    mapOf(
                        "path" to "hello-box.kstep.kts",
                        "width" to 320,
                        "height" to 240,
                    ),
                )!!
            result.isError shouldBe null
            val image = result.content.filterIsInstance<ImageContent>().single()
            image.mimeType shouldBe "image/png"
            val bytes = Base64.getDecoder().decode(image.data)
            bytes.copyOfRange(1, 4).toString(Charsets.US_ASCII) shouldBe "PNG"
        }

        "render writes an SVG file with out".config(enabled = available, timeout = limit) {
            copy("hello-box.kstep.kts")
            val result =
                client().callTool(
                    "render",
                    mapOf("path" to "hello-box.kstep.kts", "format" to "svg", "out" to "box-view.svg"),
                )!!
            result.isError shouldBe null
            Files.readString(root.resolve("box-view.svg")).contains("<svg") shouldBe true
        }

        "render of a script without geometry reports geometry_unavailable and draws no card".config(
            enabled = available,
            timeout = limit,
        ) {
            copy("hello-assembly.kstep.kts")
            val result = client().callTool("render", mapOf("path" to "hello-assembly.kstep.kts"))!!
            result.isError shouldBe true
            result.structuredContent!!["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_unavailable"
        }

        "measure reports geometry unavailable fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = limit,
        ) {
            copy("export-golden-box.step")
            val result = client().callTool("measure", mapOf("path" to "export-golden-box.step"))!!
            result.isError shouldBe true
            result.structuredContent!!["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_unavailable"
        }

        "render reports geometry unavailable fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = limit,
        ) {
            copy("hello-box.kstep.kts")
            val result = client().callTool("render", mapOf("path" to "hello-box.kstep.kts"))!!
            result.isError shouldBe true
        }
    })
