package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `drawing` tool needs from the outside: producing the orthographic views of a script or a STEP file in a
 * supervised subprocess (ADR-0168). `kstep-mcp` has no dependency on the script host or the geometry kernel (ADR-0024);
 * `kstep-cli` supplies the implementation and `kstep mcp --allow-drawing` hands it to [buildServer]. Without a runner the
 * tool does not exist.
 */
fun interface DrawingRunner {
    suspend fun draw(request: DrawingRunRequest): DrawingRunResponse
}

/** One drawing. [sourcePath] was checked by the tool: a real path inside the working folder, no links. */
data class DrawingRunRequest(
    val sourcePath: Path,
    /** `.step`/`.stp`/`.stpZ` (any case): read by the STEP drawing worker; otherwise a `.kstep.kts` script (export worker). */
    val stepInput: Boolean,
    /** Validated view ids (`front`, `top`, `side`, `isometric`; 1 to 4, distinct), or `null` for the script's block. */
    val views: List<String>?,
    /** `first_angle` or `third_angle`, or `null` for the script's block. */
    val projection: String?,
    /** Adds the isometric view; only set when [views] is `null` (otherwise the tool already put it into [views]). */
    val addIsometric: Boolean,
    /** Decided by the extension of `out` (`.pdf` is PDF, `.dxf` is DXF, `.png` is PNG, otherwise SVG, ADR-0169, ADR-0173, ADR-0181). */
    val format: DrawingDocumentFormat = DrawingDocumentFormat.SVG,
    /** `A4`..`A0` (validated by the tool), or `null` for the script's block, then no sheet (ADR-0170). */
    val sheet: String? = null,
    /** `landscape` or `portrait`; only set together with [sheet]. */
    val orientation: String? = null,
    /** `auto` or a standard ratio such as `1:2`, or `null` for the script's block, then 1:1 (auto with a sheet). */
    val scale: String? = null,
    /** Title block fields (ADR-0171), validated by the tool; drawn only with a sheet. `null` = the script's block. */
    val titleBlock: DrawingTitleBlock? = null,
    /** `overall` (ADR-0172), validated by the tool, or `null` for the script's block, then none. */
    val dimensions: String? = null,
    /** Up to four full sections (ADR-0176, ADR-0178), validated by the tool; empty for the script's block, then none. */
    val sections: List<DrawingSectionArg> = emptyList(),
    /** Automatic centre lines (ADR-0180); `false` = the script's block, then none. */
    val centerlines: Boolean = false,
    /** PNG pixel width, 800..8000 (ADR-0181); only with [format] PNG, `null` = 3600. */
    val pngWidth: Int? = null,
    /** A parts list on the sheet (ADR-0215); `false` = the script's block decides. Scripts only. */
    val partsList: Boolean = false,
)

/** The `section` argument of the `drawing` tool: [name] one capital letter, [plane] an id of `DRAWING_SECTION_PLANE_IDS`. */
data class DrawingSectionArg(
    val name: String,
    val plane: String,
    val offset: Double,
)

/**
 * The settable title block fields (ADR-0171). `kstep-mcp` has no geometry dependency (ADR-0024), so this repeats the
 * small model of `TitleBlock`; every present value is 1..120 characters without control characters.
 */
data class DrawingTitleBlock(
    val title: String? = null,
    val drawingNumber: String? = null,
    val owner: String? = null,
    val creator: String? = null,
    val approver: String? = null,
    val date: String? = null,
    val revision: String? = null,
    val documentType: String? = null,
) {
    /** The present fields by id. */
    fun toMap(): Map<String, String> =
        listOfNotNull(
            title?.let { "title" to it },
            drawingNumber?.let { "drawingNumber" to it },
            owner?.let { "owner" to it },
            creator?.let { "creator" to it },
            approver?.let { "approver" to it },
            date?.let { "date" to it },
            revision?.let { "revision" to it },
            documentType?.let { "documentType" to it },
        ).toMap()
}

/** The format of the drawing document. This module has no dependency on the render module (ADR-0024). */
enum class DrawingDocumentFormat(
    val id: String,
) {
    SVG("svg"),
    PDF("pdf"),
    DXF("dxf"),
    PNG("png"),
}

/**
 * The runner's normalised, still hostile answer: [json] is `{"status":"success","projection","isoMethod","instances",
 * "views":[...],"warnings":[...]}` or `{"status":"error","errorKind","message"}` (optionally `"lines"`); [document] (SVG, PDF or
 * DXF bytes, as requested) is set on success only. `null` for both means there was no readable result.
 */
class DrawingRunResponse(
    val json: JsonObject?,
    val document: ByteArray?,
)

/** Lets at most one drawing worker run at a time: each may use a large heap, so parallel drawings are not allowed. */
internal class SerializingDrawingRunner(
    private val delegate: DrawingRunner,
) : DrawingRunner {
    private val lock = Mutex()

    override suspend fun draw(request: DrawingRunRequest): DrawingRunResponse = lock.withLock { delegate.draw(request) }
}
