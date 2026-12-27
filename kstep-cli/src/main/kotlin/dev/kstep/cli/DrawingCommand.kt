package dev.kstep.cli

import dev.kstep.cli.okf.ConvertFiles
import dev.kstep.cli.okf.DisplayName
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingErrorKind
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * `kstep drawing <script|file.step> --out <file.svg|file.pdf|file.dxf|file.png>` (ADR-0166, ADR-0167, ADR-0169): projects the script's shape
 * or assembly, or the placed geometry of a STEP file, into 2D views with hidden lines and writes one SVG or vector PDF
 * (the `--out` extension decides) in millimetres, scale 1:1 by default, optionally on an ISO sheet A4..A0 at a standard scale (ADR-0170).
 * Distinct from the sketch drawing of `export { svg(...) }` (ADR-0136). A STEP file is never read in this process:
 * [runStepDrawing] starts the supervised [DrawingWorker].
 */
internal fun runDrawing(command: CliCommand.Drawing) {
    if (!checkOutputPath(command)) return
    if (command.stepInput && command.partsList) {
        reportDrawingError(command, "invalid_request", "parts list needs a script; a STEP input is not supported")
        return
    }
    if (command.stepInput) {
        runStepDrawing(command)
        return
    }
    val outcome =
        DrawingRenderer.render(
            DrawingRequest(
                source = PreviewSource.ScriptFile(File(command.inputPath)),
                projection = command.projection,
                views = command.views,
                addIsometric = command.addIsometric,
                format = command.format,
                sheet = command.sheet,
                scale = command.scale,
                titleBlock = command.titleBlock,
                dimensions = command.dimensions,
                sections = command.sections,
                centerlines = command.centerlines.takeIf { it },
                pngWidth = command.pngWidth,
                partsList = command.partsList,
            ),
        )
    when (outcome) {
        is DrawingOutcome.ScriptFailed ->
            printExportError(command.jsonOutput, outcome.outcome, command = "drawing")
        is DrawingOutcome.Failed -> reportDrawingError(command, outcome.kind.id, outcome.message)
        is DrawingOutcome.Rendered -> {
            outcome.warnings.forEach { errLine(it) }
            writeAndReport(
                command,
                outcome.document,
                outcome.projection,
                outcome.stats.map { ViewStatLine(it.view.id, it.directionId, it.visible, it.hidden) },
                outcome.instances,
                outcome.warnings,
                outcome.scale,
                outcome.sheet,
                outcome.sections.map {
                    SectionStatLine(
                        it.name,
                        it.directionId,
                        it.parentView.id,
                        it.visible,
                        it.hidden,
                        it.hatchLines,
                        it.cutAreaMm2,
                    )
                },
            )
        }
    }
}

/** The STEP input: import and hidden-line removal in the supervised worker (60 s, 2 GiB, orphan bound; ADR-0167). */
private fun runStepDrawing(command: CliCommand.Drawing) {
    val timeoutMillis = ImportWatchdog.resolveTimeoutMillis()
    val outcome =
        try {
            val workerArgs = drawingWorkerArgs(command)
            ImportWorkerSupervisor(timeoutMillis, maxStdoutBytes = DrawingWorker.MAX_STDOUT_BYTES).runWith { dir ->
                ImportWorkerLaunch.command(
                    workerArgs,
                    timeoutMillis,
                    mainClass = DrawingWorker.MAIN_CLASS,
                    tmpDir = dir,
                    extraJvmOptions = listOf("-Djava.awt.headless=true"),
                )
            }
        } catch (e: IllegalStateException) {
            WorkerOutcome.StartFailed(e.message.orEmpty())
        }
    when (val verdict = judgeWorkerOutcome(true, timeoutMillis, outcome, command = "drawing")) {
        is WorkerVerdict.Failure -> {
            verdict.detail?.let { errLine("kstep drawing: $it") }
            reportDrawingError(command, verdict.kind.jsonKind, verdict.message)
        }
        is WorkerVerdict.PassThrough ->
            when (val result = decodeDrawingWorkerResult(verdict.stdout, command.format)) {
                is DrawingWorkerResult.Error -> reportDrawingError(command, result.kind, result.message)
                is DrawingWorkerResult.Success -> {
                    result.warnings.forEach { errLine(it) }
                    writeAndReport(
                        command,
                        result.document,
                        result.projection,
                        result.stats,
                        result.instances,
                        result.warnings,
                        result.scale,
                        result.sheet,
                        result.sections,
                    )
                }
            }
    }
}

private fun writeAndReport(
    command: CliCommand.Drawing,
    document: ByteArray,
    projection: ProjectionMethod,
    stats: List<ViewStatLine>,
    instances: Int,
    warnings: List<String>,
    scale: String = "1:1",
    sheet: String? = null,
    sections: List<SectionStatLine> = emptyList(),
) {
    val shownOut = DisplayName.escaped(command.outPath)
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
                    document,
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
                put("projection", projection.id)
                put("instances", instances)
                put("scale", scale)
                sheet?.let { put("sheet", it) }
                putJsonArray("views") {
                    stats.forEach { s ->
                        add(
                            buildJsonObject {
                                put("view", s.view)
                                put("direction", s.direction)
                                put("visible", s.visible)
                                put("hidden", s.hidden)
                            },
                        )
                    }
                }
                if (sections.isNotEmpty()) put("sections", sectionLinesJson(sections))
                put("bytes", document.size)
                put("warnings", buildJsonArray { warnings.forEach { add(JsonPrimitive(it)) } })
            }.toString(),
        )
    } else {
        outLine("Wrote $shownOut")
        outLine("  projection: method ${projection.isoMethodNumber} (${projection.id})")
        outLine("  instances: $instances")
        sheet?.let { outLine("  sheet: $it") }
        outLine("  scale: $scale")
        stats.forEach { outLine("  ${it.view}: ${it.visible} visible, ${it.hidden} hidden line(s)") }
        sections.forEach {
            outLine(
                "  section ${it.name}-${it.name} (${it.direction}, cut in ${it.parent}): ${it.visible} visible, " +
                    "${it.hidden} hidden line(s), ${it.hatchLines} hatch line(s), cut area ${"%.1f".format(
                        java.util.Locale.ROOT,
                        it.cutAreaMm2,
                    )} mm2",
            )
        }
    }
}

/** Rejects the input as output, links and directories; `false` after reporting. */
private fun checkOutputPath(command: CliCommand.Drawing): Boolean {
    val out = Path.of(command.outPath)
    val input = Path.of(command.inputPath)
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

private const val MAX_EXPORT_WARNINGS = 20
private const val MAX_EXPORT_WARNING_CHARS = 300

/**
 * The desktop export worker's drawing path (ADR-0168): the script is evaluated here, in the supervised child, never in
 * the desktop or MCP process. Prints exactly one JSON document in the export form and exits 1 on any error; nothing is
 * written then. The warnings stay out of stderr (nobody reads it) and go into the report, cut and counted.
 */
internal fun runExportDrawing(command: CliCommand.ExportDrawing) {
    val outcome =
        DrawingRenderer.render(
            DrawingRequest(
                source = PreviewSource.ScriptFile(File(command.scriptPath)),
                projection = command.projection,
                views = command.views,
                addIsometric = command.addIsometric,
                format = command.format,
                sheet = command.sheet,
                scale = command.scale,
                titleBlock = command.titleBlock,
                dimensions = command.dimensions,
                sections = command.sections,
                centerlines = command.centerlines.takeIf { it },
                pngWidth = command.pngWidth,
                partsList = command.partsList,
            ),
        )
    when (outcome) {
        is DrawingOutcome.ScriptFailed -> printExportError(true, outcome.outcome, command = "export")
        is DrawingOutcome.Failed ->
            exportDrawingError(
                outcome.kind.id,
                outcome.message,
                outcome.kind == DrawingErrorKind.GEOMETRY_UNAVAILABLE,
            )
        is DrawingOutcome.Rendered -> writeExportDrawing(command, outcome)
    }
}

private fun writeExportDrawing(
    command: CliCommand.ExportDrawing,
    outcome: DrawingOutcome.Rendered,
) {
    val out =
        try {
            Path.of(command.outPath).toAbsolutePath().normalize()
        } catch (_: java.nio.file.InvalidPathException) {
            exportDrawingError("io_error", "the output path is not valid")
        }
    val parent = out.parent
    val fileName = out.fileName?.toString()
    if (parent == null || fileName == null || !Files.isDirectory(parent)) {
        exportDrawingError("io_error", "the output folder does not exist")
    }
    val written =
        try {
            ConvertFiles.writeAtomic(parent, fileName, outcome.document, replace = true, tempPrefix = ".kstep-drawing-")
        } catch (_: IOException) {
            ConvertFiles.WriteResult.Failed("the file cannot be written")
        }
    when (written) {
        ConvertFiles.WriteResult.Written -> Unit
        ConvertFiles.WriteResult.AlreadyExists -> exportDrawingError("io_error", "the output file appeared meanwhile")
        is ConvertFiles.WriteResult.Failed -> exportDrawingError("io_error", written.message)
    }
    outLine(
        buildJsonObject {
            put("status", "success")
            put("command", "export")
            put("format", "drawing")
            put("documentFormat", outcome.format.id)
            put("projection", outcome.projection.id)
            put("isoMethod", outcome.projection.isoMethodNumber)
            put("instances", outcome.instances)
            put("scale", outcome.scale)
            outcome.sheet?.let { put("sheet", it) }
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
            put(
                "warnings",
                buildJsonArray {
                    outcome.warnings.take(MAX_EXPORT_WARNINGS).forEach {
                        add(JsonPrimitive(it.filter { c -> !c.isISOControl() }.take(MAX_EXPORT_WARNING_CHARS)))
                    }
                },
            )
            if (outcome.sections.isNotEmpty()) put("sections", sectionsJson(outcome.sections))
            put("bytes", outcome.document.size)
        }.toString(),
    )
}

private fun exportDrawingError(
    kind: String,
    message: String,
    occtUnavailable: Boolean = false,
): Nothing {
    outLine(
        buildJsonObject {
            put("status", "error")
            put("command", "export")
            put("format", "drawing")
            put("errorKind", kind)
            put("message", message)
            if (occtUnavailable) {
                putJsonObject("occt") {
                    put("available", false)
                    put("reason", message)
                }
            }
        }.toString(),
    )
    RenderExit.exit(1)
}
