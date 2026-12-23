package dev.kstep.tests

import dev.kstep.cli.McpDrawingRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerDrawingTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalMcpApi::class)
private suspend fun connectDrawing(server: Server): Client {
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "occt-mcp-drawing-test", version = "test"))
    client.connect(clientTransport)
    return client
}

/**
 * The MCP tool `drawing` with real OCCT and the real child processes (ADR-0168): a script and a STEP file, inline and
 * with out, views and projection. The class name carries `Occt` so the CI skip guard covers it; the one case that runs
 * without OCCT carries the skip marker in its name.
 */
@OptIn(ExperimentalMcpApi::class)
class OcctMcpDrawingTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val root = Files.createTempDirectory("kstep-occt-mcp-drawing").toRealPath()

        fun copyFixture(name: String) {
            requireNotNull(OcctMcpDrawingTest::class.java.getResourceAsStream("/$name")) { "missing /$name" }
                .use { Files.copy(it, root.resolve(name), StandardCopyOption.REPLACE_EXISTING) }
        }

        suspend fun client(): Client {
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerDrawingTool(server, McpDrawingRunner(), root)
            return connectDrawing(server)
        }

        fun CallToolResult.views() =
            structuredContent!!["views"]!!.jsonArray.map { it.jsonObject["view"]!!.jsonPrimitive.content }

        "drawing tool writes svg for a script".config(enabled = available, timeout = 180.seconds) {
            copyFixture("drawing-blind-hole.kstep.kts")
            val result =
                client().callTool(
                    "drawing",
                    mapOf("path" to "drawing-blind-hole.kstep.kts", "out" to "script.svg"),
                )!!
            result.isError shouldBe null
            result.views().take(3) shouldBe listOf("front", "top", "side")
            val text = Files.readString(root.resolve("script.svg"))
            text shouldContain "<svg"
            result.structuredContent!!["bytes"]!!.jsonPrimitive.content shouldBe
                Files.size(root.resolve("script.svg")).toString()
        }

        "drawing tool writes svg for a step file".config(enabled = available, timeout = 180.seconds) {
            copyFixture("export-golden-box.step")
            val result =
                client().callTool("drawing", mapOf("path" to "export-golden-box.step", "out" to "step.svg"))!!
            result.isError shouldBe null
            result.structuredContent!!["instances"]!!.jsonPrimitive.content shouldBe "1"
            Files.readString(root.resolve("step.svg")) shouldContain "<svg"
        }

        "drawing tool returns a small drawing inline and equal to the file written with out".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("export-golden-box.step")
            val c = client()
            val inline = c.callTool("drawing", mapOf("path" to "export-golden-box.step", "views" to listOf("front")))!!
            val size =
                inline.structuredContent!!["bytes"]!!
                    .jsonPrimitive.content
                    .toInt()
            if (size <= 48 * 1024) {
                inline.isError shouldBe null
                val svg = inline.structuredContent!!["svg"]!!.jsonPrimitive.content
                val written =
                    c.callTool(
                        "drawing",
                        mapOf(
                            "path" to "export-golden-box.step",
                            "views" to listOf("front"),
                            "out" to "inline-eq.svg",
                        ),
                    )!!
                written.isError shouldBe null
                svg shouldBe Files.readString(root.resolve("inline-eq.svg"))
            }
        }

        "drawing tool honours views and third angle projection".config(enabled = available, timeout = 180.seconds) {
            copyFixture("drawing-blind-hole.kstep.kts")
            val result =
                client().callTool(
                    "drawing",
                    mapOf(
                        "path" to "drawing-blind-hole.kstep.kts",
                        "views" to listOf("front", "top"),
                        "projection" to "third_angle",
                        "isometric" to true,
                        "out" to "third.svg",
                    ),
                )!!
            result.isError shouldBe null
            result.structuredContent!!["projection"]!!.jsonPrimitive.content shouldBe "third_angle"
            result.structuredContent!!["isoMethod"]!!.jsonPrimitive.content shouldBe "3"
            result.views() shouldBe listOf("front", "top", "isometric")
        }

        "drawing tool maps a script without a shape to drawing_no_shape".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("drawing-no-shape.kstep.kts")
            val result = client().callTool("drawing", mapOf("path" to "drawing-no-shape.kstep.kts"))!!
            result.isError shouldBe true
            result.structuredContent!!["errorKind"]!!.jsonPrimitive.content shouldBe "drawing_no_shape"
        }

        "drawing tool writes a pdf for a script and never returns it inline".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("drawing-blind-hole.kstep.kts")
            val result =
                client().callTool(
                    "drawing",
                    mapOf("path" to "drawing-blind-hole.kstep.kts", "out" to "script.pdf"),
                )!!
            result.isError shouldBe null
            val bytes = Files.readAllBytes(root.resolve("script.pdf"))
            String(bytes, 0, 8, Charsets.US_ASCII) shouldBe "%PDF-1.4"
            result.structuredContent!!["bytes"]!!.jsonPrimitive.content shouldBe bytes.size.toString()
            result.structuredContent!!["format"]!!.jsonPrimitive.content shouldBe "pdf"
            result.structuredContent!!.toString() shouldNotContain "%PDF"
        }

        "drawing tool writes a pdf for a step file".config(enabled = available, timeout = 180.seconds) {
            copyFixture("export-golden-box.step")
            val result =
                client().callTool("drawing", mapOf("path" to "export-golden-box.step", "out" to "step.pdf"))!!
            result.isError shouldBe null
            String(Files.readAllBytes(root.resolve("step.pdf")), 0, 8, Charsets.US_ASCII) shouldBe "%PDF-1.4"
        }

        "drawing tool fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = 180.seconds,
        ) {
            copyFixture("drawing-blind-hole.kstep.kts")
            val result = client().callTool("drawing", mapOf("path" to "drawing-blind-hole.kstep.kts"))!!
            result.isError shouldBe true
            result.structuredContent!!["errorKind"]!!.jsonPrimitive.content shouldBe "native_unavailable"
        }

        "drawing tool draws a section of a step file and of a script (ADR-0176)".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("export-golden-box.step")
            copyFixture("drawing-blind-hole.kstep.kts")
            val c = client()
            val section = mapOf("name" to "A", "plane" to "front", "offset" to 15.0)
            val step =
                c.callTool(
                    "drawing",
                    mapOf(
                        "path" to "export-golden-box.step",
                        "views" to listOf("front", "top"),
                        "section" to section,
                        "out" to "step-section.svg",
                    ),
                )!!
            step.isError shouldBe null
            val sec =
                step.structuredContent!!["sections"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            sec["name"]!!.jsonPrimitive.content shouldBe "A"
            sec["parent"]!!.jsonPrimitive.content shouldBe "top"
            (kotlin.math.abs(sec["cutAreaMm2"]!!.jsonPrimitive.content.toDouble() - 800.0) < 0.5) shouldBe true
            Files.readString(root.resolve("step-section.svg")) shouldContain "id=\"section-A\""

            val script =
                c.callTool(
                    "drawing",
                    mapOf(
                        "path" to "drawing-blind-hole.kstep.kts",
                        "views" to listOf("front", "top"),
                        "section" to mapOf("name" to "B", "plane" to "x", "offset" to 5.0),
                        "out" to "script-section.svg",
                    ),
                )!!
            script.isError shouldBe null
            script.structuredContent!!["sections"]!!
                .jsonArray
                .single()
                .jsonObject["name"]!!
                .jsonPrimitive.content shouldBe
                "B"
            Files.readString(root.resolve("script-section.svg")) shouldContain "id=\"section-B\""
        }

        "drawing tool draws an array of two sections of a step file (ADR-0178)".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            copyFixture("export-golden-box.step")
            val r =
                client().callTool(
                    "drawing",
                    mapOf(
                        "path" to "export-golden-box.step",
                        "views" to listOf("front", "top"),
                        "section" to
                            listOf(
                                mapOf("name" to "A", "plane" to "front", "offset" to 15.0),
                                mapOf("name" to "B", "plane" to "x", "offset" to 5.0),
                            ),
                        "out" to "two-sections.svg",
                    ),
                )!!
            r.isError shouldBe null
            val secs = r.structuredContent!!["sections"]!!.jsonArray
            secs.map { it.jsonObject["name"]!!.jsonPrimitive.content } shouldBe listOf("A", "B")
            secs.all {
                it.jsonObject["cutAreaMm2"]!!
                    .jsonPrimitive.content
                    .toDouble() > 0.0
            } shouldBe true
            val svg = Files.readString(root.resolve("two-sections.svg"))
            svg shouldContain "id=\"section-A\""
            svg shouldContain "id=\"section-B\""
        }

        "drawing tool reports a section plane outside the part".config(enabled = available, timeout = 180.seconds) {
            copyFixture("export-golden-box.step")
            val r =
                client().callTool(
                    "drawing",
                    mapOf(
                        "path" to "export-golden-box.step",
                        "views" to listOf("front", "top"),
                        "section" to mapOf("name" to "A", "plane" to "y", "offset" to 500.0),
                    ),
                )!!
            r.isError shouldBe true
            r.structuredContent!!["message"]!!.jsonPrimitive.content shouldContain "section A"
        }
    })
