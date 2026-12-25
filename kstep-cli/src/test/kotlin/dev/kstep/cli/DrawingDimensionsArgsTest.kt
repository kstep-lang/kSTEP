package dev.kstep.cli

import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.mcp.DrawingRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path

/** ADR-0172: `--dimensions overall` in the CLI, the STEP worker, the export worker and the MCP runner. */
class DrawingDimensionsArgsTest :
    StringSpec({

        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        "the CLI parses --dimensions overall; the default is null" {
            cli("--dimensions", "overall")
                .shouldBeInstanceOf<CliCommand.Drawing>()
                .dimensions shouldBe DrawingDimensions.OVERALL
            cli().shouldBeInstanceOf<CliCommand.Drawing>().dimensions shouldBe null
        }

        "hostile CLI combinations are usage errors" {
            cli("--dimensions").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--dimensions", "foo").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--dimensions", "Overall").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--dimensions", "none").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--dimensions", "overall", "--dimensions", "overall").shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "the worker parser is strict and round-trips the validated command" {
            parseDrawingWorkerArgs(listOf("a.step", "--dimensions", "overall"))!!.dimensions shouldBe
                DrawingDimensions.OVERALL
            parseDrawingWorkerArgs(listOf("a.step"))!!.dimensions shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--dimensions")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--dimensions", "foo")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--dimensions", "overall", "--dimensions", "overall")) shouldBe null
            parseDrawingWorkerArgs(listOf("--dimensions", "overall")) shouldBe null
            val d = cli("--dimensions", "overall").shouldBeInstanceOf<CliCommand.Drawing>()
            val argv = drawingWorkerArgs(d.copy(inputPath = "a.step"))
            argv shouldBe listOf("a.step", "--dimensions", "overall")
            parseDrawingWorkerArgs(argv)!!.dimensions shouldBe DrawingDimensions.OVERALL
            drawingWorkerArgs(d.copy(inputPath = "a.step", dimensions = null)) shouldBe listOf("a.step")
        }

        "the export worker accepts the flag through the shared parser, and only once" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "o.svg", "--output", "json")
            DesktopExportWorker
                .parse(listOf(*base, "--dimensions", "overall"))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .dimensions shouldBe DrawingDimensions.OVERALL
            DesktopExportWorker
                .parse(listOf(*base))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .dimensions shouldBe null
            DesktopExportWorker.parse(listOf(*base, "--dimensions", "foo")) shouldBe null
            DesktopExportWorker.parse(listOf(*base, "--dimensions", "overall", "--dimensions", "overall")) shouldBe null
        }

        "the MCP runner appends the option only when set" {
            val src = Path.of("w", "a.step")
            val r = DrawingRunRequest(src, true, null, null, false, dimensions = "overall")
            mcpDrawingWorkerArgs(r) shouldBe listOf(src.toString(), "--dimensions", "overall")
            mcpScriptDrawingArgs(r.copy(stepInput = false), Path.of("t", "o.svg")).takeLast(2) shouldBe
                listOf("--dimensions", "overall")
            mcpDrawingWorkerArgs(DrawingRunRequest(src, true, null, null, false)) shouldBe listOf(src.toString())
            mcpScriptDrawingArgs(DrawingRunRequest(src, false, null, null, false), Path.of("t", "o.svg"))
                .contains("--dimensions") shouldBe false
        }
    })
