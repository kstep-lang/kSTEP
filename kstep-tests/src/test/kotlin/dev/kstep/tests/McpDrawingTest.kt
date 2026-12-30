package dev.kstep.tests

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.mcp.DrawingRunResponse
import dev.kstep.mcp.DrawingRunner
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.DRAWING_ORIENTATION_IDS
import dev.kstep.mcp.tools.DRAWING_PROJECTION_IDS
import dev.kstep.mcp.tools.DRAWING_SCALE_IDS
import dev.kstep.mcp.tools.DRAWING_SHEET_IDS
import dev.kstep.mcp.tools.DRAWING_VIEW_IDS
import dev.kstep.mcp.tools.registerDrawingTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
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
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

private class FakeDrawingRunner(
    var response: DrawingRunResponse = DrawingRunResponse(null, null),
) : DrawingRunner {
    val requests = mutableListOf<DrawingRunRequest>()

    override suspend fun draw(request: DrawingRunRequest): DrawingRunResponse {
        requests.add(request)
        return response
    }
}

@OptIn(ExperimentalMcpApi::class)
private suspend fun drawingClientFor(server: Server): Client {
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "drawing-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun drawingServerWith(
    runner: DrawingRunner,
    workDir: Path,
    clock: java.time.Clock = java.time.Clock.systemDefaultZone(),
): Server {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerDrawingTool(server, runner, workDir, clock)
    return server
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.errorKind(): String? = structuredContent?.get("errorKind")?.jsonPrimitive?.content

private fun parseJson(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

private const val VIEWS_JSON = """[{"view":"front","direction":"minus_y","visible":4,"hidden":1}]"""

private fun svgOf(size: Int): ByteArray {
    val head = "<svg xmlns='http://www.w3.org/2000/svg'>"
    val tail = "</svg>"
    val pad = size - head.length - tail.length
    return (head + "a".repeat(pad) + tail).toByteArray(Charsets.US_ASCII)
}

private fun ok(
    svg: ByteArray = svgOf(200),
    extra: String = "",
    warnings: String = "[]",
    views: String = VIEWS_JSON,
): DrawingRunResponse =
    DrawingRunResponse(
        parseJson(
            """{"status":"success","projection":"first_angle","isoMethod":1,"instances":1,"views":$views,""" +
                """"warnings":$warnings$extra}""",
        ),
        svg,
    )

private fun err(
    kind: String,
    message: String = "m",
    lines: String = "",
): DrawingRunResponse =
    DrawingRunResponse(
        parseJson("""{"status":"error","errorKind":"$kind","message":"$message"$lines}"""),
        null,
    )

/** The MCP tool `drawing` (ADR-0168), against a fake runner: path boundary, arguments, bounds, hostile answers. */
@OptIn(ExperimentalMcpApi::class)
class McpDrawingTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-drawing-test").toRealPath()
        val script = Files.writeString(root.resolve("a.kstep.kts"), "// script")
        val step = Files.writeString(root.resolve("a.step"), "ISO-10303-21;")
        Files.writeString(root.resolve("b.STEP"), "ISO-10303-21;")
        Files.writeString(root.resolve("x.KSTEP.KTS"), "// script")
        Files.writeString(root.resolve("x.txt"), "x")
        Files.createDirectories(root.resolve("dir.step"))
        Files.createDirectories(root.resolve("sub"))
        Files.writeString(root.resolve("sub/c.kstep.kts"), "// script")
        val outside = Files.createTempDirectory("kstep-mcp-drawing-outside").toRealPath()
        val outsideStep = Files.writeString(outside.resolve("evil.step"), "x")
        val symlinks =
            try {
                Files.createSymbolicLink(root.resolve("link.step"), outsideStep)
                Files.createSymbolicLink(root.resolve("linkdir"), outside)
                true
            } catch (_: Exception) {
                false
            }

        suspend fun call(
            runner: FakeDrawingRunner,
            args: Map<String, Any?>,
        ): CallToolResult = drawingClientFor(drawingServerWith(runner, root)).callTool("drawing", args)!!

        suspend fun callOk(args: Map<String, Any?>): Pair<CallToolResult, FakeDrawingRunner> {
            val runner = FakeDrawingRunner(ok())
            return call(runner, args) to runner
        }

        "the tool is listed only with a runner" {
            val without = drawingClientFor(buildServer()).listTools().tools.map { it.name }
            without shouldNotContain "drawing"
            val with =
                drawingClientFor(
                    buildServer(dev.kstep.mcp.EntityStore(), null, null, FakeDrawingRunner()),
                ).listTools().tools.map {
                    it.name
                }
            with shouldContain "drawing"
            with.size shouldBe 21
        }

        "the schema and the description carry the limits and the local-code warning" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            tool.description!! shouldContain
                "Executes scripts as local code with your user rights; use only scripts you trust."
            tool.description!! shouldContain "run_script with out=*.svg"
            val props = tool.inputSchema.properties!!
            tool.inputSchema.required shouldBe listOf("path")
            val views = props["views"]!!.jsonObject
            views["maxItems"]!!.jsonPrimitive.content shouldBe "4"
            views["minItems"]!!.jsonPrimitive.content shouldBe "1"
            views["uniqueItems"]!!.jsonPrimitive.content shouldBe "true"
            views["items"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe DRAWING_VIEW_IDS
            props["projection"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe
                DRAWING_PROJECTION_IDS
        }

        "the id lists of the tool equal the ids of the drawing kernel" {
            DRAWING_VIEW_IDS shouldBe DrawingView.entries.map { it.id }
            DRAWING_PROJECTION_IDS shouldBe ProjectionMethod.entries.map { it.id }
        }

        "an unknown argument is rejected" {
            val result = call(FakeDrawingRunner(), mapOf("path" to "a.step", "format" to "pdf"))
            result.isError shouldBe true
            result.text() shouldContain "unknown argument"
        }

        "a script and a STEP file are accepted, with the right input kind" {
            val (r1, runner1) = callOk(mapOf("path" to "a.kstep.kts"))
            r1.isError shouldBe null
            runner1.requests.single().sourcePath shouldBe script
            runner1.requests.single().stepInput shouldBe false
            val (r2, runner2) = callOk(mapOf("path" to "b.STEP"))
            r2.isError shouldBe null
            runner2.requests.single().stepInput shouldBe true
            callOk(mapOf("path" to "sub/c.kstep.kts")).first.isError shouldBe null
            callOk(mapOf("path" to "./a.step"))
                .second.requests
                .single()
                .sourcePath shouldBe step
        }

        "bad paths are rejected before any worker starts" {
            val paths =
                listOf(
                    "../a.step",
                    "x.txt",
                    "x.KSTEP.KTS",
                    "missing.step",
                    "dir.step",
                    "a\u0007.step",
                    "a".repeat(5000) + ".step",
                    outside.resolve("evil.step").toString(),
                    "",
                )
            for (p in paths) {
                val runner = FakeDrawingRunner()
                val result = call(runner, mapOf("path" to p))
                result.isError shouldBe true
                runner.requests.size shouldBe 0
            }
            call(FakeDrawingRunner(), mapOf("path" to "x.txt")).text() shouldContain
                "path must be a .kstep.kts, .step, .stp or .stpZ file inside the working folder"
            if (symlinks) {
                for (p in listOf("link.step", "linkdir/evil.step")) {
                    val runner = FakeDrawingRunner()
                    call(runner, mapOf("path" to p)).isError shouldBe true
                    runner.requests.size shouldBe 0
                }
            }
        }

        "views are checked strictly" {
            val bad =
                listOf<Any?>(
                    listOf("Front"),
                    listOf("back"),
                    listOf("front", "front"),
                    listOf("front", "top", "side", "isometric", "front"),
                    emptyList<String>(),
                    listOf(1),
                    "front",
                    listOf(""),
                )
            for (v in bad) {
                val runner = FakeDrawingRunner()
                call(runner, mapOf("path" to "a.step", "views" to v)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
            call(FakeDrawingRunner(), mapOf("path" to "a.step", "views" to listOf("back"))).text() shouldContain
                "unknown view: back"
            call(FakeDrawingRunner(), mapOf("path" to "a.step", "views" to emptyList<String>())).text() shouldContain
                "views must not be empty"
        }

        "views and projection reach the runner" {
            val (result, runner) =
                callOk(
                    mapOf(
                        "path" to "a.step",
                        "views" to listOf("top", "front"),
                        "projection" to "third_angle",
                    ),
                )
            result.isError shouldBe null
            runner.requests.single().views shouldBe listOf("top", "front")
            runner.requests.single().projection shouldBe "third_angle"
            runner.requests.single().addIsometric shouldBe false
        }

        "the projection must be a known id" {
            for (p in listOf("first", "FIRST_ANGLE", "")) {
                call(FakeDrawingRunner(), mapOf("path" to "a.step", "projection" to p)).isError shouldBe true
            }
        }

        "isometric is a JSON boolean and is added to the views" {
            call(FakeDrawingRunner(), mapOf("path" to "a.step", "isometric" to "true")).isError shouldBe true
            val (_, bare) = callOk(mapOf("path" to "a.step", "isometric" to true))
            bare.requests.single().addIsometric shouldBe true
            bare.requests.single().views shouldBe null
            val (_, withViews) = callOk(mapOf("path" to "a.step", "views" to listOf("front"), "isometric" to true))
            withViews.requests.single().views shouldBe listOf("front", "isometric")
            withViews.requests.single().addIsometric shouldBe false
            val (_, noop) =
                callOk(mapOf("path" to "a.step", "views" to listOf("isometric", "front"), "isometric" to true))
            noop.requests.single().views shouldBe listOf("isometric", "front")
            // all three non-isometric views plus isometric: four, never more (the schema caps views at four)
            val (all, allRunner) =
                callOk(mapOf("path" to "a.step", "views" to listOf("front", "top", "side"), "isometric" to true))
            all.isError shouldBe null
            allRunner.requests.single().views shouldBe listOf("front", "top", "side", "isometric")
        }

        "out is a new svg inside the working folder" {
            Files.writeString(root.resolve("exists.svg"), "x")
            Files.createDirectories(root.resolve("realdir"))
            val bad =
                listOf(
                    "exists.svg",
                    "../o.svg",
                    "o.gif",
                    "nodir/o.svg",
                    "a\u0007.svg",
                    outside.resolve("o.svg").toString(),
                )
            for (o in bad) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.step", "out" to o)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
            if (symlinks) {
                call(FakeDrawingRunner(ok()), mapOf("path" to "a.step", "out" to "linkdir/o.svg")).isError shouldBe true
            }
        }

        "with out the file is written, the answer names it relative and has no svg" {
            val svg = svgOf(300)
            val result = call(FakeDrawingRunner(ok(svg)), mapOf("path" to "a.step", "out" to "realdir/o1.SVG"))
            result.isError shouldBe null
            Files.readAllBytes(root.resolve("realdir/o1.SVG")).toList() shouldBe svg.toList()
            val s = result.structuredContent!!
            s["out"]!!.jsonPrimitive.content shouldBe "realdir/o1.SVG"
            s["bytes"]!!.jsonPrimitive.content shouldBe "300"
            (s["svg"] == null) shouldBe true
            result.text() shouldNotContain "<svg"
        }

        "an existing out file is never replaced, also when it appears meanwhile" {
            val runner =
                object : DrawingRunner {
                    override suspend fun draw(request: DrawingRunRequest): DrawingRunResponse {
                        Files.writeString(root.resolve("race.svg"), "mine")
                        return ok()
                    }
                }
            val result =
                drawingClientFor(drawingServerWith(runner, root)).callTool(
                    "drawing",
                    mapOf(
                        "path" to "a.step",
                        "out" to "race.svg",
                    ),
                )!!
            result.isError shouldBe true
            result.errorKind() shouldBe "io_error"
            Files.readString(root.resolve("race.svg")) shouldBe "mine"
        }

        "an inline answer carries the svg once, in the structured content" {
            val svg = svgOf(2000)
            val result = call(FakeDrawingRunner(ok(svg)), mapOf("path" to "a.step"))
            result.isError shouldBe null
            val s = result.structuredContent!!
            s["svg"]!!.jsonPrimitive.content shouldBe String(svg, Charsets.US_ASCII)
            s["projection"]!!.jsonPrimitive.content shouldBe "first_angle"
            s["isoMethod"]!!.jsonPrimitive.content shouldBe "1"
            s["views"]!!.jsonArray.size shouldBe 1
            result.text() shouldNotContain "<svg"
        }

        "the inline limit is exactly 49152 raw bytes" {
            val at = call(FakeDrawingRunner(ok(svgOf(49152))), mapOf("path" to "a.step"))
            at.isError shouldBe null
            at.structuredContent!!["svg"] shouldNotBe null
            val over = call(FakeDrawingRunner(ok(svgOf(49153))), mapOf("path" to "a.step"))
            over.isError shouldBe true
            over.errorKind() shouldBe "too_large_inline"
            over.text() shouldContain "49153"
            over.text() shouldContain "pass out"
        }

        "escaping and warnings are counted: the serialised answer never exceeds 64 KiB" {
            val quoted =
                (
                    "<svg xmlns=\"x\">" +
                        "<a b=\"c\" d=\"e\" f=\"g\"/>".repeat(
                            2200,
                        )
                ).let { it + "</svg>" }.toByteArray(Charsets.US_ASCII)
            (quoted.size <= 49152) shouldBe true
            val warnings = (1..25).joinToString(",", "[", "]") { "\"" + "w".repeat(300) + "\"" }
            val result = call(FakeDrawingRunner(ok(quoted, warnings = warnings)), mapOf("path" to "a.step"))
            if (result.isError == true) {
                result.errorKind() shouldBe "too_large_inline"
            } else {
                val size =
                    result.structuredContent!!
                        .toString()
                        .toByteArray()
                        .size + result.text().toByteArray().size
                (size <= 65536) shouldBe true
            }
            result.isError shouldBe true
        }

        "warnings are cut to 20 of 300 characters and cleaned" {
            val warnings = (1..30).joinToString(",", "[", "]") { "\"" + "w\\u0007".repeat(400) + "\"" }
            val result =
                call(FakeDrawingRunner(ok(warnings = warnings)), mapOf("path" to "a.step", "out" to "wcut.svg"))
            result.isError shouldBe null
            val list = result.structuredContent!!["warnings"]!!.jsonArray
            list.size shouldBe 20
            list.all {
                it.jsonPrimitive.content.length <= 300 &&
                    it.jsonPrimitive.content.none { c ->
                        c.isISOControl()
                    }
            } shouldBe
                true
        }

        "a hostile answer is invalid_result" {
            val badViews =
                (1..9).joinToString(
                    ",",
                    "[",
                    "]",
                ) { """{"view":"front","direction":"d","visible":1,"hidden":1}""" }
            val cases =
                listOf(
                    DrawingRunResponse(null, null),
                    DrawingRunResponse(parseJson("""{"projection":"first_angle"}"""), svgOf(100)),
                    DrawingRunResponse(parseJson("""{"status":"maybe"}"""), null),
                    ok().let {
                        DrawingRunResponse(
                            parseJson(it.json.toString().replace("\"isoMethod\":1", "\"isoMethod\":2")),
                            it.document,
                        )
                    },
                    ok(views = badViews),
                    ok(views = """[{"view":"front","direction":"d","visible":1,"hidden":-1}]"""),
                    ok(views = """[{"view":"back","direction":"d","visible":1,"hidden":1}]"""),
                    ok(views = """[{"view":"front","direction":"D D","visible":1,"hidden":1}]"""),
                    ok(views = "[]"),
                    ok(svg = "<svg>\u00e4</svg>".toByteArray(Charsets.UTF_8)),
                    ok(svg = "<html><svg/></html>".toByteArray()),
                    ok(svg = ByteArray(0)),
                    DrawingRunResponse(ok().json, null),
                    ok(warnings = "[1]"),
                )
            for (case in cases) {
                val result =
                    call(
                        FakeDrawingRunner(case),
                        mapOf(
                            "path" to "a.step",
                            "out" to "inv-${System.nanoTime()}.svg",
                        ),
                    )
                result.isError shouldBe true
                result.errorKind() shouldBe "invalid_result"
            }
        }

        "the error kinds of the runner are mapped" {
            suspend fun kindOf(
                response: DrawingRunResponse,
                path: String = "a.kstep.kts",
            ) = call(FakeDrawingRunner(response), mapOf("path" to path))

            for (k in listOf("geometry_unavailable", "native_unavailable", "OcctUnavailable")) {
                val r = kindOf(err(k))
                r.errorKind() shouldBe "native_unavailable"
                r.text() shouldContain "Requires the native geometry bridge (OCCT), which is not available."
            }
            kindOf(err("timeout")).errorKind() shouldBe "timeout"
            for (k in listOf("limit_exceeded", "file_too_large", "drawing_limit_exceeded")) {
                kindOf(err(k)).errorKind() shouldBe "limit_exceeded"
            }
            for (k in listOf("drawing_no_shape", "drawing_empty", "drawing_failed", "invalid_request")) {
                kindOf(err(k)).errorKind() shouldBe k
            }
            for (k in listOf("script_failed", "runtime_error", "no_model_produced", "validation_failed")) {
                kindOf(err(k)).errorKind() shouldBe "script_error"
            }
            val compile =
                kindOf(err("compilation_error", lines = ""","lines":["a","b","c","d","e","f","g"]"""))
            compile.errorKind() shouldBe "script_error"
            compile.structuredContent!!["details"]!!.jsonArray.size shouldBe 5
            kindOf(err("runtime_error", lines = ""","code":"KSTEP-S-020"""")).errorKind() shouldBe "expectation_failed"
            kindOf(err("runtime_error", lines = ""","code":"KSTEP-S-003"""")).errorKind() shouldBe "script_error"
            kindOf(err("not_step"), "a.step").errorKind() shouldBe "import_error"
            kindOf(err("external_reference"), "a.step").text() shouldContain "external_reference"
            kindOf(err("weird kind!"), "a.step").errorKind() shouldBe "invalid_result"
            kindOf(err("not_step")).errorKind() shouldBe "invalid_result"
        }

        "a long error message is cut and has no control characters" {
            val result =
                call(
                    FakeDrawingRunner(err("drawing_failed", "x\\u0007".repeat(2000))),
                    mapOf(
                        "path" to "a.step",
                    ),
                )
            val message = result.structuredContent!!["message"]!!.jsonPrimitive.content
            (message.length <= 500) shouldBe true
            message.none { it.isISOControl() } shouldBe true
        }

        val pdfDoc = "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n1 0 obj\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)

        "out with .pdf or .PDF writes a PDF file and the answer never carries its content" {
            Files.createDirectories(root.resolve("pdfdir"))
            for (name in listOf("pdfdir/o1.pdf", "pdfdir/o2.PDF")) {
                val runner = FakeDrawingRunner(ok(pdfDoc))
                val result = call(runner, mapOf("path" to "a.step", "out" to name))
                result.isError shouldBe null
                runner.requests.single().format shouldBe dev.kstep.mcp.DrawingDocumentFormat.PDF
                Files.readAllBytes(root.resolve(name)).toList() shouldBe pdfDoc.toList()
                val st = result.structuredContent!!
                st["out"]!!.jsonPrimitive.content shouldBe name
                st["bytes"]!!.jsonPrimitive.content shouldBe pdfDoc.size.toString()
                st["format"]!!.jsonPrimitive.content shouldBe "pdf"
                (st["svg"] == null) shouldBe true
                result.text() shouldNotContain "%PDF"
                st.toString() shouldNotContain "%PDF"
            }
        }

        "the extension decides: svg without out and .svg are SVG requests, no format parameter exists" {
            val (_, r1) = callOk(mapOf("path" to "a.step"))
            r1.requests.single().format shouldBe dev.kstep.mcp.DrawingDocumentFormat.SVG
            val runner = FakeDrawingRunner(ok())
            call(runner, mapOf("path" to "a.step", "out" to "ext-${System.nanoTime()}.svg"))
            runner.requests.single().format shouldBe dev.kstep.mcp.DrawingDocumentFormat.SVG
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            tool.inputSchema.properties!!.containsKey("format") shouldBe false
            tool.inputSchema.properties!!["out"]!!
                .jsonObject["description"]!!
                .jsonPrimitive.content shouldContain
                ".pdf"
        }

        "bad PDF out paths are rejected before any worker starts" {
            Files.writeString(root.resolve("exists.pdf"), "x")
            val bad =
                listOf(
                    "exists.pdf",
                    "../o.pdf",
                    "o.pdf.exe",
                    "o.txt",
                    "nodir/o.pdf",
                    outside.resolve("o.pdf").toString(),
                )
            for (o in bad) {
                val runner = FakeDrawingRunner(ok(pdfDoc))
                call(runner, mapOf("path" to "a.step", "out" to o)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
            if (symlinks) {
                call(
                    FakeDrawingRunner(ok(pdfDoc)),
                    mapOf("path" to "a.step", "out" to "linkdir/o.pdf"),
                ).isError shouldBe
                    true
            }
        }

        "a runner answer in the wrong format is invalid_result and writes nothing" {
            val pdfRun = FakeDrawingRunner(ok(svgOf(200)))
            val r1 = call(pdfRun, mapOf("path" to "a.step", "out" to "wrong1.pdf"))
            r1.errorKind() shouldBe "invalid_result"
            Files.exists(root.resolve("wrong1.pdf")) shouldBe false
            val svgRun = FakeDrawingRunner(ok(pdfDoc))
            call(svgRun, mapOf("path" to "a.step")).errorKind() shouldBe "invalid_result"
            call(svgRun, mapOf("path" to "a.step", "out" to "wrong2.svg")).errorKind() shouldBe "invalid_result"
            // truncated PDF, NUL byte
            val truncated = pdfDoc.copyOf(pdfDoc.size - 3)
            call(
                FakeDrawingRunner(ok(truncated)),
                mapOf("path" to "a.step", "out" to "wrong3.pdf"),
            ).errorKind() shouldBe
                "invalid_result"
            val nul = pdfDoc.copyOf().also { it[10] = 0 }
            call(FakeDrawingRunner(ok(nul)), mapOf("path" to "a.step", "out" to "wrong4.pdf")).errorKind() shouldBe
                "invalid_result"
        }

        val dxfDoc = "0\nSECTION\n2\nHEADER\n0\nENDSEC\n0\nEOF\n".toByteArray(Charsets.US_ASCII)

        "out with .dxf or .DXF writes a DXF file and the answer never carries its content" {
            Files.createDirectories(root.resolve("dxfdir"))
            for (name in listOf("dxfdir/o1.dxf", "dxfdir/o2.DXF")) {
                val runner = FakeDrawingRunner(ok(dxfDoc))
                val result = call(runner, mapOf("path" to "a.step", "out" to name))
                result.isError shouldBe null
                runner.requests.single().format shouldBe dev.kstep.mcp.DrawingDocumentFormat.DXF
                Files.readAllBytes(root.resolve(name)).toList() shouldBe dxfDoc.toList()
                val st = result.structuredContent!!
                st["out"]!!.jsonPrimitive.content shouldBe name
                st["format"]!!.jsonPrimitive.content shouldBe "dxf"
                (st["svg"] == null) shouldBe true
                result.text() shouldNotContain "SECTION"
                st.toString() shouldNotContain "SECTION"
            }
        }

        "the schema mentions dxf and bad DXF out paths are rejected before any worker starts" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            tool.inputSchema.properties!!["out"]!!
                .jsonObject["description"]!!
                .jsonPrimitive.content shouldContain
                ".dxf"
            Files.writeString(root.resolve("exists.dxf"), "x")
            for (o in listOf("exists.dxf", "../o.dxf", "o.dxfx", "o.dxf.exe", "nodir/o.dxf")) {
                val runner = FakeDrawingRunner(ok(dxfDoc))
                call(runner, mapOf("path" to "a.step", "out" to o)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "a runner answer that is no valid DXF is invalid_result and writes nothing" {
            call(FakeDrawingRunner(ok(svgOf(200))), mapOf("path" to "a.step", "out" to "bad1.dxf")).errorKind() shouldBe
                "invalid_result"
            Files.exists(root.resolve("bad1.dxf")) shouldBe false
            val truncated = dxfDoc.copyOf(dxfDoc.size - 3)
            call(FakeDrawingRunner(ok(truncated)), mapOf("path" to "a.step", "out" to "bad2.dxf")).errorKind() shouldBe
                "invalid_result"
            val nul = dxfDoc.copyOf().also { it[10] = 0 }
            call(FakeDrawingRunner(ok(nul)), mapOf("path" to "a.step", "out" to "bad3.dxf")).errorKind() shouldBe
                "invalid_result"
            val high = dxfDoc.copyOf().also { it[10] = 0xE4.toByte() }
            call(FakeDrawingRunner(ok(high)), mapOf("path" to "a.step", "out" to "bad4.dxf")).errorKind() shouldBe
                "invalid_result"
        }

        "the sheet, orientation and scale ids equal the drawing kernel's (ADR-0170)" {
            DRAWING_SHEET_IDS shouldBe SheetSize.entries.map { it.id }
            DRAWING_ORIENTATION_IDS shouldBe SheetOrientation.entries.map { it.id }
            DRAWING_SCALE_IDS shouldBe ScaleChoice.ids()
        }

        "the schema carries the sheet, orientation and scale enums" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            val props = tool.inputSchema.properties!!
            props["sheet"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe DRAWING_SHEET_IDS
            props["orientation"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe
                DRAWING_ORIENTATION_IDS
            props["scale"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe DRAWING_SCALE_IDS
        }

        "sheet, orientation and scale reach the runner" {
            val (result, runner) =
                callOk(mapOf("path" to "a.step", "sheet" to "A3", "orientation" to "portrait", "scale" to "1:2"))
            result.isError shouldNotBe true
            val r = runner.requests.single()
            (r.sheet to r.orientation) shouldBe ("A3" to "portrait")
            r.scale shouldBe "1:2"
        }

        "invalid sheet, orientation or scale values are rejected before the runner" {
            val bad =
                listOf(
                    mapOf("sheet" to "A5"),
                    mapOf("sheet" to "a3"),
                    mapOf("sheet" to "A3", "orientation" to "diagonal"),
                    mapOf("orientation" to "portrait"),
                    mapOf("scale" to "1:3"),
                    mapOf("scale" to "AUTO"),
                    mapOf("sheet" to 3),
                )
            for (extra in bad) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.step") + extra).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "the answer reports the scale and sheet only when they are in the allowed sets" {
            val good =
                call(
                    FakeDrawingRunner(ok(extra = ""","scale":"1:2","sheet":"A3 landscape"""")),
                    mapOf(
                        "path" to "a.step",
                    ),
                )
            good.structuredContent!!["scale"]!!.jsonPrimitive.content shouldBe "1:2"
            good.structuredContent!!["sheet"]!!.jsonPrimitive.content shouldBe "A3 landscape"
            val evil =
                call(
                    FakeDrawingRunner(ok(extra = ""","scale":"9:7","sheet":"<b>x</b>"""")),
                    mapOf(
                        "path" to "a.step",
                    ),
                )
            evil.structuredContent!!["scale"]!!.jsonPrimitive.content shouldBe "1:1"
            evil.structuredContent!!.containsKey("sheet") shouldBe false
        }

        "drawing_does_not_fit is passed through as its own kind" {
            call(FakeDrawingRunner(err("drawing_does_not_fit", "needs 5 x 5 mm")), mapOf("path" to "a.step"))
                .errorKind() shouldBe "drawing_does_not_fit"
        }

        "the schema carries title_block as a closed object of bounded strings (ADR-0171)" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            val tb = tool.inputSchema.properties!!["title_block"]!!.jsonObject
            tb["additionalProperties"]!!.jsonPrimitive.content shouldBe "false"
            val props = tb["properties"]!!.jsonObject
            props.keys.toList() shouldBe dev.kstep.geometry.drawing.TitleBlock.FIELD_IDS
            props.values.all { it.jsonObject["maxLength"]!!.jsonPrimitive.content == "120" } shouldBe true
            dev.kstep.mcp.tools.TITLE_BLOCK_FIELD_IDS shouldBe dev.kstep.geometry.drawing.TitleBlock.FIELD_IDS
            dev.kstep.mcp.tools.MAX_TITLE_BLOCK_CHARS shouldBe dev.kstep.geometry.drawing.TitleBlock.MAX_FIELD_CHARS
        }

        "title_block reaches the runner; an empty object is a block with automatic fields" {
            val (result, runner) =
                callOk(
                    mapOf(
                        "path" to "a.step",
                        "sheet" to "A3",
                        "title_block" to mapOf("title" to "Bracket", "date" to "2026-12-22"),
                    ),
                )
            result.isError shouldNotBe true
            runner.requests.single().titleBlock shouldBe
                dev.kstep.mcp.DrawingTitleBlock(title = "Bracket", date = "2026-12-22")
            callOk(mapOf("path" to "a.step", "title_block" to emptyMap<String, String>()))
                .second.requests
                .single()
                .titleBlock shouldBe dev.kstep.mcp.DrawingTitleBlock()
            callOk(mapOf("path" to "a.step"))
                .second.requests
                .single()
                .titleBlock shouldBe null
        }

        "title_block.date today is replaced by the ISO date of the clock before validation (ADR-0179)" {
            val clock =
                java.time.Clock.fixed(java.time.Instant.parse("2026-12-23T23:59:59Z"), java.time.ZoneOffset.UTC)

            suspend fun withClock(date: String): Pair<CallToolResult, FakeDrawingRunner> {
                val runner = FakeDrawingRunner(ok())
                val result =
                    drawingClientFor(drawingServerWith(runner, root, clock))
                        .callTool("drawing", mapOf("path" to "a.step", "title_block" to mapOf("date" to date)))!!
                return result to runner
            }
            val (result, runner) = withClock("today")
            result.isError shouldNotBe true
            runner.requests.single().titleBlock shouldBe dev.kstep.mcp.DrawingTitleBlock(date = "2026-12-23")
            withClock("Today")
                .second.requests
                .single()
                .titleBlock shouldBe dev.kstep.mcp.DrawingTitleBlock(date = "Today")
            withClock("today ")
                .second.requests
                .single()
                .titleBlock shouldBe dev.kstep.mcp.DrawingTitleBlock(date = "today ")
            val (tooLong, tooLongRunner) = withClock("x".repeat(121))
            tooLong.isError shouldBe true
            tooLongRunner.requests.size shouldBe 0
            // other fields are never touched by the keyword
            val runner2 = FakeDrawingRunner(ok())
            drawingClientFor(drawingServerWith(runner2, root, clock))
                .callTool("drawing", mapOf("path" to "a.step", "title_block" to mapOf("title" to "today")))
            runner2.requests.single().titleBlock shouldBe dev.kstep.mcp.DrawingTitleBlock(title = "today")
        }

        "invalid title_block values are rejected before the runner" {
            val bad =
                listOf(
                    mapOf("title_block" to "x"),
                    mapOf("title_block" to listOf("title")),
                    mapOf("title_block" to mapOf("bogus" to "x")),
                    mapOf("title_block" to mapOf("title" to 5)),
                    mapOf("title_block" to mapOf("title" to "")),
                    mapOf("title_block" to mapOf("title" to "x".repeat(121))),
                    mapOf("title_block" to mapOf("title" to "a\u0000b")),
                    mapOf("title_block" to mapOf("owner" to "a\nb")),
                )
            for (extra in bad) {
                val runner = FakeDrawingRunner(ok())
                val r = call(runner, mapOf("path" to "a.step") + extra)
                r.isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "the dimensions enum matches the geometry ids and the schema carries it (ADR-0172)" {
            dev.kstep.mcp.tools.DRAWING_DIMENSIONS_IDS shouldBe dev.kstep.geometry.drawing.DrawingDimensions.IDS
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            val d = tool.inputSchema.properties!!["dimensions"]!!.jsonObject
            d["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("overall")
            d["type"]!!.jsonPrimitive.content shouldBe "string"
        }

        "dimensions reaches the runner; absent stays null" {
            val (result, runner) = callOk(mapOf("path" to "a.step", "dimensions" to "overall"))
            result.isError shouldNotBe true
            runner.requests.single().dimensions shouldBe "overall"
            callOk(mapOf("path" to "a.step"))
                .second.requests
                .single()
                .dimensions shouldBe null
        }

        "invalid dimensions values are rejected before the runner" {
            val bad =
                listOf(
                    mapOf("dimensions" to "foo"),
                    mapOf("dimensions" to "Overall"),
                    mapOf("dimensions" to "none"),
                    mapOf("dimensions" to 1),
                    mapOf("dimensions" to listOf("overall")),
                )
            for (extra in bad) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.step") + extra).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "centerlines is a boolean in the schema, reaches the runner and defaults to false (ADR-0180)" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            tool.inputSchema.properties!!["centerlines"]!!
                .jsonObject["type"]!!
                .jsonPrimitive.content shouldBe "boolean"
            callOk(mapOf("path" to "a.step", "centerlines" to true))
                .second.requests
                .single()
                .centerlines shouldBe true
            callOk(mapOf("path" to "a.step"))
                .second.requests
                .single()
                .centerlines shouldBe false
            callOk(mapOf("path" to "a.step", "centerlines" to false))
                .second.requests
                .single()
                .centerlines shouldBe
                false
            for (bad in listOf<Any>("true", 1, listOf(true))) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.step", "centerlines" to bad)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "parts_list is a boolean in the schema, reaches the runner and defaults to false (ADR-0215)" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            tool.inputSchema.properties!!["parts_list"]!!
                .jsonObject["type"]!!
                .jsonPrimitive.content shouldBe "boolean"
            callOk(mapOf("path" to "a.kstep.kts", "parts_list" to true))
                .second.requests
                .single()
                .partsList shouldBe true
            callOk(mapOf("path" to "a.kstep.kts"))
                .second.requests
                .single()
                .partsList shouldBe false
            for (bad in listOf<Any>("true", 1, listOf(true))) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.kstep.kts", "parts_list" to bad)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "the section plane ids match the geometry ids and the schema carries the object (ADR-0176)" {
            dev.kstep.mcp.tools.DRAWING_SECTION_PLANE_IDS shouldBe dev.kstep.geometry.drawing.SectionAxis.IDS
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            val sec = tool.inputSchema.properties!!["section"]!!.jsonObject
            val alternatives = sec["oneOf"]!!.jsonArray
            alternatives.size shouldBe 2
            val obj = alternatives[0].jsonObject
            obj["type"]!!.jsonPrimitive.content shouldBe "object"
            obj["additionalProperties"]!!.jsonPrimitive.content shouldBe "false"
            obj["required"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("name", "plane", "offset")
            val arr = alternatives[1].jsonObject
            arr["type"]!!.jsonPrimitive.content shouldBe "array"
            arr["maxItems"]!!.jsonPrimitive.content shouldBe "4"
            arr["items"] shouldBe obj
            val props = obj["properties"]!!.jsonObject
            props["name"]!!.jsonObject["pattern"]!!.jsonPrimitive.content shouldBe "^[A-Z]$"
            props["plane"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe
                dev.kstep.geometry.drawing.SectionAxis.IDS
            props["offset"]!!.jsonObject["type"]!!.jsonPrimitive.content shouldBe "number"
        }

        "section reaches the runner; absent stays null" {
            val section = mapOf("name" to "A", "plane" to "front", "offset" to 12.5)
            val (result, runner) = callOk(mapOf("path" to "a.step", "section" to section))
            result.isError shouldNotBe true
            runner.requests.single().sections shouldBe listOf(dev.kstep.mcp.DrawingSectionArg("A", "front", 12.5))
            callOk(mapOf("path" to "a.step"))
                .second.requests
                .single()
                .sections shouldBe emptyList()
        }

        "an array of sections reaches the runner in order (ADR-0178)" {
            val two =
                listOf(
                    mapOf("name" to "A", "plane" to "front", "offset" to 12.5),
                    mapOf("name" to "B", "plane" to "x", "offset" to 3.0),
                )
            val (result, runner) = callOk(mapOf("path" to "a.step", "section" to two))
            result.isError shouldNotBe true
            runner.requests.single().sections shouldBe
                listOf(
                    dev.kstep.mcp.DrawingSectionArg("A", "front", 12.5),
                    dev.kstep.mcp.DrawingSectionArg("B", "x", 3.0),
                )
        }

        "an empty array, five entries, a duplicate name or plane and a bad element are rejected" {
            fun e(
                n: String,
                p: String = "y",
                o: Double = 1.0,
            ) = mapOf("name" to n, "plane" to p, "offset" to o)
            val bad =
                listOf(
                    emptyList<Any>(),
                    listOf("A", "B", "C", "D", "E").mapIndexed { i, n -> e(n, "x", i.toDouble()) },
                    listOf(e("A"), e("A", "x")),
                    listOf(e("A", "y", 5.0), e("B", "front", 5.0)),
                    listOf(e("A"), mapOf("name" to "B", "plane" to "y")),
                    listOf(e("A"), "B"),
                )
            for (v in bad) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.step", "section" to v)).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "invalid section values are rejected before the runner" {
            fun s(
                name: Any? = "A",
                plane: Any? = "y",
                offset: Any? = 1.0,
            ) = mapOf("section" to mapOf("name" to name, "plane" to plane, "offset" to offset))
            val bad =
                listOf(
                    mapOf("section" to "A:y=1"),
                    mapOf("section" to emptyMap<String, Any>()),
                    mapOf("section" to mapOf("name" to "A", "plane" to "y")),
                    mapOf("section" to mapOf("name" to "A", "offset" to 1.0)),
                    mapOf("section" to mapOf("plane" to "y", "offset" to 1.0)),
                    mapOf("section" to mapOf("name" to "A", "plane" to "y", "offset" to 1.0, "extra" to 1)),
                    s(name = "a"),
                    s(name = "AB"),
                    s(name = ""),
                    s(name = 1),
                    s(plane = "w"),
                    s(plane = "Y"),
                    s(plane = 1),
                    s(offset = "12"),
                    s(offset = 1e8),
                    s(offset = -1e8),
                    s(offset = null),
                    s(offset = true),
                )
            for (extra in bad) {
                val runner = FakeDrawingRunner(ok())
                call(runner, mapOf("path" to "a.step") + extra).isError shouldBe true
                runner.requests.size shouldBe 0
            }
        }

        "section statistics are rebuilt from checked values and hostile ones are rejected" {
            val good =
                ""","sections":[{"name":"A","direction":"front","parent":"top","visible":4,"hidden":0,""" +
                    """"hatchLines":30,"cutAreaMm2":1000.0}]"""
            val result = call(FakeDrawingRunner(ok(extra = good)), mapOf("path" to "a.step"))
            result.isError shouldNotBe true
            val text = result.structuredContent.toString()
            text shouldContain "\"sections\""
            text shouldContain "\"cutAreaMm2\":1000.0"
            (result.content.single() as TextContent).text shouldContain "section A-A cut area 1000 mm2"
            val badSections =
                listOf(
                    ""","sections":"x"""",
                    ""","sections":[1]""",
                    ""","sections":[{"name":"a","direction":"front","parent":"top","visible":1,"hidden":0,"hatchLines":1,"cutAreaMm2":1.0}]""",
                    ""","sections":[{"name":"A","direction":"front","parent":"nope","visible":1,"hidden":0,"hatchLines":1,"cutAreaMm2":1.0}]""",
                    ""","sections":[{"name":"A","direction":"front","parent":"top","visible":-1,"hidden":0,"hatchLines":1,"cutAreaMm2":1.0}]""",
                    ""","sections":[{"name":"A","direction":"front","parent":"top","visible":1,"hidden":0,"hatchLines":1,"cutAreaMm2":"1"}]""",
                    ""","sections":[{"name":"A","direction":"front","parent":"top","visible":1,"hidden":0,"hatchLines":1,"cutAreaMm2":-1.0}]""",
                    ""","sections":[{"name":"A","direction":"front","parent":"top","visible":1,"hidden":0,"hatchLines":1,"cutAreaMm2":1.0},{"name":"A","direction":"top","parent":"front","visible":1,"hidden":0,"hatchLines":1,"cutAreaMm2":1.0}]""",
                )
            for (extra in badSections) {
                call(FakeDrawingRunner(ok(extra = extra)), mapOf("path" to "a.step")).isError shouldBe true
            }
        }
    })

private fun smallPng(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val image = java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
    javax.imageio.ImageIO.write(image, "png", out)
    return out.toByteArray()
}

/** PNG output of the MCP tool `drawing` (ADR-0181), against a fake runner. */
@OptIn(ExperimentalMcpApi::class)
class McpDrawingPngTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-drawing-png-test").toRealPath()
        Files.writeString(root.resolve("a.kstep.kts"), "// script")
        val png = smallPng()

        suspend fun call(
            runner: FakeDrawingRunner,
            args: Map<String, Any?>,
        ): CallToolResult = drawingClientFor(drawingServerWith(runner, root)).callTool("drawing", args)!!

        "the schema has png_width with its bounds and out lists .png" {
            val tool = drawingClientFor(drawingServerWith(FakeDrawingRunner(), root)).listTools().tools.single()
            val w = tool.inputSchema.properties!!["png_width"]!!.jsonObject
            w["type"]!!.jsonPrimitive.content shouldBe "integer"
            w["minimum"]!!.jsonPrimitive.content shouldBe "800"
            w["maximum"]!!.jsonPrimitive.content shouldBe "8000"
            tool.inputSchema.properties!!["out"]!!
                .jsonObject["description"]!!
                .jsonPrimitive.content shouldContain ".png"
        }

        "a .png out is written, the width reaches the runner and the answer never carries the content" {
            val runner = FakeDrawingRunner(ok(png))
            val result = call(runner, mapOf("path" to "a.kstep.kts", "out" to "o1.png", "png_width" to 1200))
            result.isError shouldBe null
            val req = runner.requests.single()
            req.format shouldBe dev.kstep.mcp.DrawingDocumentFormat.PNG
            req.pngWidth shouldBe 1200
            Files.readAllBytes(root.resolve("o1.png")).toList() shouldBe png.toList()
            result.structuredContent!!["format"]!!.jsonPrimitive.content shouldBe "png"
            (result.structuredContent!!["svg"] == null) shouldBe true
            val noWidth = FakeDrawingRunner(ok(png))
            call(noWidth, mapOf("path" to "a.kstep.kts", "out" to "o2.PNG")).isError shouldBe null
            noWidth.requests.single().pngWidth shouldBe null
        }

        "png_width without a .png out, or with a bad value, is rejected before any worker starts" {
            val bad =
                listOf<Map<String, Any?>>(
                    mapOf("path" to "a.kstep.kts", "png_width" to 1200),
                    mapOf("path" to "a.kstep.kts", "out" to "p.svg", "png_width" to 1200),
                    mapOf("path" to "a.kstep.kts", "out" to "p.png", "png_width" to "1200"),
                    mapOf("path" to "a.kstep.kts", "out" to "p.png", "png_width" to 1200.5),
                    mapOf("path" to "a.kstep.kts", "out" to "p.png", "png_width" to 799),
                    mapOf("path" to "a.kstep.kts", "out" to "p.png", "png_width" to 8001),
                    mapOf("path" to "a.kstep.kts", "out" to "p.png", "png_width" to true),
                )
            for (args in bad) {
                val runner = FakeDrawingRunner(ok(png))
                call(runner, args).isError shouldBe true
                runner.requests.size shouldBe 0
            }
            Files.exists(root.resolve("p.png")) shouldBe false
        }

        "a runner answer that is no valid PNG is invalid_result and writes nothing" {
            val svgAnswer = FakeDrawingRunner(ok(svgOf(200)))
            val args1 = mapOf("path" to "a.kstep.kts", "out" to "bad1.png")
            call(svgAnswer, args1).errorKind() shouldBe "invalid_result"
            val truncated = FakeDrawingRunner(ok(png.copyOf(png.size - 2)))
            val args2 = mapOf("path" to "a.kstep.kts", "out" to "bad2.png")
            call(truncated, args2).errorKind() shouldBe "invalid_result"
            Files.exists(root.resolve("bad1.png")) shouldBe false
            Files.exists(root.resolve("bad2.png")) shouldBe false
        }

        "a .png out never replaces a file" {
            Files.writeString(root.resolve("there.png"), "x")
            val runner = FakeDrawingRunner(ok(png))
            call(runner, mapOf("path" to "a.kstep.kts", "out" to "there.png")).isError shouldBe true
            runner.requests.size shouldBe 0
        }
    })
