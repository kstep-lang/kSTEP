package dev.kstep.tests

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

private fun serverWith(
    runner: ScriptRunner,
    workDir: Path,
): Server {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerRunScriptTool(server, runner, workDir)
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
            with.size shouldBe 21
            with.first { it.name == "run_script" }.description!! shouldStartWith
                "Executes the script as local code with your user rights."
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

        "a real run with out writes the file and never replaces it".config(
            timeout = kotlin.time.Duration.parse("120s"),
        ) {
            val name = fixture("export-sketch-handbuilt.kstep.kts")
            real(mapOf("path" to name, "out" to "kept.step")).isError shouldBe null
            Files.exists(root.resolve("kept.step")) shouldBe true
            real(mapOf("path" to name, "out" to "kept.step")).isError shouldBe true
        }
    })
