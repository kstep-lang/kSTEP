package dev.kstep.mcp.tools

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.geometry.drawing.TitleBlockDate
import dev.kstep.mcp.DrawingDocumentFormat
import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.mcp.DrawingRunResponse
import dev.kstep.mcp.DrawingRunner
import dev.kstep.mcp.DrawingSectionArg
import dev.kstep.mcp.DrawingTitleBlock
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.drawingFailedError
import dev.kstep.mcp.limitExceededError
import dev.kstep.mcp.mcpToolCall
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import java.time.Clock
import kotlin.math.roundToInt

private val logger = KotlinLogging.logger {}

private const val TOOL_NAME = "drawing"

/** The raw SVG bytes an inline answer may carry (the serialised answer is measured separately). */
internal const val MAX_INLINE_SVG_BYTES = 48 * 1024

/** The bound of the whole serialised inline answer (structured content plus text). */
internal const val MAX_DRAWING_RESPONSE_BYTES = 64 * 1024

internal const val MAX_DRAWING_WARNINGS = 20
private const val MAX_WARNING_CHARS = 300
private const val MAX_VIEWS = 4
private const val MAX_RESULT_VIEWS = 8

/** At most this many sections per drawing (ADR-0178); equals `DrawingLimits.MAX_DRAWING_SECTIONS`. */
private const val MAX_RESULT_SECTIONS = 4
private const val MAX_SVG_BYTES = 16 * 1024 * 1024
private const val MAX_PDF_BYTES = 16 * 1024 * 1024
private const val MAX_DXF_BYTES = 16 * 1024 * 1024
private const val MAX_PNG_BYTES = 16 * 1024 * 1024
private const val MIN_PNG_WIDTH = 800
private const val MAX_PNG_WIDTH = 8000
private const val MAX_PNG_DIMENSION = 16_384
private const val MAX_PNG_PIXELS = 64_000_000L
private const val MAX_SCRIPT_LINES = 5

/**
 * The view ids (`DrawingView.id`) and projection ids (`ProjectionMethod.id`) of the drawing kernel. `kstep-mcp` does
 * not depend on `kstep-geometry` (ADR-0024), so they are repeated here; a parity test in `kstep-tests` keeps them in
 * step.
 */
val DRAWING_VIEW_IDS = listOf("front", "top", "side", "isometric")
val DRAWING_PROJECTION_IDS = listOf("first_angle", "third_angle")

/** Sheet sizes, orientations and ISO 5455 scales (ADR-0170), repeated for the same reason as the ids above. */
val DRAWING_SHEET_IDS = listOf("A4", "A3", "A2", "A1", "A0")
val DRAWING_ORIENTATION_IDS = listOf("landscape", "portrait")
val DRAWING_DIMENSIONS_IDS = listOf("overall")

/** The cutting planes of the `section` argument (ADR-0176): the model axes and the standard view names. */
val DRAWING_SECTION_PLANE_IDS = listOf("x", "y", "z", "front", "top", "side")

/** The largest absolute section offset in model mm, as in the geometry module. */
private const val MAX_SECTION_OFFSET = 1e7
val TITLE_BLOCK_FIELD_IDS =
    listOf("title", "drawingNumber", "owner", "creator", "approver", "date", "revision", "documentType")
const val MAX_TITLE_BLOCK_CHARS = 120
val DRAWING_SCALE_IDS =
    listOf(
        "auto",
        "50:1",
        "20:1",
        "10:1",
        "5:1",
        "2:1",
        "1:1",
        "1:2",
        "1:5",
        "1:10",
        "1:20",
        "1:50",
        "1:100",
        "1:200",
        "1:500",
        "1:1000",
        "1:2000",
        "1:5000",
        "1:10000",
    )

private val STEP_SUFFIXES = listOf(".step", ".stp")
private const val SCRIPT_SUFFIX_ARG = ".kstep.kts"
private const val PATH_ERROR = "path must be a .kstep.kts, .step or .stp file inside the working folder"
private val DIRECTION_SHAPE = Regex("[a-z][a-z_]{0,39}")
private val KIND_SHAPE = Regex("[a-z][a-z_]{0,39}")

private val INPUT_SCHEMA =
    ToolSchema(
        properties =
            buildJsonObject {
                putJsonObject("path") {
                    put("type", "string")
                    put(
                        "description",
                        "A *.kstep.kts script or a .step/.stp file, relative to the server's working folder.",
                    )
                }
                putJsonObject("views") {
                    put("type", "array")
                    put("minItems", 1)
                    put("maxItems", MAX_VIEWS)
                    put("uniqueItems", true)
                    putJsonObject("items") {
                        put("type", "string")
                        putJsonArray("enum") { DRAWING_VIEW_IDS.forEach { add(JsonPrimitive(it)) } }
                    }
                    put(
                        "description",
                        "The views to draw, in this order. Default: the script's drawing { } block, " +
                            "else front, top, side.",
                    )
                }
                putJsonObject("projection") {
                    put("type", "string")
                    putJsonArray("enum") { DRAWING_PROJECTION_IDS.forEach { add(JsonPrimitive(it)) } }
                    put(
                        "description",
                        "first_angle (ISO method 1, the European default) or third_angle (ISO method 3).",
                    )
                }
                putJsonObject("isometric") {
                    put("type", "boolean")
                    put("description", "Adds the isometric view to the views (at most four views in all).")
                }
                putJsonObject("sheet") {
                    put("type", "string")
                    putJsonArray("enum") { DRAWING_SHEET_IDS.forEach { add(JsonPrimitive(it)) } }
                    put(
                        "description",
                        "Draws on an ISO sheet A4..A0 with a frame (default: the script's drawing { } block, else " +
                            "no sheet). Without scale the largest standard scale that fits is chosen.",
                    )
                }
                putJsonObject("orientation") {
                    put("type", "string")
                    putJsonArray("enum") { DRAWING_ORIENTATION_IDS.forEach { add(JsonPrimitive(it)) } }
                    put("description", "Sheet orientation, default landscape. Needs sheet.")
                }
                putJsonObject("scale") {
                    put("type", "string")
                    putJsonArray("enum") { DRAWING_SCALE_IDS.forEach { add(JsonPrimitive(it)) } }
                    put(
                        "description",
                        "ISO 5455 scale or auto. Default: the script's block, else 1:1 (auto with a sheet). " +
                            "A drawing " +
                            "that does not fit the sheet fails with drawing_does_not_fit and is never clipped.",
                    )
                }
                putJsonObject("dimensions") {
                    put("type", "string")
                    putJsonArray("enum") { DRAWING_DIMENSIONS_IDS.forEach { add(JsonPrimitive(it)) } }
                    put(
                        "description",
                        "Adds the overall width and height of every view as dimensions (extension lines, arrows, the " +
                            "true model size in mm). Default: the script's block, else none; without it the output " +
                            "is unchanged. The space is reserved, so the scale may shrink or the drawing may not fit.",
                    )
                }
                putJsonObject("centerlines") {
                    put("type", "boolean")
                    put(
                        "description",
                        "Adds centre lines (long-dash-dot) along every hole, shaft, cone and sphere axis where it " +
                            "lies in the view plane, and a centre mark where it is seen end-on. Default false " +
                            "(then the script's block decides, else none; without it the output is unchanged). " +
                            "The isometric view gets none; quarter-turn fillets never produce one.",
                    )
                }
                putJsonObject("parts_list") {
                    put("type", "boolean")
                    put(
                        "description",
                        "parts_list=true draws a parts list of the single top assembly on the sheet (needs a sheet; " +
                            "script input only; off by default).",
                    )
                }
                putJsonObject("png_width") {
                    put("type", "integer")
                    put("minimum", MIN_PNG_WIDTH)
                    put("maximum", MAX_PNG_WIDTH)
                    put(
                        "description",
                        "Pixel width of a PNG, default 3600; the height follows the drawing's aspect ratio. " +
                            "Only with out ending in .png.",
                    )
                }
                putJsonObject("section") {
                    putJsonArray("oneOf") {
                        add(sectionObjectSchema())
                        add(
                            buildJsonObject {
                                put("type", "array")
                                put("minItems", 1)
                                put("maxItems", MAX_RESULT_SECTIONS)
                                put("items", sectionObjectSchema())
                            },
                        )
                    }
                    put(
                        "description",
                        "Full section views: one object (backward compatible) or an array of up to 4 objects with " +
                            "distinct names. The plane axis = offset (model mm) cuts the part, the material on " +
                            "the viewer's side is removed, the cut faces are hatched and each view is drawn below " +
                            "the others, labelled A-A, B-B, ... plane is x, y, z or front (y), top (z), side (x). " +
                            "Each plane must cut the part, and a view that shows the cutting plane (front, top or " +
                            "side) must be among the views. At most 64 placed instances. Default: the script's " +
                            "block, else none.",
                    )
                }
                putJsonObject("title_block") {
                    put("type", "object")
                    put("additionalProperties", false)
                    putJsonObject("properties") {
                        for (id in TITLE_BLOCK_FIELD_IDS) {
                            putJsonObject(id) {
                                put("type", "string")
                                put("minLength", 1)
                                put("maxLength", MAX_TITLE_BLOCK_CHARS)
                            }
                        }
                    }
                    put(
                        "description",
                        "Draws a title block in the lower right of the sheet frame. Needs sheet (else it is ignored " +
                            "with a warning). Fields, all optional text of 1 to $MAX_TITLE_BLOCK_CHARS characters: " +
                            "title, drawingNumber, owner, creator, approver, date (free text; the value \"today\" is " +
                            "replaced by the current date as YYYY-MM-DD), revision, " +
                            "documentType. " +
                            "Scale, sheet number, unit and projection symbol are filled in automatically; an empty " +
                            "object draws only those. Replaces a title block of the script as a whole.",
                    )
                }
                putJsonObject("out") {
                    put("type", "string")
                    put(
                        "description",
                        "A new .svg, .pdf, .dxf or .png file in the working folder (never replaced); the " +
                            "extension chooses the format. Without it the SVG is returned in the answer if it is at " +
                            "most 48 KiB, otherwise " +
                            "the call fails and asks for out. A PDF, DXF or PNG is never returned in the answer, " +
                            "so it " +
                            "always needs out.",
                    )
                }
            },
        required = listOf("path"),
    )

/**
 * Registers `drawing` (ADR-0168). Only called when the server was started with `--allow-drawing`. The working folder is
 * fixed here once, as a real path; every argument is checked against it on each call.
 */
fun registerDrawingTool(
    server: Server,
    runner: DrawingRunner,
    workDir: Path = Path.of("").toRealPath(),
    clock: Clock = Clock.systemDefaultZone(),
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = TOOL_NAME,
        description =
            "Runs .kstep.kts scripts as local code. " +
                "Draws orthographic views with hidden lines (mm, scale 1:1 by default, optionally on a sheet A4..A0 " +
                "at a standard scale) of a *.kstep.kts script or a .step/.stp file " +
                "in the working folder, in a separate, time-limited process. It needs the native geometry bridge " +
                "(OpenCascade). Views: front, top, side, isometric (at most four); projection first_angle " +
                "(default) or third_angle. Without out the SVG comes back in the answer if it is at most 48 KiB; " +
                "with out a new .svg, vector .pdf, DXF R12 .dxf or greyscale .png file (the extension " +
                "decides) is written and never replaces a file. A script's drawing { } block gives the default views " +
                "and projection. " +
                "title_block adds a title block (needs sheet; otherwise ignored with a warning). " +
                "dimensions=overall adds the overall width and height of each view (off by default). " +
                "centerlines=true adds centre lines of holes, shafts and spheres (off by default). " +
                "parts_list=true draws a parts list of the single top assembly on the sheet (needs a sheet; " +
                "script input only; off by default). " +
                "section {name, plane, offset} (or an array of up to 4) adds hatched full section views with their " +
                "cutting-plane marks. " +
                "For sketch contours use run_script with out=*.svg. " +
                "Executes scripts as local code with your user rights; use only scripts you trust.",
        inputSchema = INPUT_SCHEMA,
    ) { request ->
        mcpToolCall(TOOL_NAME) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val unknown =
                args.keys -
                    setOf(
                        "path",
                        "views",
                        "projection",
                        "isometric",
                        "sheet",
                        "orientation",
                        "scale",
                        "title_block",
                        "dimensions",
                        "centerlines",
                        "png_width",
                        "parts_list",
                        "section",
                        "out",
                    )
            if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${unknown.first().take(40)}")
            val pathArg = strictString(args["path"], "path") ?: throw ToolInputException("path is required")
            val (source, stepInput) = resolveDrawingSource(root, pathArg)
            var views = parseViews(args["views"])
            val projection = parseProjection(args["projection"])
            val isometric = strictBoolean(args["isometric"], "isometric") ?: false
            var addIsometric = false
            if (isometric) {
                if (views == null) {
                    addIsometric = true
                } else if ("isometric" !in views) {
                    views = views + "isometric"
                    if (views.size > MAX_VIEWS) throw ToolInputException("too many views (max $MAX_VIEWS)")
                }
            }
            val sheet = parseEnum(args["sheet"], "sheet", DRAWING_SHEET_IDS)
            val orientation = parseEnum(args["orientation"], "orientation", DRAWING_ORIENTATION_IDS)
            val scale = parseEnum(args["scale"], "scale", DRAWING_SCALE_IDS)
            if (orientation != null && sheet == null) throw ToolInputException("orientation needs sheet")
            val titleBlock = parseTitleBlock(args["title_block"], clock)
            val dimensions = parseEnum(args["dimensions"], "dimensions", DRAWING_DIMENSIONS_IDS)
            val centerlines = strictBoolean(args["centerlines"], "centerlines") ?: false
            val sections = parseSections(args["section"])
            val partsList = strictBoolean(args["parts_list"], "parts_list") ?: false
            val pngWidth = strictInt(args["png_width"], "png_width", MIN_PNG_WIDTH, MAX_PNG_WIDTH)
            val out =
                strictString(
                    args["out"],
                    "out",
                )?.let { resolveNewFile(root, it, "out", listOf(".svg", ".pdf", ".dxf", ".png")) }
            val outName =
                out
                    ?.fileName
                    ?.toString()
                    ?.lowercase()
                    .orEmpty()
            val format =
                when {
                    outName.endsWith(".pdf") -> DrawingDocumentFormat.PDF
                    outName.endsWith(".dxf") -> DrawingDocumentFormat.DXF
                    outName.endsWith(".png") -> DrawingDocumentFormat.PNG
                    else -> DrawingDocumentFormat.SVG
                }
            if (pngWidth != null && format != DrawingDocumentFormat.PNG) {
                throw ToolInputException("png_width needs out ending in .png")
            }
            logger.info { "drawing started: step=$stepInput keepOutput=${out != null} format=${format.id}" }
            val response =
                runner.draw(
                    DrawingRunRequest(
                        source,
                        stepInput,
                        views,
                        projection,
                        addIsometric,
                        format,
                        sheet,
                        orientation,
                        scale,
                        titleBlock,
                        dimensions,
                        sections,
                        centerlines,
                        pngWidth,
                        partsList,
                    ),
                )
            toResult(response, stepInput, format, out, root)
        }
    }
}

private fun resolveDrawingSource(
    root: Path,
    arg: String,
): Pair<Path, Boolean> {
    // `.kstep.kts` stays case-sensitive (as for run_script), the STEP endings are not.
    val step = arg.endsWith(".step", ignoreCase = true) || arg.endsWith(".stp", ignoreCase = true)
    val script = arg.endsWith(SCRIPT_SUFFIX_ARG)
    if (!step && !script) {
        checkText(arg, "path")
        throw ToolInputException(PATH_ERROR)
    }
    val suffixes = if (step) STEP_SUFFIXES else listOf(SCRIPT_SUFFIX_ARG)
    return resolveExistingFile(root, arg, "path", suffixes, ignoreCase = step) to step
}

private fun cleanShort(text: String): String = text.filter { !it.isISOControl() }.take(20)

private fun parseViews(value: JsonElement?): List<String>? {
    if (value == null) return null
    val array = value as? JsonArray ?: throw ToolInputException("views must be an array of strings")
    if (array.isEmpty()) throw ToolInputException("views must not be empty")
    if (array.size > MAX_VIEWS) throw ToolInputException("too many views (max $MAX_VIEWS)")
    val ids = mutableListOf<String>()
    for (element in array) {
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) throw ToolInputException("views must be an array of strings")
        val id = primitive.content
        if (id !in DRAWING_VIEW_IDS) throw ToolInputException("unknown view: ${cleanShort(id)}")
        if (id in ids) throw ToolInputException("duplicate view: $id")
        ids += id
    }
    return ids
}

private fun parseEnum(
    value: JsonElement?,
    name: String,
    allowed: List<String>,
): String? {
    val id = strictString(value, name) ?: return null
    if (id !in allowed) throw ToolInputException("$name must be one of ${allowed.joinToString(", ")}")
    return id
}

/** Strict: an object with only the known keys, string values of 1..120 characters without control characters. */
private fun parseTitleBlock(
    value: JsonElement?,
    clock: Clock,
): DrawingTitleBlock? {
    if (value == null) return null
    val obj = value as? JsonObject ?: throw ToolInputException("title_block must be an object")
    val unknown = obj.keys - TITLE_BLOCK_FIELD_IDS.toSet()
    if (unknown.isNotEmpty()) throw ToolInputException("unknown title_block field: ${cleanShort(unknown.first())}")
    val values = HashMap<String, String>()
    for ((key, element) in obj) {
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) throw ToolInputException("title_block.$key must be a string")
        // The exact keyword `today` becomes the ISO date before the checks (ADR-0179); other values stay free text.
        val text = if (key == "date") TitleBlockDate.resolveToday(primitive.content, clock)!! else primitive.content
        val count = text.codePointCount(0, text.length)
        if (count < 1 || count > MAX_TITLE_BLOCK_CHARS) {
            throw ToolInputException("title_block.$key must be 1 to $MAX_TITLE_BLOCK_CHARS characters")
        }
        if (!cleanTitleText(text)) throw ToolInputException("title_block.$key must not contain control characters")
        values[key] = text
    }
    return DrawingTitleBlock(
        values["title"],
        values["drawingNumber"],
        values["owner"],
        values["creator"],
        values["approver"],
        values["date"],
        values["revision"],
        values["documentType"],
    )
}

private fun cleanTitleText(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029 || cp in 0xD800..0xDFFF) return false
        i += Character.charCount(cp)
    }
    return true
}

private fun sectionObjectSchema() =
    buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        putJsonObject("properties") {
            putJsonObject("name") {
                put("type", "string")
                put("pattern", "^[A-Z]$")
            }
            putJsonObject("plane") {
                put("type", "string")
                putJsonArray("enum") { DRAWING_SECTION_PLANE_IDS.forEach { add(JsonPrimitive(it)) } }
            }
            putJsonObject("offset") {
                put("type", "number")
                put("minimum", -MAX_SECTION_OFFSET)
                put("maximum", MAX_SECTION_OFFSET)
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("name"))
            add(JsonPrimitive("plane"))
            add(JsonPrimitive("offset"))
        }
    }

/** The model axis of a section plane id: `front` is y, `top` is z, `side` is x. */
private fun planeAxis(plane: String): String =
    when (plane) {
        "front" -> "y"
        "top" -> "z"
        "side" -> "x"
        else -> plane
    }

/**
 * Strict (ADR-0178): one section object, or an array of 1 to 4 of them; names are distinct and no two sections use
 * the same plane and offset. Errors of an array element carry its index.
 */
private fun parseSections(value: JsonElement?): List<DrawingSectionArg> {
    if (value == null) return emptyList()
    val list =
        when (value) {
            is JsonObject -> listOf(parseSection(value, "section"))
            is kotlinx.serialization.json.JsonArray -> {
                if (value.isEmpty()) throw ToolInputException("section must not be empty")
                if (value.size > MAX_RESULT_SECTIONS) {
                    throw ToolInputException("section may have at most $MAX_RESULT_SECTIONS entries")
                }
                value.mapIndexed { i, e -> parseSection(e, "section[$i]") }
            }
            else -> throw ToolInputException("section must be an object or an array of objects")
        }
    for (i in list.indices) {
        for (j in 0 until i) {
            if (list[j].name == list[i].name) {
                throw ToolInputException("section name ${list[i].name} is used twice")
            }
            if (planeAxis(list[j].plane) == planeAxis(list[i].plane) && list[j].offset == list[i].offset) {
                throw ToolInputException("sections ${list[j].name} and ${list[i].name} use the same plane")
            }
        }
    }
    return list
}

/** Strict: an object with exactly `name` (one capital letter), `plane` (an id) and `offset` (a finite JSON number). */
private fun parseSection(
    value: JsonElement,
    label: String,
): DrawingSectionArg {
    val obj = value as? JsonObject ?: throw ToolInputException("$label must be an object")
    val unknown = obj.keys - setOf("name", "plane", "offset")
    if (unknown.isNotEmpty()) throw ToolInputException("unknown $label field: ${cleanShort(unknown.first())}")
    val name = strictString(obj["name"], "$label.name") ?: throw ToolInputException("$label.name is required")
    if (name.length != 1 ||
        name[0] !in 'A'..'Z'
    ) {
        throw ToolInputException("$label.name must be one capital letter A-Z")
    }
    val plane = parseEnum(obj["plane"], "$label.plane", DRAWING_SECTION_PLANE_IDS)
    if (plane == null) throw ToolInputException("$label.plane is required")
    val offsetElement = obj["offset"] ?: throw ToolInputException("$label.offset is required")
    val primitive = offsetElement as? JsonPrimitive
    val offset = primitive?.takeIf { !it.isString }?.content?.toDoubleOrNull()
    if (offset == null || !offset.isFinite() || kotlin.math.abs(offset) > MAX_SECTION_OFFSET) {
        throw ToolInputException("$label.offset must be a number between -1e7 and 1e7 (mm)")
    }
    return DrawingSectionArg(name, plane, offset)
}

private fun parseProjection(value: JsonElement?): String? {
    val id = strictString(value, "projection") ?: return null
    if (id !in DRAWING_PROJECTION_IDS) throw ToolInputException("projection must be first_angle or third_angle")
    return id
}

private fun toResult(
    response: DrawingRunResponse,
    stepInput: Boolean,
    format: DrawingDocumentFormat,
    out: Path?,
    root: Path,
): CallToolResult =
    when (val outcome = interpretDrawing(response, stepInput, format)) {
        is DrawingOutcomeResult.Failed -> failure(outcome)
        is DrawingOutcomeResult.Ok -> if (out != null) writeOut(outcome, out, root) else inline(outcome)
    }

private fun writeOut(
    outcome: DrawingOutcomeResult.Ok,
    out: Path,
    root: Path,
): CallToolResult {
    try {
        // No-clobber and atomic (ADR-0184): an existing file or link at the target is never touched,
        // and a failure leaves neither a partial output nor a stray temporary file behind.
        AtomicFileWriter.write(out, outcome.document, replaceExisting = false, createParentDirectories = false)
    } catch (_: FileAlreadyExistsException) {
        // appeared meanwhile: it is not ours, so it is left alone
        return drawingFailedError("io_error", "the output file appeared meanwhile and is never replaced")
    } catch (_: IOException) {
        return drawingFailedError("io_error", "the drawing could not be written")
    }
    val relative = root.relativize(out).toString().replace('\\', '/')
    val structured = outcome.statistics(outcome.document.size, "out" to JsonPrimitive(relative))
    return CallToolResult(
        content = listOf(TextContent(text = outcome.summary("Wrote $relative"))),
        structuredContent = structured,
    )
}

private fun inline(outcome: DrawingOutcomeResult.Ok): CallToolResult {
    val size = outcome.document.size
    val tooLarge =
        "SVG is $size bytes, more than $MAX_INLINE_SVG_BYTES for an inline answer; pass out to write it to a file"
    if (size > MAX_INLINE_SVG_BYTES) return drawingFailedError("too_large_inline", tooLarge)
    val structured = outcome.statistics(size, "svg" to JsonPrimitive(String(outcome.document, Charsets.US_ASCII)))
    val text = outcome.summary("Drew")
    // JSON escaping of the quotes makes the answer larger than the raw SVG: the serialised size is what is bounded.
    if (structured.toString().toByteArray(Charsets.UTF_8).size + text.toByteArray(Charsets.UTF_8).size >
        MAX_DRAWING_RESPONSE_BYTES
    ) {
        return drawingFailedError("too_large_inline", tooLarge)
    }
    return CallToolResult(content = listOf(TextContent(text = text)), structuredContent = structured)
}

private fun failure(failed: DrawingOutcomeResult.Failed): CallToolResult =
    when (failed.kind) {
        "limit_exceeded" -> limitExceededError(failed.message)
        else -> drawingFailedError(failed.kind, failed.message, failed.lines)
    }

/** A checked, rebuilt worker answer. */
internal sealed interface DrawingOutcomeResult {
    class Ok(
        val projection: String,
        val isoMethod: Int,
        val instances: Int,
        val views: List<ViewLine>,
        val warnings: List<String>,
        val document: ByteArray,
        val format: DrawingDocumentFormat = DrawingDocumentFormat.SVG,
        val scale: String = "1:1",
        val sheet: String? = null,
        val sections: List<SectionLine> = emptyList(),
    ) : DrawingOutcomeResult {
        fun statistics(
            bytes: Int,
            extra: Pair<String, JsonElement>,
        ): JsonObject =
            buildJsonObject {
                put("status", "success")
                put("projection", projection)
                put("isoMethod", isoMethod)
                put("instances", instances)
                put("scale", scale)
                sheet?.let { put("sheet", it) }
                putJsonArray("views") {
                    views.forEach {
                        add(
                            buildJsonObject {
                                put("view", it.view)
                                put("direction", it.direction)
                                put("visible", it.visible)
                                put("hidden", it.hidden)
                            },
                        )
                    }
                }
                put("warnings", buildJsonArray { warnings.forEach { add(JsonPrimitive(it)) } })
                if (sections.isNotEmpty()) {
                    putJsonArray("sections") {
                        sections.forEach {
                            add(
                                buildJsonObject {
                                    put("name", it.name)
                                    put("direction", it.direction)
                                    put("parent", it.parent)
                                    put("visible", it.visible)
                                    put("hidden", it.hidden)
                                    put("hatchLines", it.hatchLines)
                                    put("cutAreaMm2", it.cutAreaMm2)
                                },
                            )
                        }
                    }
                }
                put("bytes", bytes)
                put("format", format.id)
                put(extra.first, extra.second)
            }

        fun summary(head: String): String =
            "$head ${views.size} view(s), $projection projection, scale $scale" +
                (if (sheet != null) ", sheet $sheet" else "") + ", $instances instance(s): " +
                views.joinToString(", ") { "${it.view} ${it.visible} visible/${it.hidden} hidden" } +
                sections.joinToString(
                    "",
                ) { ", section ${it.name}-${it.name} cut area ${it.cutAreaMm2.roundToInt()} mm2" } +
                (if (warnings.isNotEmpty()) "; ${warnings.size} warning(s)" else "") + "."
    }

    class Failed(
        val kind: String,
        val message: String,
        val lines: List<String> = emptyList(),
    ) : DrawingOutcomeResult
}

internal class SectionLine(
    val name: String,
    val direction: String,
    val parent: String,
    val visible: Int,
    val hidden: Int,
    val hatchLines: Int,
    val cutAreaMm2: Double,
)

internal class ViewLine(
    val view: String,
    val direction: String,
    val visible: Int,
    val hidden: Int,
)

private fun invalid(reason: String = "the drawing worker returned an invalid result") =
    DrawingOutcomeResult.Failed("invalid_result", reason)

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

private fun clean(text: String): String = text.filter { !it.isISOControl() }.take(MAX_WARNING_CHARS)

/**
 * Judges the runner's answer, which is hostile input: the runner read a script or a STEP file that can steer what the
 * worker prints. Nothing is passed on as it is; the answer is rebuilt from checked values.
 */
internal fun interpretDrawing(
    response: DrawingRunResponse,
    stepInput: Boolean,
    format: DrawingDocumentFormat = DrawingDocumentFormat.SVG,
): DrawingOutcomeResult {
    val json = response.json ?: return invalid()
    return when (json.str("status")) {
        "error" -> mapError(json, stepInput)
        "success" -> interpretSuccess(json, response.document, format)
        else -> invalid()
    }
}

private fun mapError(
    json: JsonObject,
    stepInput: Boolean,
): DrawingOutcomeResult {
    val kind = json.str("errorKind") ?: return invalid()
    val message = json.str("message")?.let { clean(it) } ?: kind
    val lines =
        (json["lines"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
            ?.take(MAX_SCRIPT_LINES)
            .orEmpty()
    return when (kind) {
        "geometry_unavailable", "native_unavailable", "OcctUnavailable" ->
            DrawingOutcomeResult.Failed(
                "native_unavailable",
                "Requires the native geometry bridge (OCCT), which is not available.",
            )
        "timeout" ->
            DrawingOutcomeResult.Failed("timeout", "the drawing ran longer than the limit and was stopped")
        "limit_exceeded", "file_too_large", "drawing_limit_exceeded" ->
            DrawingOutcomeResult.Failed("limit_exceeded", message)
        "drawing_no_shape", "drawing_empty", "drawing_failed", "invalid_request", "drawing_does_not_fit" ->
            DrawingOutcomeResult.Failed(kind, message)
        "compilation_error" ->
            DrawingOutcomeResult.Failed("script_error", "the script did not compile", lines)
        "script_failed", "runtime_error", "no_model_produced", "validation_failed", "sketch_failed",
        "sketch_solver_unavailable",
        ->
            when {
                stepInput -> invalid()
                // ADR-0188: a failed expectShape { } check; the message already carries the measured and expected values
                kind == "runtime_error" && json.str("code") == "KSTEP-S-020" ->
                    DrawingOutcomeResult.Failed("expectation_failed", message)
                else -> DrawingOutcomeResult.Failed("script_error", message)
            }
        else ->
            if (stepInput && KIND_SHAPE.matches(kind)) {
                DrawingOutcomeResult.Failed("import_error", "the STEP file could not be read ($kind): $message")
            } else {
                invalid()
            }
    }
}

private fun interpretSuccess(
    json: JsonObject,
    document: ByteArray?,
    format: DrawingDocumentFormat,
): DrawingOutcomeResult {
    val projection = json.str("projection")?.takeIf { it in DRAWING_PROJECTION_IDS } ?: return invalid()
    val isoMethod = json.int("isoMethod") ?: return invalid()
    if (isoMethod != (if (projection == "first_angle") 1 else 3)) return invalid()
    val instances = json.int("instances")?.takeIf { it >= 1 } ?: return invalid()
    val viewsJson = json["views"] as? JsonArray ?: return invalid()
    if (viewsJson.isEmpty() || viewsJson.size > MAX_RESULT_VIEWS) return invalid()
    val views =
        viewsJson.map { element ->
            val o = element as? JsonObject ?: return invalid()
            val view = o.str("view")?.takeIf { it in DRAWING_VIEW_IDS } ?: return invalid()
            val direction = o.str("direction")?.takeIf { DIRECTION_SHAPE.matches(it) } ?: return invalid()
            val visible = o.int("visible")?.takeIf { it >= 0 } ?: return invalid()
            val hidden = o.int("hidden")?.takeIf { it >= 0 } ?: return invalid()
            ViewLine(view, direction, visible, hidden)
        }
    val warnings =
        (json["warnings"] as? JsonArray ?: return invalid()).take(MAX_DRAWING_WARNINGS).map {
            clean((it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull ?: return invalid())
        }
    val sectionsJson = json["sections"]
    val sections =
        if (sectionsJson == null) {
            emptyList()
        } else {
            val array = sectionsJson as? JsonArray ?: return invalid()
            if (array.size > MAX_RESULT_SECTIONS) return invalid()
            val decoded =
                array.map { element ->
                    val o = element as? JsonObject ?: return invalid()
                    val name = o.str("name")?.takeIf { it.length == 1 && it[0] in 'A'..'Z' } ?: return invalid()
                    val direction = o.str("direction")?.takeIf { DIRECTION_SHAPE.matches(it) } ?: return invalid()
                    val parent = o.str("parent")?.takeIf { it in DRAWING_VIEW_IDS } ?: return invalid()
                    val visible = o.int("visible")?.takeIf { it >= 0 } ?: return invalid()
                    val hidden = o.int("hidden")?.takeIf { it >= 0 } ?: return invalid()
                    val hatch = o.int("hatchLines")?.takeIf { it >= 0 } ?: return invalid()
                    val area =
                        (o["cutAreaMm2"] as? JsonPrimitive)
                            ?.takeIf { !it.isString }
                            ?.content
                            ?.toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it >= 0.0 } ?: return invalid()
                    SectionLine(name, direction, parent, visible, hidden, hatch, area)
                }
            if (decoded.map { it.name }.toSet().size != decoded.size) return invalid()
            decoded
        }
    if (document == null || !validDocument(document, format)) return invalid()
    // The echoed scale and sheet are only used when they are in the allowed sets; anything else is dropped.
    val scale = json.str("scale")?.takeIf { it in DRAWING_SCALE_IDS && it != "auto" } ?: "1:1"
    val sheet =
        json.str("sheet")?.takeIf { label ->
            val parts = label.split(' ')
            parts.size == 2 && parts[0] in DRAWING_SHEET_IDS && parts[1] in DRAWING_ORIENTATION_IDS
        }
    return DrawingOutcomeResult.Ok(
        projection,
        isoMethod,
        instances,
        views,
        warnings,
        document,
        format,
        scale,
        sheet,
        sections,
    )
}

/**
 * The format check of a document that came from another process. SVG: plain ASCII starting with `<?xml` or `<svg`.
 * DXF: 7-bit ASCII without NUL, opens with `0\nSECTION\n2\nHEADER\n`, ends with `0\nEOF\n` (ADR-0173).
 * PDF: header `%PDF-1.4\n` and trailer `%%EOF\n`, no NUL byte in the first kilobyte (the binary marker comment is fine).
 * PNG: signature, IHDR first, IEND last, sane dimensions read from the header (never decoded; ADR-0181).
 */
private fun validDocument(
    bytes: ByteArray,
    format: DrawingDocumentFormat,
): Boolean =
    when (format) {
        DrawingDocumentFormat.SVG -> {
            if (bytes.isEmpty() || bytes.size > MAX_SVG_BYTES || bytes.any { it < 0 }) {
                false
            } else {
                val head = String(bytes, 0, minOf(bytes.size, 5), Charsets.US_ASCII)
                head.startsWith("<?xml") || head.startsWith("<svg")
            }
        }
        DrawingDocumentFormat.PDF -> {
            val header = "%PDF-1.4\n".toByteArray(Charsets.US_ASCII)
            val tail = "%%EOF\n".toByteArray(Charsets.US_ASCII)
            bytes.size in (header.size + tail.size)..MAX_PDF_BYTES &&
                bytes.copyOfRange(0, header.size).contentEquals(header) &&
                bytes.copyOfRange(bytes.size - tail.size, bytes.size).contentEquals(tail) &&
                (0 until minOf(bytes.size, 1024)).none { bytes[it].toInt() == 0 }
        }
        DrawingDocumentFormat.DXF -> {
            val head = "0\nSECTION\n2\nHEADER\n"
            val tail = "0\nEOF\n"
            if (bytes.size !in (head.length + tail.length)..MAX_DXF_BYTES || bytes.any { it < 1 }) {
                false
            } else {
                val text = String(bytes, Charsets.US_ASCII)
                text.startsWith(head) && text.endsWith(tail)
            }
        }
        DrawingDocumentFormat.PNG -> validPng(bytes)
    }

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private val PNG_IEND = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())

private fun validPng(bytes: ByteArray): Boolean {
    if (bytes.size !in (8 + 25 + 12)..MAX_PNG_BYTES) return false
    if (!bytes.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) return false
    if (!bytes.copyOfRange(bytes.size - 12, bytes.size).contentEquals(PNG_IEND)) return false
    if (String(bytes, 12, 4, Charsets.US_ASCII) != "IHDR") return false

    fun u32(at: Int): Long =
        ((bytes[at].toLong() and 0xFF) shl 24) or ((bytes[at + 1].toLong() and 0xFF) shl 16) or
            ((bytes[at + 2].toLong() and 0xFF) shl 8) or (bytes[at + 3].toLong() and 0xFF)
    if (u32(8) != 13L) return false
    val w = u32(16)
    val h = u32(20)
    return w in 1..MAX_PNG_DIMENSION && h in 1..MAX_PNG_DIMENSION && w * h <= MAX_PNG_PIXELS
}
