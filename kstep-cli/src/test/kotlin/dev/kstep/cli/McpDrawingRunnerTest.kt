package dev.kstep.cli

import dev.kstep.mcp.DrawingDocumentFormat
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
                """"views":$views,"warnings":["w"],"format":"svg","svgBase64":"${b64(svg)}"}"""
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
            String(response.document!!, Charsets.US_ASCII) shouldBe svg
        }

        "a document of another command is no regular end" {
            val other = stepSuccess.replace("\"drawing\",", "\"import\",")
            val response = McpDrawingRunner(30_000, supervisorFactory = lines(other)).draw(stepRequest)
            status(response) shouldBe "error"
            response.document shouldBe null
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
            String(response.document!!, Charsets.US_ASCII) shouldBe svg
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
            response.document shouldBe null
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
            response.document shouldBe null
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

        val pdfText = "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n1 0 obj\nendobj\n%%EOF\n"
        val pdfBytes = pdfText.toByteArray(Charsets.ISO_8859_1)
        val pdfStepSuccess =
            """{"status":"success","command":"drawing","projection":"first_angle","isoMethod":1,"instances":1,""" +
                """"views":$views,"warnings":[],"format":"pdf","pdfBase64":"${java.util.Base64.getEncoder().encodeToString(
                    pdfBytes,
                )}"}"""

        "the argv of a PDF drawing names the pdf format" {
            val pdfRequest = scriptRequest.copy(format = DrawingDocumentFormat.PDF)
            val args = mcpScriptDrawingArgs(pdfRequest, Path.of("/t/drawing.pdf"))
            args[args.indexOf("--format") + 1] shouldBe "drawing-pdf"
            mcpDrawingWorkerArgs(stepRequest.copy(format = DrawingDocumentFormat.PDF)).last() shouldBe "--pdf"
            mcpDrawingWorkerArgs(stepRequest).contains("--pdf") shouldBe false
        }

        "a STEP PDF answer is passed on as bytes" {
            val response =
                McpDrawingRunner(30_000, supervisorFactory = lines(pdfStepSuccess))
                    .draw(stepRequest.copy(format = DrawingDocumentFormat.PDF))
            status(response) shouldBe "success"
            response.document!!.toList() shouldBe pdfBytes.toList()
        }

        "an SVG answer for a PDF request is no result" {
            val response =
                McpDrawingRunner(30_000, supervisorFactory = lines(stepSuccess))
                    .draw(stepRequest.copy(format = DrawingDocumentFormat.PDF))
            response.document shouldBe null
        }

        "a script PDF run reads the pdf the child wrote and checks header and trailer" {
            val pdfRequest = scriptRequest.copy(format = DrawingDocumentFormat.PDF)
            val good =
                McpDrawingRunner(
                    supervisorFactory =
                        lines(scriptSuccess) { command ->
                            val out = Path.of(command[command.indexOf("--out") + 1])
                            out.fileName.toString() shouldBe "drawing.pdf"
                            Files.write(out, pdfBytes)
                        },
                ).draw(pdfRequest)
            status(good) shouldBe "success"
            good.document!!.toList() shouldBe pdfBytes.toList()

            for (bad in listOf(svg.toByteArray(), pdfText.removeSuffix("%%EOF\n").toByteArray(Charsets.ISO_8859_1))) {
                val response =
                    McpDrawingRunner(
                        supervisorFactory =
                            lines(scriptSuccess) { command ->
                                Files.write(Path.of(command[command.indexOf("--out") + 1]), bad)
                            },
                    ).draw(pdfRequest)
                response.document shouldBe null
            }
        }

        "a script PDF above the PDF limit is refused without being read" {
            val response =
                McpDrawingRunner(
                    supervisorFactory =
                        lines(scriptSuccess) { command ->
                            RandomAccessFile(command[command.indexOf("--out") + 1], "rw").use {
                                it.setLength(RenderLimits.DRAWING_MAX_PDF_BYTES + 1L)
                            }
                        },
                ).draw(scriptRequest.copy(format = DrawingDocumentFormat.PDF))
            response.document shouldBe null
        }

        "the argv of a DXF drawing names the drawing-dxf format and the STEP worker gets --dxf" {
            val dxfRequest = scriptRequest.copy(format = DrawingDocumentFormat.DXF)
            val out = Path.of("/t/drawing.dxf")
            val args = mcpScriptDrawingArgs(dxfRequest, out)
            args[args.indexOf("--format") + 1] shouldBe "drawing-dxf"
            args[args.indexOf("--out") + 1] shouldBe out.toString()
            mcpDrawingWorkerArgs(stepRequest.copy(format = DrawingDocumentFormat.DXF)).last() shouldBe "--dxf"
        }

        "a script DXF run reads drawing.dxf and checks head and tail" {
            val dxfText = "0\nSECTION\n2\nHEADER\n0\nENDSEC\n0\nEOF\n"
            val dxfRequest = scriptRequest.copy(format = DrawingDocumentFormat.DXF)
            val good =
                McpDrawingRunner(
                    supervisorFactory =
                        lines(scriptSuccess) { command ->
                            val out = Path.of(command[command.indexOf("--out") + 1])
                            out.fileName.toString() shouldBe "drawing.dxf"
                            Files.write(out, dxfText.toByteArray())
                        },
                ).draw(dxfRequest)
            status(good) shouldBe "success"
            String(good.document!!) shouldBe dxfText
            for (bad in listOf(svg.toByteArray(), dxfText.removeSuffix("0\nEOF\n").toByteArray())) {
                val response =
                    McpDrawingRunner(
                        supervisorFactory =
                            lines(scriptSuccess) { command ->
                                Files.write(Path.of(command[command.indexOf("--out") + 1]), bad)
                            },
                    ).draw(dxfRequest)
                response.document shouldBe null
            }
        }
    })
