package dev.kstep.cli

import dev.kstep.cli.okf.ConvertFiles
import dev.kstep.cli.okf.DisplayName
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * `kstep drawing <script> --out <file.svg>` (ADR-0166): projects the script's shape into 2D views with hidden lines and
 * writes one SVG in millimetres, scale 1:1. Distinct from the sketch drawing of `export { svg(...) }` (ADR-0136).
 */
internal fun runDrawing(command: CliCommand.Drawing) {
    val shownOut = DisplayName.escaped(command.outPath)
    if (!checkOutputPath(command)) return
    val outcome =
        DrawingRenderer.render(
            DrawingRequest(
                source = PreviewSource.ScriptFile(File(command.scriptPath)),
                projection = command.projection,
                views = command.views,
                addIsometric = command.addIsometric,
            ),
        )
    when (outcome) {
        is DrawingOutcome.ScriptFailed ->
            printExportError(command.jsonOutput, outcome.outcome, command = "drawing")
        is DrawingOutcome.Failed -> reportDrawingError(command, outcome.kind.id, outcome.message)
        is DrawingOutcome.Rendered -> {
            outcome.warnings.forEach { errLine(it) }
            val out = Path.of(command.outPath).toAbsolutePath().normalize()
            val parent = out.parent
            val written =
                try {
                    if (parent == null || !Files.isDirectory(parent)) {
                        ConvertFiles.WriteResult.Failed("the output folder does not exist")
                    } else {
                        ConvertFiles.writeAtomic(
                            parent,
                            out.fileName.toString(),
                            outcome.svg,
                            replace = true,
                            tempPrefix = ".kstep-drawing-",
                        )
                    }
                } catch (e: IOException) {
                    ConvertFiles.WriteResult.Failed("the file cannot be written")
                }
            when (written) {
                ConvertFiles.WriteResult.Written -> Unit
                ConvertFiles.WriteResult.AlreadyExists -> {
                    reportDrawingError(command, "io_error", "failed to write '$shownOut': the file appeared meanwhile")
                    return
                }
                is ConvertFiles.WriteResult.Failed -> {
                    reportDrawingError(command, "io_error", "failed to write '$shownOut': ${written.message}")
                    return
                }
            }
            if (command.jsonOutput) {
                outLine(
                    buildJsonObject {
                        put("status", "ok")
                        put("out", shownOut)
                        put("projection", outcome.projection.id)
                        putJsonArray("views") {
                            outcome.stats.forEach { s ->
                                add(
                                    buildJsonObject {
                                        put("view", s.view.id)
                                        put("direction", s.directionId)
                                        put("visible", s.visible)
                                        put("hidden", s.hidden)
                                    },
                                )
                            }
                        }
                        put("bytes", outcome.svg.size)
                        put(
                            "warnings",
                            buildJsonArray {
                                outcome.warnings.forEach {
                                    add(
                                        kotlinx.serialization.json.JsonPrimitive(it),
                                    )
                                }
                            },
                        )
                    }.toString(),
                )
            } else {
                outLine("Wrote $shownOut")
                outLine("  projection: method ${outcome.projection.isoMethodNumber} (${outcome.projection.id})")
                outcome.stats.forEach { outLine("  ${it.view.id}: ${it.visible} visible, ${it.hidden} hidden line(s)") }
            }
        }
    }
}

/** Rejects the input as output, links and directories; `false` after reporting. */
private fun checkOutputPath(command: CliCommand.Drawing): Boolean {
    val out = Path.of(command.outPath)
    val input = Path.of(command.scriptPath)
    try {
        val same =
            out.toAbsolutePath().normalize() == input.toAbsolutePath().normalize() ||
                (Files.exists(out) && Files.exists(input) && Files.isSameFile(out, input))
        if (same) {
            reportDrawingError(command, "invalid_request", "--out must not name the input file")
            return false
        }
        if (Files.isSymbolicLink(out)) {
            reportDrawingError(command, "invalid_request", "--out must not be a symbolic link")
            return false
        }
        if (Files.isDirectory(out)) {
            reportDrawingError(command, "invalid_request", "--out must not be a folder")
            return false
        }
    } catch (e: IOException) {
        reportDrawingError(command, "io_error", "cannot check the --out path")
        return false
    }
    return true
}

private fun reportDrawingError(
    command: CliCommand.Drawing,
    kind: String,
    message: String,
) {
    if (command.jsonOutput) {
        outLine(
            buildJsonObject {
                put("status", "error")
                put("kind", kind)
                put("command", "drawing")
                put("message", message)
            }.toString(),
        )
    } else {
        outLine("Error ($kind): $message")
    }
    RenderExit.exit(1)
}
