package dev.kstep.cli

import dev.kstep.mcp.DrawingRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path

/** ADR-0215: `--parts-list` in the CLI, the workers and the MCP runner. */
class DrawingPartsListArgsTest :
    StringSpec({
        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        "the CLI parses --parts-list once; the default is false" {
            cli("--parts-list").shouldBeInstanceOf<CliCommand.Drawing>().partsList shouldBe true
            cli().shouldBeInstanceOf<CliCommand.Drawing>().partsList shouldBe false
            cli("--parts-list", "--parts-list").shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "the export worker takes the flag once, the STEP worker refuses it and is never given it" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "o.svg", "--output", "json")
            DesktopExportWorker
                .parse(listOf(*base, "--parts-list"))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .partsList shouldBe true
            DesktopExportWorker.parse(listOf(*base, "--parts-list", "--parts-list")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--parts-list")) shouldBe null
            val command = cli("--parts-list").shouldBeInstanceOf<CliCommand.Drawing>()
            drawingWorkerArgs(command.copy(inputPath = "a.step")) shouldBe listOf("a.step")
        }

        "MCP passes the flag to the script worker only, and refuses a STEP input without a process" {
            val script = DrawingRunRequest(Path.of("/w/a.kstep.kts"), false, null, null, false, partsList = true)
            mcpScriptDrawingArgs(script, Path.of("/t/o.svg")).count { it == "--parts-list" } shouldBe 1
            mcpScriptDrawingArgs(script.copy(partsList = false), Path.of("/t/o.svg")).count {
                it == "--parts-list"
            } shouldBe 0
            val step = script.copy(sourcePath = Path.of("/w/a.step"), stepInput = true)
            mcpDrawingWorkerArgs(step).count { it == "--parts-list" } shouldBe 0
            val runner =
                McpDrawingRunner(
                    supervisorFactory = { _, _ -> error("no process may be started") },
                )
            val response = runBlocking { runner.draw(step) }
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "invalid_request"
        }
    })
