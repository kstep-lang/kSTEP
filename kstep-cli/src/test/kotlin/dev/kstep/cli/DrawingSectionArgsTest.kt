package dev.kstep.cli

import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.mcp.DrawingSectionArg
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path

/** ADR-0176: `--section NAME:PLANE=OFFSET` in the CLI, the STEP worker, the export worker and the MCP runner. */
class DrawingSectionArgsTest :
    StringSpec({
        val usage = CliCommand.ShowUsage(1)

        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        "the CLI parses --section; the default is null" {
            cli("--section", "A:y=12.5").shouldBeInstanceOf<CliCommand.Drawing>().section shouldBe
                DrawingSection("A", SectionAxis.Y, 12.5)
            cli("--section", "B:top=-3").shouldBeInstanceOf<CliCommand.Drawing>().section shouldBe
                DrawingSection("B", SectionAxis.Z, -3.0)
            cli().shouldBeInstanceOf<CliCommand.Drawing>().section shouldBe null
        }

        "hostile CLI combinations are usage errors" {
            cli("--section") shouldBe usage
            cli("--section", "A:y=1", "--section", "B:x=2") shouldBe usage
            for (bad in listOf(
                "a:y=1",
                "AB:y=1",
                "A:w=1",
                "A:y",
                "A=1",
                "A:y=",
                "A:y=NaN",
                "A:y=1e9",
                "A:y=1:2",
                ":y=1",
                "A:y=--1",
            )) {
                cli("--section", bad) shouldBe usage
            }
        }

        "the worker parser is strict and round-trips the validated command" {
            parseDrawingWorkerArgs(listOf("a.step", "--section", "A:y=12.5"))!!.section shouldBe
                DrawingSection("A", SectionAxis.Y, 12.5)
            parseDrawingWorkerArgs(listOf("a.step"))!!.section shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--section")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--section", "a:y=1")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--section", "A:y=1", "--section", "A:y=1")) shouldBe null
            for (offset in listOf(12.5, -0.1, 1e7, 1.0E-5, 100.0)) {
                val d = cli("--section", "C:side=$offset").shouldBeInstanceOf<CliCommand.Drawing>()
                val argv = drawingWorkerArgs(d.copy(inputPath = "a.step"))
                parseDrawingWorkerArgs(argv)!!.section shouldBe DrawingSection("C", SectionAxis.X, offset)
            }
            drawingWorkerArgs(
                (cli() as CliCommand.Drawing).copy(inputPath = "a.step"),
            ) shouldBe listOf("a.step")
        }

        "the export worker accepts the flag through the shared parser, and only once" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "o.svg", "--output", "json")
            DesktopExportWorker
                .parse(listOf(*base, "--section", "A:z=5"))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .section shouldBe DrawingSection("A", SectionAxis.Z, 5.0)
            DesktopExportWorker
                .parse(listOf(*base))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .section shouldBe null
            DesktopExportWorker.parse(listOf(*base, "--section", "x:z=5")) shouldBe null
            DesktopExportWorker.parse(listOf(*base, "--section", "A:z=5", "--section", "A:z=5")) shouldBe null
        }

        "the MCP runner appends the option only when set" {
            val src = Path.of("w", "a.step")
            val r = DrawingRunRequest(src, true, null, null, false, section = DrawingSectionArg("A", "front", 12.5))
            mcpDrawingWorkerArgs(r) shouldBe listOf(src.toString(), "--section", "A:front=12.5")
            mcpScriptDrawingArgs(r.copy(stepInput = false), Path.of("t", "o.svg")).takeLast(2) shouldBe
                listOf("--section", "A:front=12.5")
            parseDrawingWorkerArgs(mcpDrawingWorkerArgs(r))!!.section shouldBe DrawingSection("A", SectionAxis.Y, 12.5)
            mcpDrawingWorkerArgs(DrawingRunRequest(src, true, null, null, false)) shouldBe listOf(src.toString())
        }

        "the worker answer decodes sections strictly" {
            val ok =
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """[{"name":"A","direction":"front","parent":"top","visible":4,"hidden":1,"hatchLines":9,"cutAreaMm2":10.5}]""",
                )
            decodeSectionLines(ok)!!.single().cutAreaMm2 shouldBe 10.5
            decodeSectionLines(null) shouldBe emptyList()
            for (bad in listOf(
                "1",
                "[1]",
                """[{"name":"a"}]""",
                """[{"name":"A","direction":"front","parent":"top","visible":4,"hidden":1,"hatchLines":9,"cutAreaMm2":"x"}]""",
            )) {
                decodeSectionLines(
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(bad),
                ) shouldBe null
            }
        }
    })
