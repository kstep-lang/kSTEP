package dev.kstep.cli

import dev.kstep.preview.RenderFormat
import dev.kstep.script.ScriptExportFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/** The export worker of kstep-desktop (ADR-0057) accepts exactly four argument shapes; everything else is exit 2. */
class DesktopExportWorkerTest :
    StringSpec({
        fun parse(vararg args: String) = DesktopExportWorker.parse(args.toList())

        val ok = arrayOf("a.kstep.kts", "--format", "glb", "--out", "/tmp/o.glb", "--output", "json")

        "the three mesh formats become render commands that require geometry" {
            for ((id, format) in listOf(
                "glb" to RenderFormat.GLB,
                "stl" to RenderFormat.STL,
                "3mf" to RenderFormat.THREE_MF,
            )) {
                val command = parse("a.kstep.kts", "--format", id, "--out", "/tmp/o", "--output", "json")
                val render = command.shouldBeInstanceOf<CliCommand.Render>()
                render.format shouldBe format
                render.requireGeometry shouldBe true
                render.jsonOutput shouldBe true
                render.outPath shouldBe "/tmp/o"
                render.withStep shouldBe false
            }
        }

        "step becomes an export command without the require-geometry flag and without validation" {
            val command = parse("a.kstep.kts", "--format", "step", "--out", "/tmp/o.step", "--output", "json")
            val export = command.shouldBeInstanceOf<CliCommand.Export>()
            export.requireGeometry shouldBe false
            export.validate shouldBe false
            export.jsonOutput shouldBe true
            export.outPath shouldBe "/tmp/o.step"
        }

        "dxf and svg become sketch export commands, never with --validate" {
            for ((id, format) in listOf("dxf" to ScriptExportFormat.DXF, "svg" to ScriptExportFormat.SVG)) {
                val command = parse("a.kstep.kts", "--format", id, "--out", "/tmp/o.$id", "--output", "json")
                val sketch = command.shouldBeInstanceOf<CliCommand.ExportSketch>()
                sketch.format shouldBe format
                sketch.scriptPath shouldBe "a.kstep.kts"
                sketch.outPath shouldBe "/tmp/o.$id"
                parse("a.kstep.kts", "--format", id, "--out", "/tmp/o.$id", "--output", "json", "--validate") shouldBe
                    null
                parse("a.kstep.kts", "--format", id, "--out", "/tmp/o.$id", "--output", "json", "--with-step") shouldBe
                    null
                parse("a.kstep.kts", "--format", id, "--out", "-x", "--output", "json") shouldBe null
            }
        }

        "extra flags, a wrong order, missing parts and unknown formats are rejected" {
            parse(*ok, "--with-step") shouldBe null
            parse(*ok, "--tolerance", "0.1") shouldBe null
            parse("a.kstep.kts", "--out", "/tmp/o", "--format", "glb", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "glb", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "dwg", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "glb", "--out", "/tmp/o", "--output", "text") shouldBe null
            parse("a.kstep.kts", "--format", "glb", "--out", "/tmp/o") shouldBe null
            parse() shouldBe null
        }

        "two scripts, a flag as the script and a flag as the output are rejected" {
            parse("a.kstep.kts", "b.kstep.kts", "--format", "glb", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse("--format", "--format", "glb", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "glb", "--out", "--output", "--output", "json") shouldBe null
        }

        "empty and control-character paths are rejected" {
            parse("", "--format", "glb", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "glb", "--out", "", "--output", "json") shouldBe null
            parse("a\u0000.kstep.kts", "--format", "glb", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "glb", "--out", "/tmp/o\n", "--output", "json") shouldBe null
        }

        "a final --validate turns on the model check for step and for the mesh formats" {
            val step =
                parse("a.kstep.kts", "--format", "step", "--out", "/tmp/o.step", "--output", "json", "--validate")
            step.shouldBeInstanceOf<CliCommand.Export>().validate shouldBe true
            val glb = parse(*ok, "--validate")
            glb.shouldBeInstanceOf<CliCommand.Render>().validate shouldBe true
            parse(*ok).shouldBeInstanceOf<CliCommand.Render>().validate shouldBe false
        }

        "--validate anywhere but last, spelled differently, or repeated is rejected" {
            parse("a.kstep.kts", "--format", "glb", "--validate", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--validate", "--format", "glb", "--out", "/tmp/o", "--output", "json") shouldBe null
            parse(*ok, "--Validate") shouldBe null
            parse(*ok, "--validate=true") shouldBe null
            parse(*ok, "--validate", "--validate") shouldBe null
            parse(*ok, "--validate", "--with-step") shouldBe null
            parse(*ok, "validate") shouldBe null
        }

        "the worker's orphan watchdog outlives the export timeout (it must not halt a legitimate export)" {
            (DesktopExportWorker.ORPHAN_ARM_MILLIS > DesktopExportWorker.EXPORT_TIMEOUT_MILLIS) shouldBe true
            DesktopExportWorker.ORPHAN_ARM_MILLIS shouldBe
                DesktopExportWorker.EXPORT_TIMEOUT_MILLIS + ImportWorkerLaunch.ORPHAN_GRACE_MILLIS
            // the import watchdog's own value is lower: using it would halt the worker at 70 s
            (
                ImportWatchdog.resolveTimeoutMillis() + ImportWorkerLaunch.ORPHAN_GRACE_MILLIS <
                    DesktopExportWorker.EXPORT_TIMEOUT_MILLIS
            ) shouldBe true
        }

        "an invalid argument list ends the process with the usage exit code".config(timeout = 120.seconds) {
            val command =
                ImportWorkerLaunch.command(
                    listOf("--bogus"),
                    60_000,
                    mainClass = DesktopExportWorker.MAIN_CLASS,
                    maxHeap = "128m",
                )
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            process.outputStream.close()
            process.inputStream.readAllBytes()
            check(process.waitFor(90, TimeUnit.SECONDS)) { "worker did not end" }
            process.exitValue() shouldBe DesktopExportWorker.USAGE_EXIT_CODE
        }

        val prelude =
            """
            val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            val part = product("P") { name = "P"; frameOfReference = setOf(prodCtx) }.getOrThrow()
            val pf = productDefinitionFormation("P-F") { ofProduct = part }.getOrThrow()
            val pd = productDefinition("P-D") { formation = pf; frameOfReference = defCtx }.getOrThrow()
            """.trimIndent()

        // one real worker JVM: stdout must be exactly one JSON line
        fun runWorker(
            body: String,
            format: String,
        ): Triple<Int, kotlinx.serialization.json.JsonObject, java.nio.file.Path> {
            val dir = Files.createTempDirectory("kstep-export-sketch-worker")
            val script = dir.resolve("s.kstep.kts")
            Files.writeString(script, "$prelude\nstepFile(fileName = \"s.step\") { $body }\n")
            val out = dir.resolve("out.$format")
            val command =
                ImportWorkerLaunch.command(
                    listOf(script.toString(), "--format", format, "--out", out.toString(), "--output", "json"),
                    120_000,
                    mainClass = DesktopExportWorker.MAIN_CLASS,
                    maxHeap = "512m",
                )
            val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            process.outputStream.close()
            val stdout = String(process.inputStream.readAllBytes(), Charsets.UTF_8)
            check(process.waitFor(100, TimeUnit.SECONDS)) { "worker did not end" }
            val lines = stdout.lines().filter { it.isNotBlank() }
            lines.size shouldBe 1
            return Triple(
                process.exitValue(),
                kotlinx.serialization.json.Json.parseToJsonElement(
                    lines.single(),
                ) as kotlinx.serialization.json.JsonObject,
                out,
            )
        }

        val sketchBody =
            "sketchShape(SketchAssignment(pd, listOf(" +
                "SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(10.0, 5.0)), " +
                "SketchCurve.Circle(ProfilePoint(3.0, 3.0), 2.0)), \"sk\"))"

        "the worker writes a DXF and an SVG of the registered sketches and reports their counts".config(
            timeout = 240.seconds,
        ) {
            for (format in listOf("dxf", "svg")) {
                val (exit, json, out) = runWorker(sketchBody, format)
                exit shouldBe 0
                (json["status"] as kotlinx.serialization.json.JsonPrimitive).content shouldBe "success"
                (json["sketchCount"] as kotlinx.serialization.json.JsonPrimitive).content shouldBe "1"
                (json["curveCount"] as kotlinx.serialization.json.JsonPrimitive).content shouldBe "2"
                Files.isRegularFile(out) shouldBe true
                val text = Files.readString(out)
                if (format ==
                    "dxf"
                ) {
                    text.startsWith("0\r\nSECTION") shouldBe true
                } else {
                    text.contains("<svg") shouldBe true
                }
            }
        }

        "a script without a sketch gives sketch_required, exit 1 and no file".config(timeout = 240.seconds) {
            for (format in listOf("dxf", "svg")) {
                val (exit, json, out) = runWorker("", format)
                exit shouldBe 1
                (json["status"] as kotlinx.serialization.json.JsonPrimitive).content shouldBe "error"
                (json["errorKind"] as kotlinx.serialization.json.JsonPrimitive).content shouldBe "sketch_required"
                Files.exists(out) shouldBe false
            }
        }

        "a number the writer refuses gives sketch_export_failed and no file".config(timeout = 240.seconds) {
            val bad =
                "sketchShape(SketchAssignment(pd, listOf(" +
                    "SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(Double.NaN, 5.0))), \"sk\"))"
            val (exit, json, out) = runWorker(bad, "dxf")
            exit shouldBe 1
            (json["errorKind"] as kotlinx.serialization.json.JsonPrimitive).content shouldBe "sketch_export_failed"
            Files.exists(out) shouldBe false
        }
    })
