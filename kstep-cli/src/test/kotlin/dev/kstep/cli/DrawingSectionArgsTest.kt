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

        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        "the CLI parses --section; the default is null" {
            cli("--section", "A:y=12.5").shouldBeInstanceOf<CliCommand.Drawing>().sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 12.5))
            cli("--section", "B:top=-3").shouldBeInstanceOf<CliCommand.Drawing>().sections shouldBe
                listOf(DrawingSection("B", SectionAxis.Z, -3.0))
            cli().shouldBeInstanceOf<CliCommand.Drawing>().sections shouldBe emptyList()
        }

        "--section may be repeated up to four times; a duplicate name, a duplicate plane and a fifth are usage errors" {
            cli("--section", "A:y=1", "--section", "B:x=2").shouldBeInstanceOf<CliCommand.Drawing>().sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 1.0), DrawingSection("B", SectionAxis.X, 2.0))
            cli("--section", "A:y=1", "--section", "A:x=2").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--section", "A:y=1", "--section", "B:front=1").shouldBeInstanceOf<CliCommand.UsageError>()
            val five = listOf("A", "B", "C", "D", "E").flatMapIndexed { i, n -> listOf("--section", "$n:x=$i") }
            cli(*five.toTypedArray()).shouldBeInstanceOf<CliCommand.UsageError>()
            cli(*five.take(8).toTypedArray()).shouldBeInstanceOf<CliCommand.Drawing>().sections.size shouldBe 4
        }

        "the worker parsers and runners carry several sections in order" {
            val two = listOf("--section", "A:y=1.5", "--section", "B:x=2.5")
            parseDrawingWorkerArgs(listOf("a.step") + two)!!.sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 1.5), DrawingSection("B", SectionAxis.X, 2.5))
            parseDrawingWorkerArgs(listOf("a.step", "--section", "A:y=1", "--section", "B:y=1")) shouldBe null
            val d = cli(*two.toTypedArray()).shouldBeInstanceOf<CliCommand.Drawing>()
            drawingWorkerArgs(d.copy(inputPath = "a.step")) shouldBe listOf("a.step") + two
            val src = Path.of("w", "a.step")
            val r =
                DrawingRunRequest(
                    src,
                    true,
                    null,
                    null,
                    false,
                    sections = listOf(DrawingSectionArg("A", "front", 1.5), DrawingSectionArg("B", "x", 2.5)),
                )
            mcpDrawingWorkerArgs(r) shouldBe listOf(src.toString(), "--section", "A:front=1.5", "--section", "B:x=2.5")
            parseDrawingWorkerArgs(mcpDrawingWorkerArgs(r))!!.sections.size shouldBe 2
            val sec =
                """{"name":"A","direction":"front","parent":"top","visible":4,""" +
                    """"hidden":1,"hatchLines":9,"cutAreaMm2":1.0}"""
            val sec2 = sec.replace("\"A\"", "\"B\"")
            decodeSectionLines(
                kotlinx.serialization.json.Json
                    .parseToJsonElement("[$sec,$sec2]"),
            )!!.size shouldBe 2
            decodeSectionLines(
                kotlinx.serialization.json.Json
                    .parseToJsonElement("[$sec,$sec]"),
            ) shouldBe null
        }

        "hostile CLI combinations are usage errors" {
            cli("--section").shouldBeInstanceOf<CliCommand.UsageError>()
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
                cli("--section", bad).shouldBeInstanceOf<CliCommand.UsageError>()
            }
        }

        "the worker parser is strict and round-trips the validated command" {
            parseDrawingWorkerArgs(listOf("a.step", "--section", "A:y=12.5"))!!.sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 12.5))
            parseDrawingWorkerArgs(listOf("a.step"))!!.sections shouldBe emptyList()
            parseDrawingWorkerArgs(listOf("a.step", "--section")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--section", "a:y=1")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--section", "A:y=1", "--section", "A:y=1")) shouldBe null
            for (offset in listOf(12.5, -0.1, 1e7, 1.0E-5, 100.0)) {
                val d = cli("--section", "C:side=$offset").shouldBeInstanceOf<CliCommand.Drawing>()
                val argv = drawingWorkerArgs(d.copy(inputPath = "a.step"))
                parseDrawingWorkerArgs(argv)!!.sections shouldBe listOf(DrawingSection("C", SectionAxis.X, offset))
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
                .sections shouldBe listOf(DrawingSection("A", SectionAxis.Z, 5.0))
            DesktopExportWorker
                .parse(listOf(*base))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .sections shouldBe emptyList()
            DesktopExportWorker.parse(listOf(*base, "--section", "x:z=5")) shouldBe null
            DesktopExportWorker.parse(listOf(*base, "--section", "A:z=5", "--section", "A:z=5")) shouldBe null
        }

        "the MCP runner appends the option only when set" {
            val src = Path.of("w", "a.step")
            val r =
                DrawingRunRequest(
                    src,
                    true,
                    null,
                    null,
                    false,
                    sections = listOf(DrawingSectionArg("A", "front", 12.5)),
                )
            mcpDrawingWorkerArgs(r) shouldBe listOf(src.toString(), "--section", "A:front=12.5")
            mcpScriptDrawingArgs(r.copy(stepInput = false), Path.of("t", "o.svg")).takeLast(2) shouldBe
                listOf("--section", "A:front=12.5")
            parseDrawingWorkerArgs(mcpDrawingWorkerArgs(r))!!.sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 12.5))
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
