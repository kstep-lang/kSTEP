package dev.kstep.cli

import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.mcp.DrawingRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path

/** ADR-0170: `--sheet`, `--orientation` and `--scale` in the CLI, the worker, the export worker and the MCP runner. */
class DrawingSheetScaleArgsTest :
    StringSpec({

        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        "the CLI parses sheet, orientation and scale" {
            val d =
                cli(
                    "--sheet",
                    "a3",
                    "--orientation",
                    "portrait",
                    "--scale",
                    "1:2",
                ).shouldBeInstanceOf<CliCommand.Drawing>()
            d.sheet shouldBe DrawingSheet(SheetSize.A3, SheetOrientation.PORTRAIT)
            d.scale shouldBe ScaleChoice.parse("1:2")
            val e = cli("--sheet", "A4").shouldBeInstanceOf<CliCommand.Drawing>()
            e.sheet shouldBe DrawingSheet(SheetSize.A4, SheetOrientation.LANDSCAPE)
            e.scale shouldBe null
            val f = cli("--scale", "auto").shouldBeInstanceOf<CliCommand.Drawing>()
            f.sheet shouldBe null
            f.scale shouldBe ScaleChoice.Auto
            cli().shouldBeInstanceOf<CliCommand.Drawing>().let { (it.sheet to it.scale) shouldBe (null to null) }
        }

        "hostile CLI combinations are usage errors" {
            cli("--sheet", "A5").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--sheet", "a3x").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--sheet").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--sheet", "A4", "--sheet", "A3").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--orientation", "portrait").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--sheet", "A4", "--orientation", "sideways").shouldBeInstanceOf<CliCommand.UsageError>()
            cli(
                "--sheet",
                "A4",
                "--orientation",
                "portrait",
                "--orientation",
                "landscape",
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--scale", "1:3").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--scale").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--scale", "1:2", "--scale", "1:5").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--scale", " 1:2").shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "the worker parser is strict, order independent and round-trips the validated command" {
            val a =
                parseDrawingWorkerArgs(
                    listOf("a.step", "--scale", "1:5", "--orientation", "portrait", "--sheet", "A2"),
                )!!
            a.sheet shouldBe DrawingSheet(SheetSize.A2, SheetOrientation.PORTRAIT)
            a.scale shouldBe ScaleChoice.parse("1:5")
            parseDrawingWorkerArgs(listOf("a.step", "--orientation", "portrait")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--sheet", "A9")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--scale", "1:5", "--scale", "1:5")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--sheet", "A4", "--sheet", "A4")) shouldBe null
            val d = cli("--sheet", "A1", "--scale", "auto").shouldBeInstanceOf<CliCommand.Drawing>()
            val argv = drawingWorkerArgs(d.copy(inputPath = "a.step"))
            argv shouldBe listOf("a.step", "--sheet", "A1", "--orientation", "landscape", "--scale", "auto")
            val back = parseDrawingWorkerArgs(argv)!!
            back.sheet shouldBe d.sheet
            back.scale shouldBe d.scale
        }

        "the export worker accepts the flags through the shared parser" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "/tmp/o.svg", "--output", "json")
            val d =
                DesktopExportWorker
                    .parse(listOf(*base, "--sheet", "A3", "--scale", "1:2"))
                    .shouldBeInstanceOf<CliCommand.ExportDrawing>()
            d.sheet shouldBe DrawingSheet(SheetSize.A3)
            d.scale shouldBe ScaleChoice.parse("1:2")
            DesktopExportWorker.parse(listOf(*base, "--orientation", "portrait")) shouldBe null
            DesktopExportWorker.parse(listOf(*base, "--scale", "7:3")) shouldBe null
        }

        "the MCP runner puts the three values on the command line" {
            val r =
                DrawingRunRequest(
                    Path.of("/w/a.step"),
                    true,
                    null,
                    null,
                    false,
                    sheet = "A3",
                    orientation = "portrait",
                    scale = "1:2",
                )
            mcpDrawingWorkerArgs(r) shouldBe
                listOf(Path.of("/w/a.step").toString(), "--sheet", "A3", "--orientation", "portrait", "--scale", "1:2")
            mcpScriptDrawingArgs(r.copy(stepInput = false), Path.of("/t/o.svg")).takeLast(6) shouldBe
                listOf("--sheet", "A3", "--orientation", "portrait", "--scale", "1:2")
            mcpDrawingWorkerArgs(DrawingRunRequest(Path.of("/w/a.step"), true, null, null, false)) shouldBe
                listOf(Path.of("/w/a.step").toString())
        }

        "the worker result echoes scale and sheet only when valid" {
            val svg =
                java.util.Base64
                    .getEncoder()
                    .encodeToString("<svg/>".toByteArray())

            fun result(extra: String) =
                (
                    """{"status":"success","command":"drawing","projection":"first_angle","isoMethod":1,""" +
                        """"instances":1,""" +
                        """"views":[{"view":"front","direction":"front","visible":1,"hidden":0}],"warnings":[],""" +
                        """"format":"svg","svgBase64":"$svg"$extra}"""
                ).toByteArray()
            val ok = decodeDrawingWorkerResult(result(""","scale":"1:2","sheet":"A3 landscape""""))
            ok.shouldBeInstanceOf<DrawingWorkerResult.Success>().let {
                it.scale shouldBe "1:2"
                it.sheet shouldBe "A3 landscape"
            }
            decodeDrawingWorkerResult(result(""","scale":"1:3","sheet":"A9 x""""))
                .shouldBeInstanceOf<DrawingWorkerResult.Success>()
                .let {
                    it.scale shouldBe "1:1"
                    it.sheet shouldBe null
                }
            decodeDrawingWorkerResult(result(""))
                .shouldBeInstanceOf<DrawingWorkerResult.Success>()
                .scale shouldBe "1:1"
        }
    })
