package dev.kstep.cli

import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingLimits
import dev.kstep.geometry.drawing.DrawingScale
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSections
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.shape.importer.StepImportErrorKind
import dev.kstep.shape.importer.StepImportOptions
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.importer.StepInputException
import dev.kstep.shape.importer.StepInputValidation
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Duration
import java.util.Base64
import kotlin.system.exitProcess

/**
 * Entry point of the drawing worker subprocess of `kstep drawing <file.step>` (ADR-0167). Not a user command: only
 * `runStepDrawing` starts this class, as a separate JVM with its own main class, supervised exactly like the
 * `kstep import` worker ([ImportWorkerSupervisor]: heap bound, wall-clock kill, orphan bound, private temp directory,
 * headless). The STEP file can be hostile, so it is never read inside the CLI process; import and hidden-line removal
 * share the one wall-clock timeout.
 *
 * The arguments are rebuilt by [drawingWorkerArgs] from an already validated command. The worker writes no user path:
 * it prints exactly one JSON line (`command` is `drawing`) that carries the SVG as base64; the supervisor process
 * decodes it ([decodeDrawingWorkerResult]) and writes the file atomically.
 */
object DrawingWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.DrawingWorker"

    /** Exit code of a worker started with arguments that are not valid (never happens via the CLI). */
    const val USAGE_EXIT_CODE: Int = 2

    /** What the worker may print: base64 of a 16 MiB SVG is about 22.4 MiB, plus the statistics. */
    const val MAX_STDOUT_BYTES: Int = 24 * 1024 * 1024

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val parsed = parseDrawingWorkerArgs(args.toList())
        if (parsed == null) {
            errLine("kstep drawing worker: invalid arguments")
            exitProcess(USAGE_EXIT_CODE)
        }
        startOrphanBound()
        val code = runDrawingWorker(parsed)
        if (code != 0) exitProcess(code)
    }

    private fun runDrawingWorker(args: DrawingWorkerArgs): Int {
        val bytes =
            try {
                StepInputValidation.readValidated(args.path)
            } catch (e: StepInputException) {
                return importFailure(e.kind, e.message.orEmpty())
            }
        val options = StepImportOptions(timeout = Duration.ofMillis(ImportWatchdog.resolveTimeoutMillis()))
        val model =
            when (val result = StepImporter.read(bytes, options)) {
                is StepImportResult.Failure -> return importFailure(result.kind, result.message)
                is StepImportResult.Success -> result.model
            }
        try {
            when (
                val outcome =
                    DrawingRenderer.renderImported(
                        model,
                        args.projection,
                        args.views,
                        args.isometric,
                        args.format,
                        args.sheet,
                        args.scale,
                        args.titleBlock,
                        args.dimensions,
                        args.sections,
                        args.centerlines,
                        args.pngWidth,
                    )
            ) {
                is DrawingOutcome.Rendered -> {
                    outLine(
                        buildJsonObject {
                            put("status", "success")
                            put("command", "drawing")
                            put("projection", outcome.projection.id)
                            put("isoMethod", outcome.projection.isoMethodNumber)
                            put("instances", outcome.instances)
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
                            put("warnings", buildJsonArray { outcome.warnings.forEach { add(JsonPrimitive(it)) } })
                            if (outcome.sections.isNotEmpty()) put("sections", sectionsJson(outcome.sections))
                            put("format", outcome.format.id)
                            put("scale", outcome.scale)
                            outcome.sheet?.let { put("sheet", it) }
                            put(
                                documentField(outcome.format),
                                Base64.getEncoder().encodeToString(outcome.document),
                            )
                        }.toString(),
                    )
                    return 0
                }
                is DrawingOutcome.Failed -> return drawingFailure(outcome.kind.id, outcome.message)
                is DrawingOutcome.ScriptFailed -> return drawingFailure(
                    "drawing_failed",
                    "the drawing could not be derived",
                )
            }
        } finally {
            model.close()
        }
    }

    private fun importFailure(
        kind: StepImportErrorKind,
        message: String,
    ): Int {
        outLine(importErrorReport(true, kind, message, command = "drawing"))
        return 1
    }

    private fun drawingFailure(
        kind: String,
        message: String,
    ): Int {
        outLine(
            buildJsonObject {
                put("status", "error")
                put("command", "drawing")
                put("errorKind", kind)
                put("message", message)
            }.toString(),
        )
        return 1
    }
}

/** The validated arguments of the worker. */
internal data class DrawingWorkerArgs(
    val path: String,
    val projection: ProjectionMethod?,
    val views: List<DrawingView>?,
    val isometric: Boolean,
    val format: DrawingFormat = DrawingFormat.SVG,
    val sheet: DrawingSheet? = null,
    val scale: ScaleChoice? = null,
    val titleBlock: TitleBlock? = null,
    val dimensions: DrawingDimensions? = null,
    val sections: List<DrawingSection> = emptyList(),
    val centerlines: Boolean = false,
    val pngWidth: Int? = null,
)

/**
 * Strict parser of the worker command line: exactly one path (no leading `-`, no control character), then optionally
 * `--projection first|third`, `--views a,b`, `--isometric`, `--pdf`, `--dxf` or `--png` (at most one; `--png-width n` only with `--png`), `--sheet`, `--orientation`, `--scale`, `--title-block-data` (ADR-0171) and `--dimensions overall` (ADR-0172) and `--centerlines` (ADR-0180), each at most once. Anything else is `null`.
 */
internal fun parseDrawingWorkerArgs(args: List<String>): DrawingWorkerArgs? {
    val path = args.firstOrNull() ?: return null
    if (path.isEmpty() || path.startsWith("-") || path.any { it.isISOControl() }) return null
    val tail = args.drop(1)
    val pdfCount = tail.count { it == PDF_FLAG }
    val dxfCount = tail.count { it == DXF_FLAG }
    val pngCount = tail.count { it == PNG_FLAG }
    if (pdfCount > 1 || dxfCount > 1 || pngCount > 1 || pdfCount + dxfCount + pngCount > 1) return null
    val widthAt = tail.indexOf(PNG_WIDTH_FLAG)
    var pngWidth: Int? = null
    var rest = tail
    if (widthAt >= 0) {
        if (pngCount != 1 || tail.count { it == PNG_WIDTH_FLAG } > 1) return null
        pngWidth = parsePngWidth(tail.getOrNull(widthAt + 1)) ?: return null
        rest = tail.filterIndexed { idx, _ -> idx != widthAt && idx != widthAt + 1 }
    }
    val options = parseDrawingOptions(rest.filter { it != PDF_FLAG && it != DXF_FLAG && it != PNG_FLAG }) ?: return null
    if (options.partsList) return null
    val format =
        when {
            pdfCount == 1 -> DrawingFormat.PDF
            dxfCount == 1 -> DrawingFormat.DXF
            pngCount == 1 -> DrawingFormat.PNG
            else -> DrawingFormat.SVG
        }
    return DrawingWorkerArgs(
        path,
        options.projection,
        options.views,
        options.isometric,
        format,
        options.sheet,
        options.scale,
        options.titleBlock,
        options.dimensions,
        options.sections,
        options.centerlines,
        pngWidth,
    )
}

/** The optional drawing flags shared by the STEP worker and the script export worker (ADR-0168). */
internal data class DrawingOptions(
    val projection: ProjectionMethod?,
    val views: List<DrawingView>?,
    val isometric: Boolean,
    val sheet: DrawingSheet? = null,
    val scale: ScaleChoice? = null,
    val titleBlock: TitleBlock? = null,
    val dimensions: DrawingDimensions? = null,
    val sections: List<DrawingSection> = emptyList(),
    val centerlines: Boolean = false,
    /** `--parts-list` (ADR-0215): the script export worker only; the STEP worker refuses it. */
    val partsList: Boolean = false,
)

/**
 * Strict parser of `--projection first|third`, `--views a,b` (1 to 4 distinct view ids), `--isometric`,
 * `--sheet A4|A3|A2|A1|A0`, `--orientation landscape|portrait` (only with `--sheet`) and `--scale auto|1:2|...`
 * (ADR-0170), each at most once, in any order. Any other token, a duplicate or an invalid value is `null`.
 */
internal fun parseDrawingOptions(tail: List<String>): DrawingOptions? {
    var projection: ProjectionMethod? = null
    var views: List<DrawingView>? = null
    var isometric = false
    var sheetSize: SheetSize? = null
    var orientation: SheetOrientation? = null
    var scale: ScaleChoice? = null
    var titleBlock: TitleBlock? = null
    var dimensions: DrawingDimensions? = null
    var centerlines = false
    var partsList = false
    val sections = ArrayList<DrawingSection>()
    var i = 0
    while (i < tail.size) {
        when (tail[i]) {
            "--section" -> {
                // repeatable (ADR-0178): up to four, unique names, no two sections on one plane
                sections += DrawingSection.parse(tail.getOrNull(i + 1) ?: return null) ?: return null
                if (DrawingSections.validate(sections) != null) return null
                i += 2
            }
            "--projection" -> {
                if (projection != null) return null
                projection =
                    when (tail.getOrNull(i + 1)) {
                        "first" -> ProjectionMethod.FIRST_ANGLE
                        "third" -> ProjectionMethod.THIRD_ANGLE
                        else -> return null
                    }
                i += 2
            }
            "--views" -> {
                if (views != null) return null
                val value = tail.getOrNull(i + 1) ?: return null
                val parsed = value.split(',').map { DrawingView.parse(it) ?: return null }
                if (parsed.isEmpty() ||
                    parsed.toSet().size != parsed.size ||
                    parsed.size > MAX_WORKER_VIEWS
                ) {
                    return null
                }
                views = parsed
                i += 2
            }
            "--isometric" -> {
                if (isometric) return null
                isometric = true
                i += 1
            }
            "--sheet" -> {
                if (sheetSize != null) return null
                sheetSize = SheetSize.parse(tail.getOrNull(i + 1) ?: return null) ?: return null
                i += 2
            }
            "--orientation" -> {
                if (orientation != null) return null
                orientation = SheetOrientation.parse(tail.getOrNull(i + 1) ?: return null) ?: return null
                i += 2
            }
            "--scale" -> {
                if (scale != null) return null
                scale = ScaleChoice.parse(tail.getOrNull(i + 1) ?: return null) ?: return null
                i += 2
            }
            "--dimensions" -> {
                if (dimensions != null) return null
                dimensions = DrawingDimensions.parse(tail.getOrNull(i + 1) ?: return null) ?: return null
                i += 2
            }
            "--parts-list" -> {
                if (partsList) return null
                partsList = true
                i += 1
            }
            "--centerlines" -> {
                if (centerlines) return null
                centerlines = true
                i += 1
            }
            TitleBlockCodec.FLAG -> {
                if (titleBlock != null) return null
                titleBlock = TitleBlockCodec.decode(tail.getOrNull(i + 1) ?: return null) ?: return null
                i += 2
            }
            else -> return null
        }
    }
    if (orientation != null && sheetSize == null) return null
    val sheet = sheetSize?.let { DrawingSheet(it, orientation ?: SheetOrientation.LANDSCAPE) }
    return DrawingOptions(
        projection,
        views,
        isometric,
        sheet,
        scale,
        titleBlock,
        dimensions,
        sections,
        centerlines,
        partsList,
    )
}

private const val MAX_WORKER_VIEWS = 4
private const val PDF_FLAG = "--pdf"
private const val DXF_FLAG = "--dxf"
private const val PNG_FLAG = "--png"
internal const val PNG_WIDTH_FLAG = "--png-width"

/** The worker's arguments, rebuilt from the already validated command (never the raw command line). */
internal fun drawingWorkerArgs(command: CliCommand.Drawing): List<String> =
    buildList {
        add(command.inputPath)
        command.projection?.let {
            add("--projection")
            add(if (it == ProjectionMethod.THIRD_ANGLE) "third" else "first")
        }
        command.views?.let {
            add("--views")
            add(it.joinToString(",") { v -> v.id })
        }
        if (command.addIsometric) add("--isometric")
        command.sheet?.let {
            add("--sheet")
            add(it.size.id)
            add("--orientation")
            add(it.orientation.id)
        }
        command.scale?.let {
            add("--scale")
            add(it.toString())
        }
        command.titleBlock?.let {
            add(TitleBlockCodec.FLAG)
            add(TitleBlockCodec.encode(it))
        }
        command.dimensions?.let {
            add("--dimensions")
            add(DrawingDimensions.ID_OVERALL)
        }
        command.sections.forEach {
            add("--section")
            add(it.toSpec())
        }
        if (command.centerlines) add("--centerlines")
        when (command.format) {
            DrawingFormat.PDF -> add(PDF_FLAG)
            DrawingFormat.DXF -> add(DXF_FLAG)
            DrawingFormat.PNG -> {
                add(PNG_FLAG)
                command.pngWidth?.let {
                    add(PNG_WIDTH_FLAG)
                    add(it.toString())
                }
            }
            DrawingFormat.SVG -> Unit
        }
    }

/** What the section of a drawing consists of, as the worker reports it (ADR-0176). */
internal data class SectionStatLine(
    val name: String,
    val direction: String,
    val parent: String,
    val visible: Int,
    val hidden: Int,
    val hatchLines: Int,
    val cutAreaMm2: Double,
)

internal fun sectionsJson(sections: List<dev.kstep.preview.drawing.DrawingSectionStats>): JsonArray =
    buildJsonArray {
        sections.forEach { s ->
            add(
                buildJsonObject {
                    put("name", s.name)
                    put("direction", s.directionId)
                    put("parent", s.parentView.id)
                    put("visible", s.visible)
                    put("hidden", s.hidden)
                    put("hatchLines", s.hatchLines)
                    put("cutAreaMm2", s.cutAreaMm2)
                },
            )
        }
    }

internal fun sectionLinesJson(sections: List<SectionStatLine>): JsonArray =
    buildJsonArray {
        sections.forEach { s ->
            add(
                buildJsonObject {
                    put("name", s.name)
                    put("direction", s.direction)
                    put("parent", s.parent)
                    put("visible", s.visible)
                    put("hidden", s.hidden)
                    put("hatchLines", s.hatchLines)
                    put("cutAreaMm2", s.cutAreaMm2)
                },
            )
        }
    }

private const val MAX_RESULT_SECTIONS = DrawingLimits.MAX_DRAWING_SECTIONS

/** Optional `sections` of a worker answer: strict types, at most [MAX_RESULT_SECTIONS]; `null` if anything is off. */
internal fun decodeSectionLines(element: kotlinx.serialization.json.JsonElement?): List<SectionStatLine>? {
    if (element == null) return emptyList()
    val array = element as? JsonArray ?: return null
    if (array.size > MAX_RESULT_SECTIONS) return null
    val decoded =
        array.map { e ->
            val o = e as? JsonObject ?: return null

            fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

            fun int(k: String) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

            val name = str("name")?.takeIf { DrawingSection.isValidName(it) } ?: return null
            val direction = str("direction")?.takeIf { KIND_SHAPE.matches(it) } ?: return null
            val parent = str("parent")?.takeIf { DrawingView.parse(it) != null } ?: return null
            val visible = int("visible")?.takeIf { it >= 0 } ?: return null
            val hidden = int("hidden")?.takeIf { it >= 0 } ?: return null
            val hatch = int("hatchLines")?.takeIf { it >= 0 } ?: return null
            val area =
                (o["cutAreaMm2"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf {
                    it.isFinite() &&
                        it >= 0.0
                }
                    ?: return null
            SectionStatLine(name, direction, parent, visible, hidden, hatch, area)
        }
    if (decoded.map { it.name }.toSet().size != decoded.size) return null
    return decoded
}

/** Line counts of one drawn view, as the worker reports them. */
internal data class ViewStatLine(
    val view: String,
    val direction: String,
    val visible: Int,
    val hidden: Int,
)

internal sealed interface DrawingWorkerResult {
    class Success(
        val document: ByteArray,
        val format: DrawingFormat,
        val projection: ProjectionMethod,
        val stats: List<ViewStatLine>,
        val instances: Int,
        val warnings: List<String>,
        val scale: String = "1:1",
        val sheet: String? = null,
        val sections: List<SectionStatLine> = emptyList(),
    ) : DrawingWorkerResult

    data class Error(
        val kind: String,
        val message: String,
    ) : DrawingWorkerResult
}

private const val MAX_RESULT_TEXT_CHARS = 300
private const val MAX_RESULT_WARNINGS = 100
private const val MAX_RESULT_VIEWS = 8

private val INVALID_RESULT = DrawingWorkerResult.Error("read_failed", "the drawing worker returned an invalid result")
private val KIND_SHAPE = Regex("[a-z][a-z_]{0,39}")

private fun safeText(raw: String): String =
    raw
        .filter { it.code >= 0x20 && it.code != 0x7f }
        .take(MAX_RESULT_TEXT_CHARS)

/**
 * Decodes the worker's one JSON line. Everything is checked: the worker is a separate process that read a hostile file,
 * so a malformed or oversized answer is `read_failed`, never an exception, and every text is stripped of control
 * characters and shortened. The SVG must be plain ASCII starting with `<?xml` or `<svg` (the writer emits only numbers
 * and fixed ids) and at most [RenderLimits.DRAWING_MAX_SVG_BYTES] bytes.
 */
internal fun decodeDrawingWorkerResult(
    stdout: ByteArray,
    expected: DrawingFormat = DrawingFormat.SVG,
): DrawingWorkerResult {
    val json =
        try {
            Json.parseToJsonElement(String(stdout, ImportWorkerLaunch.stdoutCharset())) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return INVALID_RESULT

    fun str(
        o: JsonObject,
        key: String,
    ): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    fun int(
        o: JsonObject,
        key: String,
    ): Int? = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    if (str(json, "command") != "drawing") return INVALID_RESULT
    when (str(json, "status")) {
        "error" -> {
            val kind = str(json, "errorKind") ?: return INVALID_RESULT
            val message = str(json, "message") ?: return INVALID_RESULT
            return DrawingWorkerResult.Error(
                if (KIND_SHAPE.matches(kind)) kind else "read_failed",
                safeText(message),
            )
        }
        "success" -> Unit
        else -> return INVALID_RESULT
    }
    val projectionId = str(json, "projection") ?: return INVALID_RESULT
    val projection = ProjectionMethod.entries.firstOrNull { it.id == projectionId } ?: return INVALID_RESULT
    val instances = int(json, "instances")?.takeIf { it >= 1 } ?: return INVALID_RESULT
    val viewsJson = json["views"] as? JsonArray ?: return INVALID_RESULT
    if (viewsJson.isEmpty() || viewsJson.size > MAX_RESULT_VIEWS) return INVALID_RESULT
    val stats =
        viewsJson.map { element ->
            val o = element as? JsonObject ?: return INVALID_RESULT
            val view = str(o, "view") ?: return INVALID_RESULT
            val direction = str(o, "direction") ?: return INVALID_RESULT
            val visible = int(o, "visible")?.takeIf { it >= 0 } ?: return INVALID_RESULT
            val hidden = int(o, "hidden")?.takeIf { it >= 0 } ?: return INVALID_RESULT
            if (DrawingView.parse(view) == null || !KIND_SHAPE.matches(direction)) return INVALID_RESULT
            ViewStatLine(view, direction, visible, hidden)
        }
    val warningsJson = json["warnings"] as? JsonArray ?: return INVALID_RESULT
    val warnings =
        warningsJson.take(MAX_RESULT_WARNINGS).map { w ->
            safeText((w as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return INVALID_RESULT)
        }
    // Never trust the child's format alone: it must be the requested one and carry the matching field.
    val declared = str(json, "format")?.let { id -> DrawingFormat.entries.firstOrNull { it.id == id } }
    if (declared != expected) return INVALID_RESULT
    val encoded = str(json, documentField(expected)) ?: return INVALID_RESULT
    val maxEncoded = ((maxDrawingBytes(expected) + 2) / 3) * 4
    if (encoded.isEmpty() || encoded.length > maxEncoded) return INVALID_RESULT
    val svg =
        try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return INVALID_RESULT
        }
    if (!validateDrawingDocument(svg, expected)) return INVALID_RESULT
    // The echoed scale and sheet are only shown after the same strict parsing; anything else is dropped.
    val scale = str(json, "scale")?.let { DrawingScale.parse(it) }?.toString() ?: "1:1"
    val sheet =
        str(json, "sheet")?.let { label ->
            val parts = label.split(' ')
            val size = parts.getOrNull(0)?.let { SheetSize.parse(it) }
            val orientation = parts.getOrNull(1)?.let { SheetOrientation.parse(it) }
            if (parts.size == 2 && size != null && orientation != null) DrawingSheet(size, orientation).label else null
        }
    val sections = decodeSectionLines(json["sections"]) ?: return INVALID_RESULT
    return DrawingWorkerResult.Success(svg, expected, projection, stats, instances, warnings, scale, sheet, sections)
}

/** The size cap of a drawing document of [format]; the two caps are separate constants on purpose (ADR-0169). */
internal fun maxDrawingBytes(format: DrawingFormat): Int =
    when (format) {
        DrawingFormat.SVG -> RenderLimits.DRAWING_MAX_SVG_BYTES
        DrawingFormat.PDF -> RenderLimits.DRAWING_MAX_PDF_BYTES
        DrawingFormat.DXF -> RenderLimits.DRAWING_MAX_DXF_BYTES
        DrawingFormat.PNG -> RenderLimits.DRAWING_MAX_PNG_BYTES
    }

/** The JSON field that carries the base64 document of [format]. */
internal fun documentField(format: DrawingFormat): String =
    when (format) {
        DrawingFormat.SVG -> "svgBase64"
        DrawingFormat.PDF -> "pdfBase64"
        DrawingFormat.DXF -> "dxfBase64"
        DrawingFormat.PNG -> "pngBase64"
    }

/**
 * The shared check of a drawing document that came from another process. SVG: plain ASCII starting with `<?xml` or
 * `<svg`. DXF: ASCII without NUL, starts with `0\nSECTION\n2\nHEADER\n`, ends with `0\nEOF\n`. PNG: signature, an IHDR first chunk with sane dimensions and the IEND chunk at the end (the header is read, the image is never decoded). PDF: header `%PDF-1.4\n`, trailer `%%EOF\n`; the binary marker comment (bytes above 0x7F) is allowed, a NUL
 * byte in the first kilobyte is not. Both: not empty, within the format's size cap.
 */
internal fun validateDrawingDocument(
    bytes: ByteArray,
    format: DrawingFormat,
): Boolean {
    if (bytes.isEmpty() || bytes.size > maxDrawingBytes(format)) return false
    return when (format) {
        DrawingFormat.SVG -> {
            if (bytes.any { it < 0 }) return false
            val head = String(bytes, 0, minOf(bytes.size, 5), Charsets.US_ASCII)
            head.startsWith("<?xml") || head.startsWith("<svg")
        }
        DrawingFormat.PDF -> {
            val header = "%PDF-1.4\n".toByteArray(Charsets.US_ASCII)
            val tail = "%%EOF\n".toByteArray(Charsets.US_ASCII)
            if (bytes.size < header.size + tail.size) return false
            if (!bytes.copyOfRange(0, header.size).contentEquals(header)) return false
            if (!bytes.copyOfRange(bytes.size - tail.size, bytes.size).contentEquals(tail)) return false
            (0 until minOf(bytes.size, 1024)).none { bytes[it].toInt() == 0 }
        }
        DrawingFormat.DXF -> {
            // 7-bit clean, no NUL anywhere, DXF opening and EOF marker (ADR-0173).
            if (bytes.any { it < 1 }) return false
            val head = "0\nSECTION\n2\nHEADER\n"
            val tail = "0\nEOF\n"
            if (bytes.size < head.length + tail.length) return false
            val text = String(bytes, Charsets.US_ASCII)
            text.startsWith(head) && text.endsWith(tail)
        }
        DrawingFormat.PNG -> validPngDocument(bytes)
    }
}

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private val PNG_IEND = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
private const val PNG_MIN_BYTES = 8 + 25 + 12

/** Structure check of a PNG from another process (ADR-0181); reads the IHDR numbers only, never decodes. */
internal fun validPngDocument(bytes: ByteArray): Boolean {
    if (bytes.size < PNG_MIN_BYTES) return false
    if (!bytes.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) return false
    if (!bytes.copyOfRange(bytes.size - 12, bytes.size).contentEquals(PNG_IEND)) return false
    if (String(bytes, 12, 4, Charsets.US_ASCII) != "IHDR") return false

    fun u32(at: Int): Long =
        ((bytes[at].toLong() and 0xFF) shl 24) or ((bytes[at + 1].toLong() and 0xFF) shl 16) or
            ((bytes[at + 2].toLong() and 0xFF) shl 8) or (bytes[at + 3].toLong() and 0xFF)
    if (u32(8) != 13L) return false
    val w = u32(16)
    val h = u32(20)
    val max = RenderLimits.DRAWING_MAX_PNG_DIMENSION
    return w in 1..max && h in 1..max && w * h <= RenderLimits.DRAWING_MAX_PNG_PIXELS
}
