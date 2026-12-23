package dev.kstep.cli

import dev.kstep.mcp.DrawingRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path

/** ADR-0180: `--centerlines` in the CLI, the STEP worker, the export worker and the MCP runner. */
class DrawingCenterlinesArgsTest :
    StringSpec({
        val usage = CliCommand.ShowUsage(1)

        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        "the CLI parses --centerlines once; the default is false" {
            cli("--centerlines").shouldBeInstanceOf<CliCommand.Drawing>().centerlines shouldBe true
            cli().shouldBeInstanceOf<CliCommand.Drawing>().centerlines shouldBe false
            cli("--centerlines", "--centerlines") shouldBe usage
        }

        "the worker parser is strict and round-trips the validated command" {
            parseDrawingWorkerArgs(listOf("a.step", "--centerlines"))!!.centerlines shouldBe true
            parseDrawingWorkerArgs(listOf("a.step"))!!.centerlines shouldBe false
            parseDrawingWorkerArgs(listOf("a.step", "--centerlines", "--centerlines")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--centerlines", "yes")) shouldBe null
            val d = cli("--centerlines").shouldBeInstanceOf<CliCommand.Drawing>()
            val argv = drawingWorkerArgs(d.copy(inputPath = "a.step"))
            argv shouldBe listOf("a.step", "--centerlines")
            parseDrawingWorkerArgs(argv)!!.centerlines shouldBe true
            drawingWorkerArgs(d.copy(inputPath = "a.step", centerlines = false)) shouldBe listOf("a.step")
        }

        "the export worker accepts the flag through the shared parser, and only once" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "o.svg", "--output", "json")
            DesktopExportWorker
                .parse(listOf(*base, "--centerlines"))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .centerlines shouldBe true
            DesktopExportWorker
                .parse(listOf(*base))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .centerlines shouldBe false
            DesktopExportWorker.parse(listOf(*base, "--centerlines", "--centerlines")) shouldBe null
        }

        "the MCP runner appends the option only when set" {
            val src = Path.of("w", "a.step")
            val r = DrawingRunRequest(src, true, null, null, false, centerlines = true)
            mcpDrawingWorkerArgs(r) shouldBe listOf(src.toString(), "--centerlines")
            mcpScriptDrawingArgs(r.copy(stepInput = false), Path.of("t", "o.svg")).last() shouldBe "--centerlines"
            mcpDrawingWorkerArgs(DrawingRunRequest(src, true, null, null, false)) shouldBe listOf(src.toString())
            mcpScriptDrawingArgs(DrawingRunRequest(src, false, null, null, false), Path.of("t", "o.svg"))
                .contains("--centerlines") shouldBe false
        }
    })
