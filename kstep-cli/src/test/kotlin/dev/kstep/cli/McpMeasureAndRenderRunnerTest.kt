package dev.kstep.cli

import dev.kstep.mcp.MeasureRequest
import dev.kstep.mcp.RenderImageFormat
import dev.kstep.mcp.RenderRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/** The child processes behind `measure` and `render` (ADR-0188): command line, verdicts, bounds; stand-in processes. */
class McpMeasureAndRenderRunnerTest :
    StringSpec({
        fun child(
            vararg childArgs: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ): (Long, Int) -> ImportWorkerSupervisor =
            { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = stdout,
                    start = { command ->
                        seen += command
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

        fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        fun lines(
            vararg text: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ) = child("lines", *text.map(::b64).toTypedArray(), seen = seen)

        fun exiting(
            code: Int,
            vararg text: String,
        ) = child("exit", code.toString(), *text.map(::b64).toTypedArray())

        val measureRequest = MeasureRequest(Path.of("/w/a.step"))
        val renderRequest = RenderRunRequest(Path.of("/w/a.kstep.kts"), RenderImageFormat.PNG, 640, 480)

        "measure: a regular answer is passed through" {
            val ok = """{"status":"success","command":"measure","parts":[],"partsTruncated":false}"""
            val r = McpMeasureReader(30_000, supervisorFactory = lines(ok)).measure(measureRequest)
            r.json!!["status"]!!.jsonPrimitive.content shouldBe "success"
        }

        "measure: the child runs the measure worker with exactly the path" {
            val seen = mutableListOf<List<String>>()
            McpMeasureReader(30_000, supervisorFactory = lines("""{"status":"success"}""", seen = seen))
                .measure(measureRequest)
            val command = seen.single()
            command shouldContain MeasureWorker.MAIN_CLASS
            command.last() shouldBe measureRequest.stepPath.toString()
            command shouldContain "-XX:+ExitOnOutOfMemoryError"
        }

        "measure: garbage on stdout is read_failed" {
            val r = McpMeasureReader(30_000, supervisorFactory = lines("not json")).measure(measureRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
        }

        "measure: a crash exit is a read failure that names no file" {
            val r = McpMeasureReader(30_000, supervisorFactory = exiting(134, "boom")).measure(measureRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
            r.json!!["message"]!!
                .jsonPrimitive.content
                .contains("/w/") shouldBe false
        }

        "measure: a child that outlives the timeout is limit_exceeded".config(timeout = 60.seconds) {
            val r = McpMeasureReader(400, supervisorFactory = child("sleep")).measure(measureRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "measure: output beyond the bound is limit_exceeded".config(timeout = 60.seconds) {
            val r =
                McpMeasureReader(30_000, maxStdoutBytes = 1024, supervisorFactory = child("flood", "100000"))
                    .measure(measureRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "render: the worker arguments carry path, format, out, size and require-geometry" {
            val outPath = Path.of("/tmp/x/render.png")
            val args = mcpRenderWorkerArgs(renderRequest, outPath)
            args.first() shouldBe renderRequest.scriptPath.toString()
            args shouldContain "--require-geometry"
            args shouldContain "json"
            args[args.indexOf("--width") + 1] shouldBe "640"
            args[args.indexOf("--height") + 1] shouldBe "480"
            args[args.indexOf("--format") + 1] shouldBe "png"
            args[args.indexOf("--out") + 1] shouldBe outPath.toString()
        }

        "render: a success without an image file is no result" {
            val r =
                McpRenderRunner(
                    30_000,
                    supervisorFactory = lines("""{"status":"success","command":"render","content":"geometry"}"""),
                ).render(renderRequest)
            r.json shouldBe null
            r.document shouldBe null
        }

        "render: a summary-only success is geometry_unavailable, never an image" {
            val ok = """{"status":"success","command":"render","content":"summary"}"""
            val r = McpRenderRunner(30_000, supervisorFactory = lines(ok)).render(renderRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_unavailable"
            r.document shouldBe null
        }

        "render: a geometry error becomes geometry_unavailable without a card" {
            val e = """{"status":"error","errorKind":"geometry_unavailable","command":"render","fallbackReason":"x"}"""
            val r = McpRenderRunner(30_000, supervisorFactory = exiting(1, e)).render(renderRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_unavailable"
            r.document shouldBe null
        }

        "render: an expectation failure keeps its kind" {
            val e =
                """{"status":"error","command":"render","errorKind":"runtime_error","code":"KSTEP-S-020",""" +
                    """"message":"1 of 1 failed",""" +
                    """"expectations":[{"label":"a","line":2,"check":"volume_between","actual":{"value":1},"expected":{"min":2,"max":3}}]}"""
            val r = McpRenderRunner(30_000, supervisorFactory = exiting(1, e)).render(renderRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "expectation_failed"
        }

        "render: a child that outlives the timeout is a timeout".config(timeout = 60.seconds) {
            val r = McpRenderRunner(400, supervisorFactory = child("sleep")).render(renderRequest)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "timeout"
        }

        "render: the image magic check" {
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
            McpRenderRunner.looksLike(png, RenderImageFormat.PNG) shouldBe true
            McpRenderRunner.looksLike("<svg/>".toByteArray(), RenderImageFormat.PNG) shouldBe false
            McpRenderRunner.looksLike("<svg/>".toByteArray(), RenderImageFormat.SVG) shouldBe true
            McpRenderRunner.looksLike("<html>".toByteArray(), RenderImageFormat.SVG) shouldBe false
            McpRenderRunner.looksLike(ByteArray(0), RenderImageFormat.PNG) shouldBe false
        }

        "MeasureWorker accepts one plain path only" {
            MeasureWorker.parse(listOf("a.step")) shouldBe "a.step"
            MeasureWorker.parse(emptyList()) shouldBe null
            MeasureWorker.parse(listOf("a.step", "b.step")) shouldBe null
            MeasureWorker.parse(listOf("--evil")) shouldBe null
            MeasureWorker.parse(listOf("a\nb.step")) shouldBe null
        }
    })
