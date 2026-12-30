package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.FaceColouring
import dev.kstep.geometry.LengthUnitState
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.PartFaceColoring
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.RgbColor
import dev.kstep.geometry.StepLengthUnitInfo
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.preview.MeshPreview
import dev.kstep.preview.PreviewEncodingException
import dev.kstep.preview.RenderFormat
import dev.kstep.render.RenderLimits
import dev.kstep.render.gltf.GlbExtras
import dev.kstep.shape.importer.ImportPresentation
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.ImportedEdgeStyle
import dev.kstep.shape.importer.ImportedFaceStyle
import dev.kstep.shape.importer.ImportedPart
import dev.kstep.shape.importer.ImportedPlacement
import dev.kstep.shape.importer.ImportedPmi
import dev.kstep.shape.importer.ImportedPmiStatus
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportErrorKind
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.importer.StepInputException
import dev.kstep.shape.importer.StepInputValidation
import dev.kstep.shape.importer.ValidationStatus
import dev.kstep.shape.pmi.PmiDatumToleranceKind
import dev.kstep.shape.pmi.PmiFormKind
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.pmi.PmiSizeKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.system.exitProcess

// `kstep import` (ADR-0030, Welle K). Plain outLine/errLine like the rest of the CLI's result rendering.
// The command is read-only: it writes nothing unless --render names an explicit output path.

private val PART_PALETTE =
    listOf(
        MeshColor(0.55, 0.70, 0.95),
        MeshColor(0.95, 0.65, 0.40),
        MeshColor(0.55, 0.85, 0.60),
        MeshColor(0.90, 0.55, 0.75),
        MeshColor(0.85, 0.80, 0.45),
        MeshColor(0.65, 0.60, 0.90),
    )

/** Resolves `kstep import` arguments; any malformed combination is a `UsageError` (exit 2). */
internal fun resolveImportCommand(rest: List<String>): CliCommand {
    var path: String? = null
    var jsonOutput = false
    var validate = false
    var renderOut: String? = null
    var width = 1024
    var height = 768
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--output" -> {
                val value = rest.getOrNull(i + 1) ?: return missingValue("import", "--output")
                if (value != "json") return invalidValue("import", "--output", value)
                jsonOutput = true
                i += 2
            }
            "--validate" -> {
                validate = true
                i += 1
            }
            "--render" -> {
                val value = rest.getOrNull(i + 1) ?: return missingValue("import", "--render")
                val format = RenderFormat.fromExtension(value)
                if (format != RenderFormat.SVG && format != RenderFormat.PNG && format != RenderFormat.GLB) {
                    return invalidValue("import", "--render", value)
                }
                renderOut = value
                i += 2
            }
            "-w", "--width" -> {
                width =
                    rest.getOrNull(i + 1)?.toIntOrNull() ?: return valueError("import", rest[i], rest.getOrNull(i + 1))
                i += 2
            }
            "--height" -> {
                height =
                    rest.getOrNull(i + 1)?.toIntOrNull()
                        ?: return valueError("import", "--height", rest.getOrNull(i + 1))
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("-")) return unknownOption("import", arg)
                if (path != null) return unexpectedArgument("import", arg)
                path = arg
                i += 1
            }
        }
    }
    val resolved = path ?: return missingArg("import", "<file.step>")
    // The image size only applies to SVG/PNG; an out-of-range value is a usage error, caught before any import work.
    val sized = renderOut != null && RenderFormat.fromExtension(renderOut) != RenderFormat.GLB
    if (sized &&
        !validImageSize(width, height)
    ) {
        return usageError(
            "import",
            "--width and --height must be ${RenderLimits.MIN_DIMENSION_PX} to ${RenderLimits.MAX_DIMENSION_PX}",
        )
    }
    return CliCommand.Import(resolved, jsonOutput, validate, renderOut, width, height)
}

private fun validImageSize(
    width: Int,
    height: Int,
): Boolean =
    width in RenderLimits.MIN_DIMENSION_PX..RenderLimits.MAX_DIMENSION_PX &&
        height in RenderLimits.MIN_DIMENSION_PX..RenderLimits.MAX_DIMENSION_PX &&
        width.toLong() * height.toLong() <= RenderLimits.MAX_TOTAL_PIXELS

internal class RenderReport(
    val outPath: String,
    val format: RenderFormat,
    val triangleCount: Int,
)

/** The message of the wall-clock bound of `kstep import` (`limit_exceeded`, KSTEP-I-010). */
internal fun importTimeoutMessage(timeoutMillis: Long): String =
    "import did not finish within $timeoutMillis ms (wall-clock limit); the input is too expensive"

/** The report of a timed-out import, as text or `--output json` (`limit_exceeded`, KSTEP-I-010). */
internal fun importTimeoutReport(
    jsonOutput: Boolean,
    timeoutMillis: Long,
): String = importErrorReport(jsonOutput, StepImportErrorKind.LIMIT_EXCEEDED, importTimeoutMessage(timeoutMillis))

/** One import error as the single stdout document: `Error: <message>` or the JSON error object. */
internal fun importErrorReport(
    jsonOutput: Boolean,
    kind: StepImportErrorKind,
    message: String,
    command: String = "import",
): String =
    if (jsonOutput) {
        buildJsonObject {
            put("status", "error")
            put("command", command)
            put("errorKind", kind.jsonKind)
            put("code", kind.code)
            put("message", message)
        }.toString()
    } else {
        "Error: $message"
    }

/**
 * `kstep import` (ADR-0038, worker model): the import itself runs in a worker subprocess ([ImportWorker]) that the
 * supervisor can kill; this process only validates the arguments, supervises the worker and reports its result.
 */
fun runImport(command: CliCommand.Import) {
    val timeoutMillis = ImportWatchdog.resolveTimeoutMillis()
    val outcome =
        try {
            val workerArgs = importWorkerArgs(command)
            ImportWorkerSupervisor(timeoutMillis).runWith { dir ->
                ImportWorkerLaunch.command(workerArgs, timeoutMillis, tmpDir = dir)
            }
        } catch (e: IllegalStateException) {
            WorkerOutcome.StartFailed(e.message.orEmpty())
        }
    when (val verdict = judgeWorkerOutcome(command.jsonOutput, timeoutMillis, outcome)) {
        is WorkerVerdict.PassThrough -> {
            System.out.write(verdict.stdout)
            System.out.flush()
            System.err.write(verdict.stderr)
            System.err.flush()
            if (verdict.exitCode != 0) exitProcess(verdict.exitCode)
        }
        is WorkerVerdict.Failure -> {
            verdict.detail?.let { errLine("kstep import: $it") }
            reportImportError(command.jsonOutput, verdict.kind, verdict.message)
        }
    }
}

/**
 * The import itself, in the current process: the body of the worker ([ImportWorker]). Library-style callers that need
 * the wall-clock and memory bounds must go through [runImport] instead.
 */
internal fun runImportInProcess(command: CliCommand.Import) {
    // Orphan bound (ADR-0038): the supervisor kills the worker after the timeout; this silent watchdog only ends a worker
    // whose supervisor was itself killed, a grace period later. It prints nothing (the supervisor owns the report), and
    // the worker runs with -XX:+SuppressFatalErrorMessage, so a halt during a native call cannot print a JVM banner.
    startOrphanBound()
    val bytes =
        try {
            StepInputValidation.readValidated(command.path)
        } catch (e: StepInputException) {
            reportImportError(command.jsonOutput, e.kind, e.message.orEmpty())
        }
    val result = StepImporter.read(bytes)
    val model =
        when (result) {
            is StepImportResult.Failure -> reportImportError(command.jsonOutput, result.kind, result.message)
            is StepImportResult.Success -> result.model
        }
    try {
        val validation = if (command.validate) StepImportValidation.validate(bytes) else null
        val render =
            if (command.renderOut != null) {
                renderImported(command, model) ?: return
            } else {
                null
            }
        // with --validate a deviating validation property (ADR-0223) fails as well; unchecked and partial do not
        val validationFailed =
            validation != null &&
                (
                    !(validation is ImportValidationOutcome.Validated && validation.clean) ||
                        model.validationProperties?.status == ValidationStatus.DEVIATION
                )
        val report =
            if (command.jsonOutput) {
                importJson(command, model, validation, render, validationFailed).toString()
            } else {
                importText(command, model, validation, render)
            }
        outLine(report)
        if (!command.jsonOutput) {
            for (warning in model.warnings) errLine("kstep import: $warning")
        }
        if (validationFailed) {
            model.close()
            exitProcess(1)
        }
    } finally {
        model.close()
    }
}

/**
 * Orphan bound of the worker (ADR-0038): halts the process silently, with [ImportWorkerLaunch.ORPHAN_EXIT_CODE], once
 * the timeout plus a grace period has passed without the supervisor having ended it.
 */
internal fun startOrphanBound(): ImportWatchdog =
    ImportWatchdog(ImportWatchdog.resolveTimeoutMillis() + ImportWorkerLaunch.ORPHAN_GRACE_MILLIS) {
        Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE)
    }.start()

/** The worker's arguments, rebuilt from the already validated command (never the raw command line). */
internal fun importWorkerArgs(command: CliCommand.Import): List<String> =
    buildList {
        add(command.path)
        if (command.jsonOutput) addAll(listOf("--output", "json"))
        if (command.validate) add("--validate")
        command.renderOut?.let { addAll(listOf("--render", it)) }
        addAll(listOf("-w", command.width.toString(), "--height", command.height.toString()))
    }

/** Returns the render report, or `null` after having reported the failure and set the exit path. */
private fun renderImported(
    command: CliCommand.Import,
    model: ImportedStepModel,
): RenderReport? {
    val outPath = checkNotNull(command.renderOut)
    val format = checkNotNull(RenderFormat.fromExtension(outPath))
    val out = Path.of(outPath)
    try {
        val sameAsInput =
            Files.exists(out) && Files.exists(Path.of(command.path)) && Files.isSameFile(out, Path.of(command.path))
        if (sameAsInput || out.toAbsolutePath().normalize() == Path.of(command.path).toAbsolutePath().normalize()) {
            model.close()
            reportImportError(
                command.jsonOutput,
                StepImportErrorKind.INVALID_PATH,
                "--render must not name the input file",
            )
        }
        if (Files.isSymbolicLink(out)) {
            model.close()
            reportImportError(
                command.jsonOutput,
                StepImportErrorKind.INVALID_PATH,
                "--render must not be a symbolic link",
            )
        }
    } catch (e: IOException) {
        model.close()
        reportImportError(command.jsonOutput, StepImportErrorKind.IO_ERROR, "cannot check the --render path")
    }
    try {
        val composition = composeImportedMesh(model)
        for (warning in composition.warnings) errLine(warning)
        val colored = composition.colored
        if (colored == null) {
            model.close()
            reportImportError(command.jsonOutput, StepImportErrorKind.NO_CONTENT, "no placed geometry to render")
        }
        val rendered =
            MeshPreview.render(
                colored,
                format,
                command.width,
                command.height,
                GlbExtras(scriptName = File(command.path).name),
            )
        AtomicFileWriter.write(out, rendered.bytes, createParentDirectories = false)
        return RenderReport(outPath, format, colored.mesh.triangleCount)
    } catch (e: IllegalArgumentException) {
        model.close()
        reportImportError(
            command.jsonOutput,
            StepImportErrorKind.LIMIT_EXCEEDED,
            "render: ${e.message.orEmpty().take(200).filter { it.code >= 0x20 }}",
        )
    } catch (e: OcctGeometryException) {
        model.close()
        reportImportError(command.jsonOutput, StepImportErrorKind.READ_FAILED, "render: triangulation failed")
    } catch (e: PreviewEncodingException) {
        model.close()
        reportImportError(command.jsonOutput, StepImportErrorKind.IO_ERROR, "render: ${e.message}")
    } catch (e: IOException) {
        model.close()
        reportImportError(command.jsonOutput, StepImportErrorKind.IO_ERROR, "cannot write the --render output")
    }
}

/** The merged coloured mesh of an import render (`null` without placed geometry) and the warnings met on the way. */
internal class ImportedComposition(
    val colored: ColoredMesh?,
    val warnings: List<String>,
)

/**
 * Triangulates every placed part once and merges the occurrences. Face colours of the file (`ImportedPart.faceStyles`)
 * are drawn over the part's palette colour (ADR-0123); layers, part and instance colours are not used. Without any
 * face colour this is the plain [MeshComposition.mergeColored] of before. Warnings carry indices and counts only.
 */
internal fun composeImportedMesh(model: ImportedStepModel): ImportedComposition {
    val placed = mutableListOf<PlacedMesh>()
    val colorings = mutableListOf<PartFaceColoring?>()
    val warnings = mutableListOf<String>()
    val mappedByPart = HashMap<Int, FaceColouring.Mapped>()
    for (occurrence in model.occurrences) {
        val part = model.parts[occurrence.partIndex]
        val shape = part.shape ?: continue
        val placement = occurrence.global.placement ?: continue
        val mapped =
            mappedByPart.getOrPut(part.index) {
                FaceColouring
                    .triangulateWithFaceColours(shape, faceColoursOf(part), warningPrefix = "kstep import: ")
                    .also { warnings += it.warnings }
            }
        placed.add(PlacedMesh(mapped.mesh, placement, PART_PALETTE[part.index % PART_PALETTE.size]))
        colorings.add(mapped.coloring)
    }
    if (placed.isEmpty()) return ImportedComposition(null, warnings)
    val colored =
        if (colorings.all { it == null }) {
            MeshComposition.mergeColored(placed)
        } else {
            MeshComposition.mergeColored(placed, colorings)
        }
    return ImportedComposition(colored, warnings)
}

/** Face index -> colour of the part's coloured faces; a colour that cannot be converted drops only that face. */
private fun faceColoursOf(part: ImportedPart): Map<Int, MeshColor> {
    val result = LinkedHashMap<Int, MeshColor>()
    for (style in part.faceStyles) {
        val c = style.color ?: continue
        try {
            result[style.faceIndex] = MeshColor(c.red, c.green, c.blue, c.alpha)
        } catch (e: IllegalArgumentException) {
            // dropped: one bad colour must not hide the others
        }
    }
    return result
}

private fun reportImportError(
    jsonOutput: Boolean,
    kind: StepImportErrorKind,
    message: String,
): Nothing {
    outLine(importErrorReport(jsonOutput, kind, message))
    exitProcess(1)
}

// ---- text report ----------------------------------------------------------------------------

private fun num(value: Double): String {
    val rounded = if (abs(value) < 5e-10) 0.0 else value
    val text = String.format(Locale.ROOT, "%.3f", rounded).trimEnd('0').trimEnd('.')
    return if (text == "-0" || text.isEmpty()) "0" else text
}

private fun fixed3(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

private fun box(b: BoundingBox?): String =
    if (b == null) {
        "n/a"
    } else {
        "[${num(b.minX)},${num(b.minY)},${num(b.minZ)}]..[${num(b.maxX)},${num(b.maxY)},${num(b.maxZ)}]"
    }

private fun placementText(p: ImportedPlacement): String {
    if (!p.rigid) return "non-rigid (not placed)"
    val m = p.matrix
    val t = "t=(${num(m[3])},${num(m[7])},${num(m[11])})"
    return listOfNotNull(t, rotationLabel(m)).joinToString(" ")
}

/** `Rz90`-style label for a pure rotation about one coordinate axis, `R` for a general rotation, null for none. */
private fun rotationLabel(m: DoubleArray): String? {
    val eps = 1e-9
    val identity =
        abs(m[0] - 1) < eps &&
            abs(m[5] - 1) < eps &&
            abs(m[10] - 1) < eps &&
            abs(m[1]) < eps &&
            abs(m[2]) < eps &&
            abs(m[4]) < eps &&
            abs(m[6]) < eps &&
            abs(m[8]) < eps &&
            abs(m[9]) < eps
    if (identity) return null

    fun deg(rad: Double) = num(Math.toDegrees(rad))
    if (abs(m[10] - 1) < eps && abs(m[2]) < eps && abs(m[6]) < eps && abs(m[8]) < eps && abs(m[9]) < eps) {
        return "Rz${deg(atan2(m[4], m[0]))}"
    }
    if (abs(m[0] - 1) < eps && abs(m[1]) < eps && abs(m[2]) < eps && abs(m[4]) < eps && abs(m[8]) < eps) {
        return "Rx${deg(atan2(m[9], m[5]))}"
    }
    if (abs(m[5] - 1) < eps && abs(m[1]) < eps && abs(m[4]) < eps && abs(m[6]) < eps && abs(m[9]) < eps) {
        return "Ry${deg(atan2(m[2], m[0]))}"
    }
    return "R"
}

private fun colourText(c: RgbColor): String =
    "(${num(c.red)}, ${num(c.green)}, ${num(c.blue)})" + if (c.alpha < 1.0) " alpha ${num(c.alpha)}" else ""

private fun layersText(layers: List<String>): String? =
    if (layers.isEmpty()) null else "layers [${layers.joinToString(", ")}]"

private fun styleText(p: ImportedPart): String? =
    listOfNotNull(p.color?.let { "colour ${colourText(it)}" }, layersText(p.layers))
        .joinToString("  ")
        .ifEmpty { null }

internal fun importText(
    command: CliCommand.Import,
    model: ImportedStepModel,
    validation: ImportValidationOutcome?,
    render: RenderReport?,
): String {
    val sb = StringBuilder()
    val schema =
        model.prescan.schemas
            .firstOrNull()
            ?.substringBefore(' ') ?: "unknown"
    val occt = (OcctKernel.availability() as? OcctAvailability.Available)?.occtVersion ?: "unavailable"
    val fileUnit =
        model.sourceLengthUnit?.let { unit ->
            when (unit.state) {
                LengthUnitState.MISSING -> " (file: none declared)"
                else ->
                    unit.names
                        .joinToString(", ")
                        .takeIf { it.isNotEmpty() }
                        ?.let { " (file: $it)" } ?: ""
            }
        } ?: ""
    sb.appendLine(
        "Imported ${File(command.path).name} (schema $schema, OCCT $occt, unit ${model.lengthUnit}$fileUnit, " +
            "${model.stats.entityCount} entities)",
    )
    sb.appendLine(
        "Structure (source: ${model.structureSource.name}): ${model.assemblies.size} assemblies, " +
            "${model.parts.size} parts, ${model.occurrences.size} occurrences",
    )

    fun idSuffix(id: String?) = if (id == null) "" else " [$id]"
    for (root in model.roots) {
        if (root.kind == XcafNodeKind.ASSEMBLY) {
            val a = model.assemblies[root.index]
            sb.appendLine("  ${a.name}${idSuffix(a.productId)} (assembly)")
            revisionText(a.revision)?.let { sb.appendLine(it) }
        } else {
            val p = model.parts[root.index]
            sb.appendLine("  ${p.name}${idSuffix(p.productId)} (part)")
        }
    }
    for (a in model.assemblies) {
        if (model.roots.none { it.kind == XcafNodeKind.ASSEMBLY && it.index == a.index }) {
            sb.appendLine("  ${a.name}${idSuffix(a.productId)} (sub-assembly)")
            revisionText(a.revision)?.let { sb.appendLine(it) }
        }
        for (c in a.components) {
            val childName =
                if (c.childKind ==
                    XcafNodeKind.PART
                ) {
                    model.parts[c.childIndex].name
                } else {
                    model.assemblies[c.childIndex].name
                }
            val childId =
                if (c.childKind ==
                    XcafNodeKind.PART
                ) {
                    model.parts[c.childIndex].productId
                } else {
                    model.assemblies[c.childIndex].productId
                }
            val instanceColour = c.color?.let { "  colour ${colourText(it)}" }.orEmpty()
            sb.appendLine(
                "      ${c.name} -> $childName${idSuffix(childId)}  at ${placementText(c.local)}$instanceColour",
            )
            effectivityText(c.effectivity)?.let { sb.appendLine(it) }
        }
    }
    sb.appendLine("Parts:")
    for (p in model.parts) {
        val volume = p.volume?.let { "${fixed3(it)} mm3" } ?: "n/a"
        sb.appendLine("  ${p.name}  volume $volume  faces ${p.topology?.faces ?: 0}  bbox ${box(p.boundingBox)}")
        revisionText(p.revision)?.let { sb.appendLine(it) }
        styleText(p)?.let { sb.appendLine("    $it") }
        for (f in p.faceStyles) {
            val parts = listOfNotNull(f.color?.let { "colour ${colourText(it)}" }, layersText(f.layers))
            sb.appendLine("    face ${f.faceIndex}  ${parts.joinToString("  ")}")
        }
        for (e in p.edgeStyles) {
            sb.appendLine("    edge ${e.edgeIndex}  colour ${colourText(e.color)}")
        }
    }
    sb.appendLine("Occurrences:")
    for (o in model.occurrences) {
        val label = if (o.path.isEmpty()) "(root)" else o.path.joinToString("/")
        val colour = o.color?.let { "  colour ${colourText(it)}" }.orEmpty()
        sb.appendLine("  $label  ${model.parts[o.partIndex].name}  bbox ${box(o.boundingBox)}$colour")
    }
    pmiText(model.pmi, model.prescan.ignoredCategories["pmi"] ?: 0)?.let { sb.appendLine(it) }
    sb.appendLine(validationPropertiesText(model.validationProperties, model.parts))
    sb.appendLine(kinematicsText(model.kinematics))
    revisionSummaryText(model.revisions)?.let { sb.appendLine(it) }
    effectivitySummaryText(model.effectivities)?.let { sb.appendLine(it) }
    configurationText(model.configurations)?.let { sb.appendLine(it) }
    changeText(model.changes)?.let { sb.appendLine(it) }
    val volume = model.totals.volume?.let { "volume ${fixed3(it)} mm3, " } ?: ""
    sb.append("Total: ${model.totals.occurrenceCount} occurrences, ${volume}bbox ${box(model.totals.boundingBox)}")
    if (validation != null) {
        sb.append('\n')
        sb.append(
            when (validation) {
                is ImportValidationOutcome.Validated ->
                    (
                        if (validation.clean) {
                            "Validation: ${validation.reconstructed} AP242 V1 instances checked, no findings"
                        } else {
                            "Validation: ${validation.violations} violations, ${validation.skipped} skipped, " +
                                "${validation.modelFindings} model findings"
                        }
                    ) +
                        if (validation.projectedSubtypes > 0) {
                            " (${validation.projectedSubtypes} subtype instances read as their supertype)"
                        } else {
                            ""
                        }
                is ImportValidationOutcome.Unavailable -> "Validation: no verdict available (${validation.reason})"
            },
        )
    }
    if (render != null) {
        sb.append("\nRendered ${render.triangleCount} triangles to ${render.outPath}")
    }
    return sb.toString()
}

/** The PMI block of the text report (ADR-0164 wave 6f), or `null` when there is nothing to say. Labels are sanitised. */
private fun pmiText(
    pmi: ImportedPmi?,
    prescanCount: Int,
): String? {
    if (pmi == null) return null
    if (pmi.status == ImportedPmiStatus.NOT_READ) {
        return if (prescanCount > 0) "PMI: not read (${pmi.reason})" else null
    }
    if (pmi.items.isEmpty() && pmi.unrecognised == 0) return null
    val lines = mutableListOf<String>()
    val rest = if (pmi.unrecognised > 0) ", ${pmi.unrecognised} not recognised" else ""
    val cut = if (pmi.truncated) " (truncated)" else ""
    lines += "PMI: ${pmi.items.size} items$rest$cut"

    fun tol(
        lower: Double,
        upper: Double,
    ) = "${fixed3(lower)}/+${fixed3(upper)}".replace("+-", "-")
    for (entry in pmi.items) {
        lines +=
            when (val it = entry.item) {
                is PmiRead.Datum -> "  datum ${it.label}  face #${it.faceId}"
                is PmiRead.LinearDistance ->
                    "  distance #${it.fromFaceId} -> #${it.toFaceId}  ${fixed3(it.nominal)} mm  " +
                        tol(it.lower, it.upper)
                is PmiRead.Size ->
                    "  ${pmiSizeKind(it.kind)} ${it.faceIds.joinToString(" ") { f -> "#$f" }}  " +
                        "${fixed3(it.nominal)} mm  ${tol(it.lower, it.upper)}"
                is PmiRead.FormTolerance -> "  ${pmiFormKind(it.kind)} #${it.faceId}  zone ${fixed3(it.zone)} mm"
                is PmiRead.DatumTolerance ->
                    "  ${pmiDatumKind(it.kind)} #${it.faceId}  zone ${fixed3(it.zone)} mm  " +
                        "datums ${it.datums.joinToString("|")}"
            }
    }
    return lines.joinToString("\n")
}

// Fixed strings, not `name.lowercase()`: a later enum rename must not change the JSON schema silently.
private fun pmiSizeKind(kind: PmiSizeKind): String =
    when (kind) {
        PmiSizeKind.DIAMETER -> "diameter"
        PmiSizeKind.RADIUS -> "radius"
        PmiSizeKind.WIDTH -> "width"
    }

private fun pmiFormKind(kind: PmiFormKind): String =
    when (kind) {
        PmiFormKind.FLATNESS -> "flatness"
        PmiFormKind.CYLINDRICITY -> "cylindricity"
        PmiFormKind.STRAIGHTNESS -> "straightness"
    }

private fun pmiDatumKind(kind: PmiDatumToleranceKind): String =
    when (kind) {
        PmiDatumToleranceKind.PARALLELISM -> "parallelism"
        PmiDatumToleranceKind.PERPENDICULARITY -> "perpendicularity"
        PmiDatumToleranceKind.POSITION -> "position"
    }

// ---- JSON report ----------------------------------------------------------------------------

/** `stepFaces` are STEP entity numbers of ADVANCED_FACE instances, not OCCT face indices (ADR-0164 wave 6f). */
internal fun jsonPmi(p: ImportedPmi?): JsonObject =
    buildJsonObject {
        if (p == null) {
            put("status", "not_read")
            put("items", buildJsonArray { })
            put("unrecognised", 0)
            put("truncated", false)
            put("reason", "not available")
            return@buildJsonObject
        }
        put("status", if (p.status == ImportedPmiStatus.READ) "read" else "not_read")
        put(
            "items",
            buildJsonArray {
                for (entry in p.items) {
                    add(
                        buildJsonObject {
                            val faces = { ids: List<Int> -> JsonArray(ids.map { JsonPrimitive(it) }) }
                            when (val it = entry.item) {
                                is PmiRead.Datum -> {
                                    put("kind", "datum")
                                    put("label", it.label)
                                    put("stepFaces", faces(listOf(it.faceId)))
                                }
                                is PmiRead.LinearDistance -> {
                                    put("kind", "linearDistance")
                                    put("stepFaces", faces(listOf(it.fromFaceId, it.toFaceId)))
                                    put("nominal", jsonNum(it.nominal))
                                    put("lower", jsonNum(it.lower))
                                    put("upper", jsonNum(it.upper))
                                }
                                is PmiRead.Size -> {
                                    put("kind", pmiSizeKind(it.kind))
                                    put("stepFaces", faces(it.faceIds))
                                    put("nominal", jsonNum(it.nominal))
                                    put("lower", jsonNum(it.lower))
                                    put("upper", jsonNum(it.upper))
                                }
                                is PmiRead.FormTolerance -> {
                                    put("kind", pmiFormKind(it.kind))
                                    put("stepFaces", faces(listOf(it.faceId)))
                                    put("zone", jsonNum(it.zone))
                                }
                                is PmiRead.DatumTolerance -> {
                                    put("kind", pmiDatumKind(it.kind))
                                    put("stepFaces", faces(listOf(it.faceId)))
                                    put("zone", jsonNum(it.zone))
                                    put("datums", buildJsonArray { it.datums.forEach { d -> add(JsonPrimitive(d)) } })
                                }
                            }
                            if (entry.partIndex !=
                                null
                            ) {
                                put("partIndex", entry.partIndex!!)
                            } else {
                                put("partIndex", JsonNull)
                            }
                        },
                    )
                }
            },
        )
        put("unrecognised", p.unrecognised)
        put("truncated", p.truncated)
        if (p.reason != null) put("reason", p.reason!!)
    }

private fun jsonBox(b: BoundingBox?): JsonElement =
    if (b == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("min", JsonArray(listOf(jsonNum(b.minX), jsonNum(b.minY), jsonNum(b.minZ))))
            put("max", JsonArray(listOf(jsonNum(b.maxX), jsonNum(b.maxY), jsonNum(b.maxZ))))
        }
    }

private fun jsonPlacement(p: ImportedPlacement): JsonObject =
    buildJsonObject {
        put("rigid", p.rigid)
        val m = p.matrix
        if (p.rigid) {
            put("translation", JsonArray(listOf(jsonNum(m[3]), jsonNum(m[7]), jsonNum(m[11]))))
            put(
                "rotation",
                JsonArray(
                    listOf(
                        JsonArray(listOf(jsonNum(m[0]), jsonNum(m[1]), jsonNum(m[2]))),
                        JsonArray(listOf(jsonNum(m[4]), jsonNum(m[5]), jsonNum(m[6]))),
                        JsonArray(listOf(jsonNum(m[8]), jsonNum(m[9]), jsonNum(m[10]))),
                    ),
                ),
            )
        } else {
            put("matrix", JsonArray(m.map { jsonNum(it) }))
        }
    }

/** Colour as `{"r","g","b","alpha"}` (sRGB 0..1, alpha = opacity, 1.0 when opaque), or `null`. */
private fun jsonColour(c: RgbColor?): JsonElement =
    if (c == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("r", jsonNum(c.red))
            put("g", jsonNum(c.green))
            put("b", jsonNum(c.blue))
            put("alpha", jsonNum(c.alpha))
        }
    }

private fun jsonLayers(layers: List<String>): JsonArray = JsonArray(layers.map { JsonPrimitive(it) })

private fun jsonFaceStyles(styles: List<ImportedFaceStyle>): JsonArray =
    buildJsonArray {
        for (f in styles) {
            add(
                buildJsonObject {
                    put("face", f.faceIndex)
                    put("colour", jsonColour(f.color))
                    put("layers", jsonLayers(f.layers))
                },
            )
        }
    }

private fun jsonEdgeStyles(styles: List<ImportedEdgeStyle>): JsonArray =
    buildJsonArray {
        for (e in styles) {
            add(
                buildJsonObject {
                    put("edge", e.edgeIndex)
                    put("colour", jsonColour(e.color))
                },
            )
        }
    }

private fun jsonUnit(info: StepLengthUnitInfo?): JsonElement =
    if (info == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("state", info.state.name.lowercase())
            put("names", JsonArray(info.names.map { JsonPrimitive(it) }))
            put("factorToMm", jsonNum(info.factorToMm))
        }
    }

private fun jsonPresentation(p: ImportPresentation?): JsonElement =
    if (p == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("coloredTargets", p.coloredTargets)
            put("layerAssignments", p.layerAssignments)
            put("layers", jsonLayers(p.layerNames))
            put("unattached", p.unattached)
            put("instanceStylesIgnored", p.instanceStylesIgnored)
            put("truncated", p.truncated)
        }
    }

private fun kotlinx.serialization.json.JsonObjectBuilder.putNullable(
    key: String,
    value: String?,
) {
    put(key, if (value == null) JsonNull else JsonPrimitive(value))
}

internal fun importJson(
    command: CliCommand.Import,
    model: ImportedStepModel,
    validation: ImportValidationOutcome?,
    render: RenderReport?,
    validationFailed: Boolean,
): JsonObject {
    val availability = OcctKernel.availability()
    return buildJsonObject {
        put("status", if (validationFailed) "validation_failed" else "success")
        put("command", "import")
        put("file", command.path)
        put(
            "header",
            buildJsonObject {
                put("schemas", buildJsonArray { model.prescan.schemas.forEach { add(JsonPrimitive(it)) } })
                putNullable("fileName", model.prescan.headerFileName)
                putNullable("originatingSystem", model.prescan.originatingSystem)
            },
        )
        put(
            "occt",
            buildJsonObject {
                put("available", availability is OcctAvailability.Available)
                if (availability is OcctAvailability.Available) put("version", availability.occtVersion)
            },
        )
        put("lengthUnit", model.lengthUnit)
        put("sourceLengthUnit", jsonUnit(model.sourceLengthUnit))
        put("presentation", jsonPresentation(model.presentation))
        put("entityCount", model.stats.entityCount)
        put("structureSource", model.structureSource.name.lowercase())
        put(
            "unknownEntities",
            buildJsonObject {
                put("count", model.stats.unknownEntityCount)
                put("types", buildJsonArray { model.stats.unknownEntityTypes.forEach { add(JsonPrimitive(it)) } })
            },
        )
        put(
            "ignored",
            buildJsonObject {
                put("colours", model.prescan.ignoredCategories["colours"] ?: 0)
                put("layers", model.prescan.ignoredCategories["layers"] ?: 0)
                put("pmi", model.prescan.ignoredCategories["pmi"] ?: 0)
            },
        )
        put("pmi", jsonPmi(model.pmi))
        put("validationProperties", jsonValidationProperties(model.validationProperties))
        put("kinematics", jsonKinematics(model.kinematics))
        put("revisions", jsonRevisions(model.revisions))
        jsonEffectivities(model.effectivities)?.let { put("effectivities", it) }
        jsonConfigurations(model.configurations)?.let { put("configurations", it) }
        jsonChanges(model.changes)?.let { put("changes", it) }
        put(
            "parts",
            buildJsonArray {
                for (p in model.parts) {
                    add(
                        buildJsonObject {
                            put("index", p.index)
                            put("name", p.name)
                            putNullable("productId", p.productId)
                            put("volume", jsonNum(p.volume))
                            put(
                                "topology",
                                p.topology?.let {
                                    buildJsonObject {
                                        put("solids", it.solids)
                                        put("shells", it.shells)
                                        put("faces", it.faces)
                                        put("edges", it.edges)
                                        put("vertices", it.vertices)
                                    }
                                } ?: JsonNull,
                            )
                            put("boundingBox", jsonBox(p.boundingBox))
                            put("colour", jsonColour(p.color))
                            put("layers", jsonLayers(p.layers))
                            put("faceStyles", jsonFaceStyles(p.faceStyles))
                            put("edgeStyles", jsonEdgeStyles(p.edgeStyles))
                            put("revision", jsonRevision(p.revision))
                            p.surfaceTypes?.let { types ->
                                put("surfaceTypes", buildJsonObject { types.forEach { (k, v) -> put(k, v) } })
                            }
                            p.bodies?.let { bodies ->
                                put(
                                    "bodies",
                                    buildJsonArray {
                                        bodies.forEach { b ->
                                            add(
                                                buildJsonObject {
                                                    put("volume", jsonNum(b.volume))
                                                    put("faces", b.faces)
                                                    put("colour", jsonColour(b.color))
                                                    put("layers", jsonLayers(b.layers))
                                                },
                                            )
                                        }
                                    },
                                )
                            }
                        },
                    )
                }
            },
        )
        put(
            "assemblies",
            buildJsonArray {
                for (a in model.assemblies) {
                    add(
                        buildJsonObject {
                            put("index", a.index)
                            put("name", a.name)
                            putNullable("productId", a.productId)
                            put("revision", jsonRevision(a.revision))
                            put(
                                "components",
                                buildJsonArray {
                                    for (c in a.components) {
                                        add(
                                            buildJsonObject {
                                                put("name", c.name)
                                                putNullable("usageId", c.usageId)
                                                put(
                                                    "child",
                                                    buildJsonObject {
                                                        put(
                                                            "kind",
                                                            if (c.childKind ==
                                                                XcafNodeKind.PART
                                                            ) {
                                                                "part"
                                                            } else {
                                                                "assembly"
                                                            },
                                                        )
                                                        put("index", c.childIndex)
                                                    },
                                                )
                                                put("placement", jsonPlacement(c.local))
                                                put("colour", jsonColour(c.color))
                                                c.effectivity?.let { put("effectivity", jsonEffectivity(it)) }
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
        put(
            "roots",
            buildJsonArray {
                for (r in model.roots) {
                    add(
                        buildJsonObject {
                            put("kind", if (r.kind == XcafNodeKind.PART) "part" else "assembly")
                            put("index", r.index)
                        },
                    )
                }
            },
        )
        put(
            "occurrences",
            buildJsonArray {
                for (o in model.occurrences) {
                    add(
                        buildJsonObject {
                            put("path", buildJsonArray { o.path.forEach { add(JsonPrimitive(it)) } })
                            put("part", o.partIndex)
                            put("placement", jsonPlacement(o.global))
                            put("boundingBox", jsonBox(o.boundingBox))
                            put("colour", jsonColour(o.color))
                        },
                    )
                }
            },
        )
        put(
            "totals",
            buildJsonObject {
                put("occurrenceCount", model.totals.occurrenceCount)
                put("volume", jsonNum(model.totals.volume))
                put("boundingBox", jsonBox(model.totals.boundingBox))
            },
        )
        if (validation != null) {
            put(
                "validation",
                when (validation) {
                    is ImportValidationOutcome.Validated ->
                        buildJsonObject {
                            put("available", true)
                            put("ok", validation.clean)
                            put("reconstructed", validation.reconstructed)
                            put("opaque", validation.opaque)
                            put("violations", validation.violations)
                            put("skipped", validation.skipped)
                            put("modelFindings", validation.modelFindings)
                            put("suppressed", validation.suppressed)
                        }
                    is ImportValidationOutcome.Unavailable ->
                        buildJsonObject {
                            put("available", false)
                            put("ok", false)
                            put("reason", validation.reason)
                        }
                },
            )
        }
        if (render != null) {
            put(
                "render",
                buildJsonObject {
                    put("outPath", render.outPath)
                    put("format", render.format.name.lowercase())
                    put("triangleCount", render.triangleCount)
                },
            )
        }
        put("warnings", buildJsonArray { model.warnings.forEach { add(JsonPrimitive(it)) } })
    }
}
