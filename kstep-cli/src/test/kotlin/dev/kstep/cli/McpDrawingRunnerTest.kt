package dev.kstep.cli

import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.render.RenderLimits
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.jsonPrimitive
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/** The child processes behind the MCP tool `drawing` (ADR-0168): command lines, verdicts, bounds; stand-in processes. */
class McpDrawingRunnerTest :
    StringSpec({
        val stepRequest = DrawingRunRequest(Path.of("/w/a.step"), true, null, null, false)
        val scriptRequest = DrawingRunRequest(Path.of("/w/a.kstep.kts"), false, null, null, false)

        fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        /** A supervisor whose child is a stand-in; [beforeStart] sees the command (it may write the `--out` file). */
        fun child(
            vararg childArgs: String,
            maxStdout: Int? = null,
            beforeStart: (List<String>) -> Unit = {},
        ): (Long, Int) -> ImportWorkerSupervisor =
            { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = maxStdout ?: stdout,
                    start = { command ->
                        beforeStart(command)
                        ProcessBuilder(
                            listOf(
                                ImportWorkerLaunch.javaExecutable(),
                                "-Xmx64m",
                                "-cp",
                                System.getProperty("java.class.path"),
                                FakeScriptChild::class.java.name,
                            ) + childArgs,
                        ).start()
                    },
                )
            }

        fun lines(
            vararg text: String,
            beforeStart: (List<String>) -> Unit = {},
        ) = child("lines", *text.map(::b64).toTypedArray(), beforeStart = beforeStart)

        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>"
        val views =
            """[{"view":"front","direction":"minus_y","visible":4,"hidden":1}]"""
        val stepSuccess =
            """{"status":"success","command":"drawing","projection":"first_angle","isoMethod":1,"instances":1,""" +
                """"views":$views,"warnings":["w"],"svgBase64":"${b64(svg)}"}"""
        val scriptSuccess =
            """{"status":"success","command":"export","format":"drawing","projection":"first_angle","isoMethod":1,""" +
                """"instances":1,"views":$views,"warnings":[],"bytes":${svg.length}}"""

        fun status(response: dev.kstep.mcp.DrawingRunResponse) = response.json!!["status"]!!.jsonPrimitive.content

        fun kind(response: dev.kstep.mcp.DrawingRunResponse) = response.json!!["errorKind"]!!.jsonPrimitive.content

        "the argv is only a path, a format, an out file and enum ids" {
            val full = DrawingRunRequest(Path.of("/w/a.kstep.kts"), false, listOf("front", "top"), "third_angle", false)
            mcpDrawingWorkerArgs(full.copy(sourcePath = Path.of("/w/a.step"), stepInput = true)) shouldBe
                listOf(Path.of("/w/a.step").toString(), "--projection", "third", "--views", "front,top")
            mcpScriptDrawingArgs(full, Path.of("/t/drawing.svg")) shouldBe
                listOf(
                    Path.of("/w/a.kstep.kts").toString(),
                    "--format",
                    "drawing",
                    "--out",
                    Path.of("/t/drawing.svg").toString(),
                    "--output",
                    "json",
                    "--projection",
                    "third",
                    "--views",
                    "front,top",
                )
            mcpScriptDrawingArgs(scriptRequest.copy(addIsometric = true), Path.of("/t/o.svg")).last() shouldBe
                "--isometric"
            mcpDrawingWorkerArgs(stepRequest) shouldBe listOf(Path.of("/w/a.step").toString())
        }

        "a regular answer of the STEP worker becomes the normalised json and the svg" {
            val response = McpDrawingRunner(30_000, supervisorFactory = lines(stepSuccess)).draw(stepRequest)
            status(response) shouldBe "success"
            response.json!!["projection"]!!.jsonPrimitive.content shouldBe "first_angle"
            String(response.svg!!, Charsets.US_ASCII) shouldBe svg
        }

        "a document of another command is no regular end" {
            val other = stepSuccess.replace("\"drawing\",", "\"import\",")
            val response = McpDrawingRunner(30_000, supervisorFactory = lines(other)).draw(stepRequest)
            status(response) shouldBe "error"
            response.svg shouldBe null
        }

        "garbage on stdout is an error and the child's stderr never appears" {
            val response =
                McpDrawingRunner(
                    30_000,
                    supervisorFactory = child("errexit", "134", b64("SECRET-STDERR-TEXT"), b64("not json")),
                ).draw(stepRequest)
            status(response) shouldBe "error"
            response.json.toString() shouldNotContain "SECRET-STDERR-TEXT"
        }

        "an error document of the STEP worker keeps its kind" {
            val error = """{"status":"error","command":"drawing","errorKind":"drawing_no_shape","message":"none"}"""
            val response =
                McpDrawingRunner(30_000, supervisorFactory = child("exit", "1", b64(error))).draw(stepRequest)
            kind(response) shouldBe "drawing_no_shape"
        }

        "a child that outlives the timeout is killed and reported as timeout".config(timeout = 60.seconds) {
            val response = McpDrawingRunner(400, supervisorFactory = child("sleep")).draw(stepRequest)
            kind(response) shouldBe "timeout"
        }

        "a script child that outlives the timeout is reported as timeout".config(timeout = 60.seconds) {
            val response =
                McpDrawingRunner(scriptTimeoutMillis = 400, supervisorFactory = child("sleep")).draw(scriptRequest)
            kind(response) shouldBe "timeout"
        }

        "a child that prints more than the bound is limit_exceeded".config(timeout = 60.seconds) {
            val response =
                McpDrawingRunner(
                    30_000,
                    supervisorFactory = child("flood", "3000000", maxStdout = 1024),
                ).draw(stepRequest)
            kind(response) shouldBe "limit_exceeded"
        }

        "a script run reads the svg the child wrote and removes the temp folder" {
            val outs = mutableListOf<Path>()
            val response =
                McpDrawingRunner(
                    supervisorFactory =
                        lines(scriptSuccess) { command ->
                            val out = Path.of(command[command.indexOf("--out") + 1])
                            outs.add(out)
                            Files.writeString(out, svg)
                        },
                ).draw(scriptRequest)
            status(response) shouldBe "success"
            String(response.svg!!, Charsets.US_ASCII) shouldBe svg
            Files.exists(outs.single().parent) shouldBe false
        }

        "the script child gets the export worker with the drawing format" {
            val seen = mutableListOf<List<String>>()
            McpDrawingRunner(supervisorFactory = lines(scriptSuccess) { seen += it }).draw(scriptRequest)
            val command = seen.single()
            command.contains(DesktopExportWorker.MAIN_CLASS) shouldBe true
            command[command.indexOf("--format") + 1] shouldBe "drawing"
        }

        "a script run whose file is missing has no result" {
            val response = McpDrawingRunner(supervisorFactory = lines(scriptSuccess)).draw(scriptRequest)
            response.json shouldBe null
            response.svg shouldBe null
        }

        "a script file above the svg limit is refused without being read" {
            val outs = mutableListOf<Path>()
            val response =
                McpDrawingRunner(
                    supervisorFactory =
                        lines(scriptSuccess) { command ->
                            val out = Path.of(command[command.indexOf("--out") + 1])
                            outs.add(out)
                            RandomAccessFile(out.toFile(), "rw").use {
                                it.setLength(
                                    RenderLimits.DRAWING_MAX_SVG_BYTES + 1L,
                                )
                            }
                        },
                ).draw(scriptRequest)
            response.json shouldBe null
            response.svg shouldBe null
            Files.exists(outs.single().parent) shouldBe false
        }

        "a script error document is passed on with its kind and diagnostics" {
            val error =
                """{"status":"error","command":"export","errorKind":"compilation_error","code":"X",""" +
                    """"diagnostics":[{"severity":"ERROR","message":"unresolved reference","line":1,"column":2}]}"""
            val response =
                McpDrawingRunner(supervisorFactory = child("exit", "1", b64(error))).draw(scriptRequest)
            kind(response) shouldBe "compilation_error"
            response.json!!["lines"] shouldNotBe null
        }
    })
