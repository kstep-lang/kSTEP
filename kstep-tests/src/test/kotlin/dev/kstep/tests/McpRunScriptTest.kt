package dev.kstep.tests

import dev.kstep.mcp.PmiReadRequest
import dev.kstep.mcp.PmiReadResponse
import dev.kstep.mcp.PmiReader
import dev.kstep.mcp.ScriptRunRequest
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.registerRunScriptTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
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
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

private class FakeRunner(
    var response: ScriptRunResponse = ScriptRunResponse(null),
) : ScriptRunner {
    var last: ScriptRunRequest? = null
    var outExistedDuringRun = false
    var calls = 0

    override suspend fun run(request: ScriptRunRequest): ScriptRunResponse {
        calls++
        last = request
        outExistedDuringRun = Files.isDirectory(request.out.parent)
        return response
    }
}

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(server: Server): Client {
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "run-script-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private class FakePmi(
    var response: PmiReadResponse,
    var fail: Boolean = false,
) : PmiReader {
    val requests = mutableListOf<PmiReadRequest>()
    var existedDuringRead = false

    override suspend fun read(request: PmiReadRequest): PmiReadResponse {
        requests += request
        existedDuringRead = Files.isDirectory(request.stepPath.parent)
        if (fail) error("pmi boom")
        return response
    }
}

private fun serverWith(
    runner: ScriptRunner,
    workDir: Path,
    pmiReader: PmiReader? = null,
): Server {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerRunScriptTool(server, runner, workDir, pmiReader)
    return server
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.errorKind(): String? = structuredContent?.get("errorKind")?.jsonPrimitive?.content

private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

/** The MCP tool `run_script` (ADR-0133), against a fake runner: argument checks, path boundary, result mapping. */
@OptIn(ExperimentalMcpApi::class)
class McpRunScriptTest :
    StringSpec({
        // real path: /tmp and /var are links on macOS, and the tool compares real with normalized paths
        val root = Files.createTempDirectory("kstep-mcp-run-test").toRealPath()
        val script = Files.writeString(root.resolve("a.kstep.kts"), "// a script")
        Files.createDirectories(root.resolve("sub"))
        Files.writeString(root.resolve("sub/b.kstep.kts"), "// b")
        val outside = Files.createTempDirectory("kstep-mcp-outside").toRealPath()
        val outsideScript = Files.writeString(outside.resolve("evil.kstep.kts"), "// evil")
        val linkFile = root.resolve("link.kstep.kts")
        val linkDir = root.resolve("linkdir")
        val symlinks =
            try {
                Files.createSymbolicLink(linkFile, outsideScript)
                Files.createSymbolicLink(linkDir, outside)
                true
            } catch (_: Exception) {
                false
            }

        val ok =
            ScriptRunResponse(
                json(
                    """{"status":"success","rootCount":1,"shapeCount":0,"sketchCount":2,"curveCount":6,
                    "sketches":[{"name":"a","status":"fully_constrained","degreesOfFreedom":0,"curveCount":4},
                    {"name":"b","status":"under_constrained","degreesOfFreedom":2,"curveCount":2}]}""",
                ),
            )

        suspend fun call(
            runner: FakeRunner,
            args: Map<String, Any?>,
        ): CallToolResult = clientFor(serverWith(runner, root)).callTool("run_script", args)!!

        "the tool is not listed without a runner and listed with one" {
            val without = clientFor(buildServer()).listTools().tools.map { it.name }
            without shouldNotContain "run_script"
            without.size shouldBe 20
            val with = clientFor(buildServer(scriptRunner = FakeRunner())).listTools().tools
            with.map { it.name } shouldContain "run_script"
            with.size shouldBe 23
            with.first { it.name == "run_script" }.description!! shouldStartWith
                "Executes the script as local code with your user rights."
        }

        val pmiOk =
            PmiReadResponse(
                json(
                    """{"status":"success","command":"pmi","pmi":{"status":"read","items":[
                    {"kind":"datum","label":"A","stepFaces":[15],"partIndex":null}],"unrecognised":0,"truncated":false}}""",
                ),
            )

        suspend fun callPmi(
            runner: FakeRunner,
            pmi: PmiReader?,
            args: Map<String, Any?>,
        ): CallToolResult = clientFor(serverWith(runner, root, pmi)).callTool("run_script", args)!!

        "include_pmi reads the PMI of the dry-run file before its folder is removed" {
            val runner = FakeRunner(ok)
            val pmi = FakePmi(pmiOk)
            val result = callPmi(runner, pmi, mapOf("path" to "a.kstep.kts", "include_pmi" to true))
            result.isError shouldBe null
            pmi.requests.single().stepPath shouldBe runner.last!!.out
            pmi.existedDuringRead shouldBe true
            Files.exists(runner.last!!.out.parent) shouldBe false
            val block = result.structuredContent!!["pmi"]!!.jsonObject
            block["status"]!!.jsonPrimitive.content shouldBe "read"
            block["items"]!!.jsonArray.size shouldBe 1
            result.structuredContent!!["sketches"]!!.jsonArray.size shouldBe 2
            result.text() shouldContain "PMI: 1 item(s)"
        }

        "include_pmi with out reads the kept file" {
            val runner = FakeRunner(ok)
            val pmi = FakePmi(pmiOk)
            val result =
                callPmi(runner, pmi, mapOf("path" to "a.kstep.kts", "out" to "pmi-kept.step", "include_pmi" to true))
            result.isError shouldBe null
            pmi.requests.single().stepPath shouldBe root.resolve("pmi-kept.step")
        }

        "without include_pmi the answer is unchanged and the reader is not called" {
            val runner = FakeRunner(ok)
            val pmi = FakePmi(pmiOk)
            val with = callPmi(runner, pmi, mapOf("path" to "a.kstep.kts"))
            val without = call(FakeRunner(ok), mapOf("path" to "a.kstep.kts"))
            pmi.requests.size shouldBe 0
            with.structuredContent shouldBe without.structuredContent
            with.structuredContent!!.containsKey("pmi") shouldBe false
            callPmi(runner, pmi, mapOf("path" to "a.kstep.kts", "include_pmi" to false)).structuredContent shouldBe
                without.structuredContent
            pmi.requests.size shouldBe 0
        }

        "include_pmi with a DXF or SVG output is refused before anything runs" {
            val runner = FakeRunner(ok)
            val pmi = FakePmi(pmiOk)
            for (name in listOf("i.dxf", "i.svg")) {
                val result = callPmi(runner, pmi, mapOf("path" to "a.kstep.kts", "out" to name, "include_pmi" to true))
                result.isError shouldBe true
                result.text() shouldContain "include_pmi applies to STEP output only"
            }
            runner.calls shouldBe 0
            pmi.requests.size shouldBe 0
        }

        "include_pmi must be a genuine boolean" {
            val runner = FakeRunner(ok)
            val pmi = FakePmi(pmiOk)
            callPmi(runner, pmi, mapOf("path" to "a.kstep.kts", "include_pmi" to "true")).isError shouldBe true
            callPmi(runner, pmi, mapOf("path" to "a.kstep.kts", "include_pmi" to 1)).isError shouldBe true
            runner.calls shouldBe 0
        }

        "without a reader include_pmi is an unknown argument and not in the schema" {
            val runner = FakeRunner(ok)
            val result = callPmi(runner, null, mapOf("path" to "a.kstep.kts", "include_pmi" to true))
            result.isError shouldBe true
            result.text() shouldContain "unknown argument: include_pmi"
            runner.calls shouldBe 0
            val plain = clientFor(serverWith(runner, root)).listTools().tools.single()
            plain.inputSchema.properties!!.containsKey("include_pmi") shouldBe false
            val withPmi = clientFor(serverWith(runner, root, FakePmi(pmiOk))).listTools().tools.single()
            withPmi.inputSchema.properties!!.containsKey("include_pmi") shouldBe true
        }

        "a failing or unreadable PMI read does not fail the run" {
            for (
            pmi in
            listOf(
                FakePmi(pmiOk, fail = true),
                FakePmi(PmiReadResponse(null)),
                FakePmi(PmiReadResponse(json("""{"status":"error","errorKind":"limit_exceeded","message":"x"}"""))),
            )
            ) {
                val result = callPmi(FakeRunner(ok), pmi, mapOf("path" to "a.kstep.kts", "include_pmi" to true))
                result.isError shouldBe null
                val block = result.structuredContent!!["pmi"]!!.jsonObject
                block["status"]!!.jsonPrimitive.content shouldBe "not_read"
                block["reason"]!!.jsonPrimitive.content shouldBe "the PMI could not be read"
                result.structuredContent!!["sketchCount"]!!.jsonPrimitive.int shouldBe 2
            }
        }

        "the PMI is not read when the script failed or timed out" {
            val pmi = FakePmi(pmiOk)
            callPmi(
                FakeRunner(ScriptRunResponse(null, timedOut = true)),
                pmi,
                mapOf("path" to "a.kstep.kts", "include_pmi" to true),
            ).errorKind() shouldBe "timeout"
            callPmi(
                FakeRunner(ScriptRunResponse(json("""{"status":"error","errorKind":"sketch_required"}"""))),
                pmi,
                mapOf("path" to "a.kstep.kts", "include_pmi" to true),
            ).isError shouldBe true
            pmi.requests.size shouldBe 0
        }

        "a big PMI block and the sketches together stay under 64 KiB and the sketches are kept" {
            val label = "x".repeat(250)
            val datums = (1..3).joinToString(",") { """"${"d".repeat(250)}$it"""" }
            val many =
                (1..500).joinToString(",") {
                    """{"kind":"position","stepFaces":[$it],"zone":0.1,"datums":[$datums],"partIndex":null,"label":"$label"}"""
                }
            val big =
                PmiReadResponse(
                    json(
                        """{"status":"success","pmi":{"status":"read","items":[$many],"unrecognised":0,"truncated":false}}""",
                    ),
                )
            val result = callPmi(FakeRunner(ok), FakePmi(big), mapOf("path" to "a.kstep.kts", "include_pmi" to true))
            val structured = result.structuredContent!!
            (structured.toString().toByteArray().size <= 64 * 1024) shouldBe true
            structured["sketches"]!!.jsonArray.size shouldBe 2
            val block = structured["pmi"]!!.jsonObject
            (block["items"]!!.jsonArray.size < 500) shouldBe true
            block["truncated"]!!.jsonPrimitive.content shouldBe "true"
        }

        "a script in the working folder runs as a dry run and reports its sketches" {
            val runner = FakeRunner(ok)
            val result = call(runner, mapOf("path" to "a.kstep.kts"))
            result.isError shouldBe null
            val s = result.structuredContent!!
            s["status"]!!.jsonPrimitive.content shouldBe "ok"
            s["sketchCount"]!!.jsonPrimitive.int shouldBe 2
            s["sketches"]!!.jsonArray.size shouldBe 2
            s["validated"]!!.jsonPrimitive.content shouldBe "false"
            runner.last!!.scriptPath shouldBe script
            runner.last!!.validateModel shouldBe false
            // the dry run's folder is outside the working folder and gone again
            runner.last!!.out.startsWith(root) shouldBe false
            Files.exists(runner.last!!.out.parent) shouldBe false
        }

        "a script in a subfolder and a ./ path work" {
            call(FakeRunner(ok), mapOf("path" to "sub/b.kstep.kts")).isError shouldBe null
            call(FakeRunner(ok), mapOf("path" to "./a.kstep.kts")).isError shouldBe null
        }

        "out keeps the file name given and passes validate_model on" {
            val runner = FakeRunner(ok)
            val result = call(runner, mapOf("path" to "a.kstep.kts", "out" to "result.step", "validate_model" to true))
            result.isError shouldBe null
            runner.last!!.out shouldBe root.resolve("result.step")
            runner.last!!.validateModel shouldBe true
            result.structuredContent!!["written"]!!.jsonPrimitive.content shouldBe
                root.resolve("result.step").toString()
        }

        "out may be a DXF or an SVG, in any case, and the extension decides the worker format" {
            val runner = FakeRunner(ok)
            for (
            (name, format) in
            listOf(
                "p.dxf" to "dxf",
                "p.svg" to "svg",
                "P.DXF" to "dxf",
                "q.SVG" to "svg",
                "r.STP" to "step",
                "s.stpZ" to "step",
                "r.step" to "step",
            )
            ) {
                val result = call(runner, mapOf("path" to "a.kstep.kts", "out" to name))
                result.isError shouldBe null
                runner.last!!.out shouldBe root.resolve(name)
                runner.last!!.format shouldBe format
            }
            // a dry run stays a STEP run
            call(runner, mapOf("path" to "a.kstep.kts"))
            runner.last!!.format shouldBe "step"
            runner.last!!
                .out.fileName
                .toString() shouldBe "out.step"
        }

        "validate_model with a DXF or SVG output is refused before anything runs" {
            val runner = FakeRunner(ok)
            for (name in listOf("v.dxf", "v.svg")) {
                val result = call(runner, mapOf("path" to "a.kstep.kts", "out" to name, "validate_model" to true))
                result.isError shouldBe true
                result.text() shouldContain "validate_model applies to STEP output only"
            }
            runner.calls shouldBe 0
        }

        "a script without a sketch is reported as sketch_required with no file left" {
            val runner =
                FakeRunner(
                    ScriptRunResponse(json("""{"status":"error","errorKind":"sketch_required","message":"x"}""")),
                )
            val result = call(runner, mapOf("path" to "a.kstep.kts", "out" to "none.dxf"))
            result.isError shouldBe true
            result.errorKind() shouldBe "sketch_required"
            result.text() shouldContain "registers no sketch"
            Files.exists(root.resolve("none.dxf")) shouldBe false
        }

        "a sketch the writer refused is reported as sketch_export_failed with a cleaned message" {
            val runner =
                FakeRunner(
                    ScriptRunResponse(
                        json(
                            """{"status":"error","errorKind":"sketch_export_failed","message":"out.svg: bad\u0007 number"}""",
                        ),
                    ),
                )
            val result = call(runner, mapOf("path" to "a.kstep.kts", "out" to "bad.svg"))
            result.isError shouldBe true
            result.errorKind() shouldBe "sketch_export_failed"
            result.text() shouldContain "could not be written"
            result.text().contains('\u0007') shouldBe false
        }

        "paths outside the working folder are refused and nothing runs" {
            val runner = FakeRunner(ok)
            for (bad in listOf(
                "../x.kstep.kts",
                outsideScript.toString(),
                "sub/../../x.kstep.kts",
                "/etc/passwd",
            )) {
                call(runner, mapOf("path" to bad)).isError shouldBe true
            }
            runner.calls shouldBe 0
        }

        "a wrong extension, a missing file, a folder and odd text are refused" {
            val runner = FakeRunner(ok)
            Files.writeString(root.resolve("plain.txt"), "x")
            for (bad in listOf(
                "plain.txt",
                "missing.kstep.kts",
                "sub",
                "a.kstep.kts\u0000",
                "",
                " ",
                "a".repeat(5000) + ".kstep.kts",
            )) {
                call(runner, mapOf("path" to bad)).isError shouldBe true
            }
            runner.calls shouldBe 0
        }

        "a symbolic link as the file or as a folder on the way is refused" {
            if (symlinks) {
                val runner = FakeRunner(ok)
                call(runner, mapOf("path" to "link.kstep.kts")).isError shouldBe true
                call(runner, mapOf("path" to "linkdir/evil.kstep.kts")).isError shouldBe true
                call(runner, mapOf("path" to "a.kstep.kts", "out" to "linkdir/o.step")).isError shouldBe true
                runner.calls shouldBe 0
            }
        }

        "out is refused when it exists, has another extension, lies outside, or has no folder" {
            val runner = FakeRunner(ok)
            Files.writeString(root.resolve("taken.step"), "x")
            for (bad in listOf(
                "taken.step",
                "o.txt",
                "../o.step",
                "nofolder/o.step",
                "/tmp/o.step",
                "o.glb",
                "o.png",
                "o.dxf.txt",
            )) {
                call(runner, mapOf("path" to "a.kstep.kts", "out" to bad)).isError shouldBe true
            }
            runner.calls shouldBe 0
        }

        "validate_model must be a genuine boolean, also not the string true" {
            val runner = FakeRunner(ok)
            call(runner, mapOf("path" to "a.kstep.kts", "validate_model" to "true")).isError shouldBe true
            call(runner, mapOf("path" to "a.kstep.kts", "validate_model" to 1)).isError shouldBe true
            runner.calls shouldBe 0
        }

        "extra arguments and a missing path are refused" {
            val runner = FakeRunner(ok)
            call(runner, mapOf("path" to "a.kstep.kts", "extra" to "x")).isError shouldBe true
            call(runner, emptyMap()).isError shouldBe true
            call(runner, mapOf("path" to 5)).isError shouldBe true
            runner.calls shouldBe 0
        }

        "a sketch failure is passed through as sketch_failed with the sketch block" {
            val runner =
                FakeRunner(
                    ScriptRunResponse(
                        json(
                            """{"status":"error","errorKind":"sketch_failed","code":"KSTEP-S-010","message":"[KSTEP-S-010] x",
                            "sketch":{"status":"over_constrained","kind":"OVER_CONSTRAINED","degreesOfFreedom":0,
                            "details":["constraint A","constraint B"],"detailsTruncated":false}}""",
                        ),
                        exitCode = 1,
                    ),
                )
            val result = call(runner, mapOf("path" to "a.kstep.kts"))
            result.isError shouldBe true
            result.errorKind() shouldBe "sketch_failed"
            val sketch = result.structuredContent!!["sketch"]!!.jsonObject
            sketch["status"]!!.jsonPrimitive.content shouldBe "over_constrained"
            result.text() shouldContain "constraint A"
        }

        "model validation findings are passed through, limited to 20 lines" {
            val violations = (1..30).joinToString(",") { """{"code":"C$it","message":"m$it"}""" }
            val runner =
                FakeRunner(
                    ScriptRunResponse(
                        json(
                            """{"status":"error","errorKind":"model_validation_failed","findings":[{"entityType":"product","violations":[$violations]}]}""",
                        ),
                        exitCode = 1,
                    ),
                )
            val result = call(runner, mapOf("path" to "a.kstep.kts", "validate_model" to true))
            result.errorKind() shouldBe "model_validation_failed"
            result.structuredContent!!["details"]!!.jsonArray.size shouldBe 20
        }

        "a timeout and an unreadable result become timeout and script_failed" {
            call(
                FakeRunner(ScriptRunResponse(null, timedOut = true)),
                mapOf("path" to "a.kstep.kts"),
            ).errorKind() shouldBe
                "timeout"
            call(FakeRunner(ScriptRunResponse(null, exitCode = 3)), mapOf("path" to "a.kstep.kts")).errorKind() shouldBe
                "script_failed"
        }

        "a compile error is script_failed and carries no worker stderr" {
            val runner =
                FakeRunner(
                    ScriptRunResponse(
                        json(
                            """{"status":"error","errorKind":"compilation_error","diagnostics":[{"severity":"ERROR","message":"Unresolved reference: foo","line":3}]}""",
                        ),
                    ),
                )
            val result = call(runner, mapOf("path" to "a.kstep.kts"))
            result.errorKind() shouldBe "script_failed"
            result.text() shouldContain "line 3: Unresolved reference: foo"
        }

        "a huge worker answer is cut to 64 KiB with truncated=true" {
            val many =
                (1..5000).joinToString(",") {
                    """{"name":"${"n".repeat(
                        150,
                    )}$it","status":"fully_constrained","degreesOfFreedom":0,"curveCount":1}"""
                }
            val runner =
                FakeRunner(
                    ScriptRunResponse(
                        json("""{"status":"success","sketchCount":5000,"curveCount":5000,"sketches":[$many]}"""),
                    ),
                )
            val result = call(runner, mapOf("path" to "a.kstep.kts"))
            val structured = result.structuredContent!!
            (structured.toString().length < 64 * 1024) shouldBe true
            // 64 sketches of at most 200+ characters stay below the bound, so the list is kept but cut to 64
            structured["sketches"]!!.jsonArray.size shouldBe 64
        }

        "the dry-run folder is removed when the runner throws" {
            val dirs = mutableListOf<Path>()
            val runner =
                ScriptRunner { request ->
                    dirs.add(request.out.parent)
                    error("boom")
                }
            val result = clientFor(serverWith(runner, root)).callTool("run_script", mapOf("path" to "a.kstep.kts"))!!
            result.isError shouldBe true
            dirs.size shouldBe 1
            Files.exists(dirs[0]) shouldBe false
        }

        // End to end with the real child JVM (the production runner), through the real tool.
        fun fixture(name: String): String {
            val target = root.resolve(name)
            requireNotNull(McpRunScriptTest::class.java.getResourceAsStream("/$name")) { "missing /$name" }
                .use { input -> Files.copy(input, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
            return name
        }

        suspend fun real(args: Map<String, Any?>): CallToolResult =
            clientFor(serverWith(dev.kstep.cli.McpScriptRunner(), root)).callTool("run_script", args)!!

        "a real script with a hand-built sketch runs in a child process and writes nothing".config(
            timeout = kotlin.time.Duration.parse("120s"),
        ) {
            val result = real(mapOf("path" to fixture("export-sketch-handbuilt.kstep.kts"), "validate_model" to true))
            result.isError shouldBe null
            result.structuredContent!!["sketchCount"]!!.jsonPrimitive.int shouldBe 1
            result.structuredContent!!["validated"]!!.jsonPrimitive.content shouldBe "true"
            Files.exists(root.resolve("export-sketch-handbuilt.step")) shouldBe false
        }

        "a real under-constrained sketch ends as sketch_failed with the sketch block".config(
            timeout = kotlin.time.Duration.parse("120s"),
        ) {
            val result = real(mapOf("path" to fixture("hello-sketch-unconstrained.kstep.kts"), "out" to "never.step"))
            result.errorKind() shouldBe "sketch_failed"
            result.structuredContent!!["sketch"]!!
                .jsonObject["status"]!!
                .jsonPrimitive.content shouldBe
                "under_constrained"
            Files.exists(root.resolve("never.step")) shouldBe false
        }

        "a real run writes out=.stpz compressed, reads its PMI and never replaces it (ADR-0241)".config(
            timeout = kotlin.time.Duration.parse("120s"),
        ) {
            val name = fixture("export-sketch-handbuilt.kstep.kts")
            val client = clientFor(serverWith(dev.kstep.cli.McpScriptRunner(), root, dev.kstep.cli.McpPmiReader()))
            val args = mapOf("path" to name, "out" to "packed.stpz", "include_pmi" to true)
            val result = client.callTool("run_script", args)!!
            result.isError shouldBe null
            result.structuredContent!!["pmi"]!!
                .jsonObject["status"]!!
                .jsonPrimitive.content shouldBe "read"
            val bytes = Files.readAllBytes(root.resolve("packed.stpz"))
            String(
                dev.kstep.geometry.StepContainer
                    .decompress(bytes),
                0,
                13,
            ) shouldBe "ISO-10303-21;"
            client.callTool("run_script", args)!!.isError shouldBe true
            Files.readAllBytes(root.resolve("packed.stpz")) shouldBe bytes
        }

        "a real run with out writes the file and never replaces it".config(
            timeout = kotlin.time.Duration.parse("120s"),
        ) {
            val name = fixture("export-sketch-handbuilt.kstep.kts")
            real(mapOf("path" to name, "out" to "kept.step")).isError shouldBe null
            Files.exists(root.resolve("kept.step")) shouldBe true
            real(mapOf("path" to name, "out" to "kept.step")).isError shouldBe true
        }
        val measured =
            """{"status":"success","shapeCount":1,"sketchCount":0,"curveCount":0,"measurements":{"available":true,"unit":"mm",
            "shapes":[{"name":"box","productDefinitionId":"P-D","line":4,"volume":6000.0,"area":2200.0,
            "boundingBox":{"minX":0,"minY":0,"minZ":0,"maxX":10,"maxY":20,"maxZ":30},
            "centroid":{"x":5,"y":10,"z":15},"centroidKind":"volume","valid":true,"solidCount":1}],
            "shapesTruncated":false,"totals":{"volume":6000.0,"area":2200.0,"boundingBox":null,"allValid":true}},
            "expectations":{"checked":2,"failed":0}}"""

        "measurements of the worker are passed on, rebuilt, with the checked expectations" {
            val result = call(FakeRunner(ScriptRunResponse(json(measured))), mapOf("path" to "a.kstep.kts"))
            result.isError shouldBe null
            val m = result.structuredContent!!["measurements"]!!.jsonObject
            m["available"]!!.jsonPrimitive.content shouldBe "true"
            m["shapes"]!!
                .jsonArray[0]
                .jsonObject["volume"]!!
                .jsonPrimitive.content shouldBe "6000.0"
            m["totals"]!!.jsonObject["allValid"]!!.jsonPrimitive.content shouldBe "true"
            result.structuredContent!!["expectationsChecked"]!!.jsonPrimitive.int shouldBe 2
            result.text() shouldContain "Measured 1 shape(s): total volume 6000.0 mm3, all valid"
        }

        "unavailable measurements keep the reason" {
            val unavailable =
                """{"status":"success","shapeCount":0,"sketchCount":0,"curveCount":0,
                "measurements":{"available":false,"reason":"the script registers no shape(...)"}}"""
            val result = call(FakeRunner(ScriptRunResponse(json(unavailable))), mapOf("path" to "a.kstep.kts"))
            val m = result.structuredContent!!["measurements"]!!.jsonObject
            m["available"]!!.jsonPrimitive.content shouldBe "false"
            m["reason"]!!.jsonPrimitive.content shouldContain "no shape"
            result.text() shouldContain "Measurements not available"
        }

        "hostile measurements are rebuilt: strings as numbers dropped, lists and names cut" {
            val shapes =
                (1..10_000).joinToString(",") {
                    """{"name":"${"n".repeat(
                        3,
                    )}","volume":"NaN","area":"1","valid":"yes","boundingBox":{"minX":"0"},"evil":"x"}"""
                }
            val huge = "x".repeat(1_000_000)
            val hostile =
                """{"status":"success","shapeCount":1,"measurements":{"available":true,
                "shapes":[{"name":"$huge","volume":1e999,"centroidKind":"bogus"},$shapes],
                "totals":{"volume":"NaN","evil":1}}}"""
            val result = call(FakeRunner(ScriptRunResponse(json(hostile))), mapOf("path" to "a.kstep.kts"))
            result.isError shouldBe null
            val m = result.structuredContent!!["measurements"]!!.jsonObject
            val list = m["shapes"]!!.jsonArray
            list.size shouldBe 64
            m["shapesTruncated"]!!.jsonPrimitive.content shouldBe "true"
            list[0]
                .jsonObject["name"]!!
                .jsonPrimitive.content.length shouldBe 200
            list[1].jsonObject["volume"]!!.toString() shouldBe "null"
            list[1].jsonObject["valid"]!!.toString() shouldBe "null"
            list[1].jsonObject.containsKey("evil") shouldBe false
            list[0].jsonObject["centroidKind"]!!.toString() shouldBe "null"
            m["totals"]!!.jsonObject["volume"]!!.toString() shouldBe "null"
            m["totals"]!!.jsonObject.containsKey("evil") shouldBe false
            (
                result.structuredContent
                    .toString()
                    .toByteArray()
                    .size <= 64 * 1024
            ) shouldBe true
        }

        "a failed expectation ends as expectation_failed with cleaned values" {
            val failed =
                """{"status":"error","errorKind":"runtime_error","code":"KSTEP-S-020",
                "message":"[KSTEP-S-020] 1 of 3 expectation(s) failed: volume_between of 'box' is 6000.0, expected 1.0..2.0",
                "expectations":[{"label":"box","line":10,"check":"volume_between","actual":{"value":6000.0},
                "expected":{"min":1.0,"max":2.0},"x":1},
                {"label":"x","check":"not_a_check","actual":{},"expected":{}},
                {"label":"p","check":"centroid_near","actual":{"x":"NaN","y":2},"expected":{"x":0,"y":0,"z":0,"tolerance":1}}]}"""
            val result = call(FakeRunner(ScriptRunResponse(json(failed), exitCode = 1)), mapOf("path" to "a.kstep.kts"))
            result.isError shouldBe true
            result.errorKind() shouldBe "expectation_failed"
            val list = result.structuredContent!!["expectations"]!!.jsonArray
            list.size shouldBe 2
            list[0]
                .jsonObject["actual"]!!
                .jsonObject["value"]!!
                .jsonPrimitive.content shouldBe "6000.0"
            list[0]
                .jsonObject["expected"]!!
                .jsonObject["max"]!!
                .jsonPrimitive.content shouldBe "2.0"
            list[1].jsonObject["actual"]!!.jsonObject.containsKey("x") shouldBe false
            result.text() shouldContain "expectation_failed"
        }
    })
