package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingScale
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.TitleBlock
import java.util.Locale

/** The drawing does not fit the requested sheet at the requested (or any standard) scale (ADR-0170 D6). */
class DrawingDoesNotFitException(
    message: String,
) : IllegalArgumentException(message)

/**
 * A view placed on the sheet. A view point `(x, y)` (x right, y up) lands at sheet position
 * `(offsetX + scale * x, offsetY - scale * y)` in sheet coordinates with y pointing DOWN (the SVG convention).
 */
class PlacedView(
    val view: DrawingView,
    val projected: ProjectedView,
    val offsetX: Double,
    val offsetY: Double,
    /** Sheet millimetres per view millimetre (1.0 at 1:1); coordinates are `offset +- scale * x`. */
    val scale: Double = 1.0,
)

/**
 * The arranged views and the sheet extent in mm. [sheet] and [frame] are set when a sheet format was requested;
 * [scale] is the scale the views were laid out at (ADR-0170).
 */
class LaidOutDrawing(
    val views: List<PlacedView>,
    val widthMm: Double,
    val heightMm: Double,
    val sheet: DrawingSheet? = null,
    val frame: FrameRect? = null,
    val scale: DrawingScale = DrawingScale.ONE,
    /** The title block (ADR-0171), only with a sheet and a requested block. */
    val titleBlock: TitleBlockLayout? = null,
    /** Layout warnings, e.g. a title block that was ignored because no sheet was set. */
    val warnings: List<String> = emptyList(),
)

/**
 * Arranges projected views on a sheet according to the projection method (ADR-0166 D4/D5):
 *
 * - the top view sits below the front view (first angle) or above it (third angle) with the SAME x origin, so the
 *   projection lines up;
 * - the side view sits right of the front view with the SAME y origin (height line-up);
 * - the isometric view takes the free quadrant: below-right for first angle, above-right for third angle.
 */
object DrawingLayout {
    const val MARGIN_MM: Double = 10.0
    const val MIN_GAP_MM: Double = 10.0
    const val GAP_FACTOR: Double = 0.15
    const val MAX_EXTENT_MM: Double = 1e7
    private const val FIT_EPS: Double = 1e-9

    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
    ): LaidOutDrawing = arrange(views, method, null, null)

    /**
     * Arranges the views, optionally on a [sheet] and at a [scale] (ADR-0170). Without a sheet and with no scale or
     * 1:1 the output is byte-identical to the pre-7d layout. A fixed scale without a sheet only scales the content.
     * With a sheet the content is centred in the frame interior; a drawing that does not fit throws
     * [DrawingDoesNotFitException] and is never clipped or silently rescaled.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
    ): LaidOutDrawing = arrange(views, method, sheet, scale, null)

    /**
     * As the 4-argument overload, plus an optional [titleBlock] (ADR-0171). With a sheet the block takes a full-width
     * band of [TitleBlockGeometry.H] mm at the bottom of the frame; the views are laid out above it. Without a sheet
     * the block is ignored with a warning and the layout is the same as without a block.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
        titleBlock: TitleBlock?,
    ): LaidOutDrawing {
        require(views.isNotEmpty()) { "drawing has no views" }
        for ((view, projected) in views) {
            require(!projected.isEmpty) { "view ${view.id} has no lines" }
            val w = projected.maxX - projected.minX
            val h = projected.maxY - projected.minY
            require(w.isFinite() && h.isFinite() && w <= MAX_EXTENT_MM && h <= MAX_EXTENT_MM) {
                "view ${view.id} extent exceeds ${MAX_EXTENT_MM.toLong()} mm"
            }
        }
        val order = views.keys.toList()
        if (sheet == null) {
            val chosen = (scale as? ScaleChoice.Fixed)?.scale ?: DrawingScale.ONE
            val p = place(views, method, chosen.factor, MARGIN_MM)
            val width = p.right + MARGIN_MM
            val height = p.bottom + MARGIN_MM
            require(width.isFinite() && height.isFinite() && width <= MAX_EXTENT_MM && height <= MAX_EXTENT_MM) {
                "sheet extent exceeds ${MAX_EXTENT_MM.toLong()} mm"
            }
            return LaidOutDrawing(
                p.views.sortedBy { order.indexOf(it.view) },
                width,
                height,
                scale = chosen,
                warnings = if (titleBlock != null) listOf(TITLE_BLOCK_NEEDS_SHEET) else emptyList(),
            )
        }
        val frame = SheetFrame.areaOf(sheet)
        val reserve = if (titleBlock != null) TitleBlockGeometry.H else 0.0
        if (titleBlock != null) {
            require(frame.w >= TitleBlockGeometry.W && frame.h > TitleBlockGeometry.H) {
                "sheet ${sheet.label} is too small for the title block"
            }
        }
        val usableW = frame.w - 2 * SheetFrame.INNER_CLEARANCE_MM
        val usableH = frame.h - reserve - 2 * SheetFrame.INNER_CLEARANCE_MM
        val reserved = if (titleBlock != null) "; title block reserves ${mm(reserve)} mm" else ""

        fun fits(p: Placed) = p.right <= usableW + FIT_EPS && p.bottom <= usableH + FIT_EPS

        fun largestFitting(): DrawingScale? =
            DrawingScale.STANDARD.firstOrNull { fits(place(views, method, it.factor, 0.0)) }

        val chosen: DrawingScale
        val content: Placed
        when (scale) {
            null, ScaleChoice.Auto -> {
                chosen =
                    largestFitting()
                        ?: throw DrawingDoesNotFitException(
                            "drawing does not fit sheet ${sheet.label} even at ${DrawingScale.STANDARD.last()}; " +
                                "usable ${mm(usableW)} x ${mm(usableH)} mm$reserved",
                        )
                content = place(views, method, chosen.factor, 0.0)
            }
            is ScaleChoice.Fixed -> {
                chosen = scale.scale
                content = place(views, method, chosen.factor, 0.0)
                if (!fits(content)) {
                    val alt = largestFitting()
                    throw DrawingDoesNotFitException(
                        "needs ${mm(content.right)} x ${mm(content.bottom)} mm at $chosen, " +
                            "usable ${mm(usableW)} x ${mm(usableH)} mm on ${sheet.label}$reserved; " +
                            (if (alt != null) "$alt would fit" else "no standard scale would fit"),
                    )
                }
            }
        }
        val dx = frame.x + (frame.w - content.right) / 2
        val dy = frame.y + (frame.h - reserve - content.bottom) / 2
        val shifted =
            content.views.map {
                PlacedView(
                    it.view,
                    it.projected,
                    it.offsetX + dx,
                    it.offsetY + dy,
                    it.scale,
                )
            }
        return LaidOutDrawing(
            shifted.sortedBy { order.indexOf(it.view) },
            sheet.widthMm,
            sheet.heightMm,
            sheet,
            frame,
            chosen,
            titleBlock?.let { TitleBlockGeometry.build(it, frame, chosen, method) },
        )
    }

    private const val TITLE_BLOCK_NEEDS_SHEET = "title block needs a sheet; ignored"

    private fun mm(v: Double): String = String.format(Locale.ROOT, "%.1f", v)

    private class Placed(
        val views: List<PlacedView>,
        val right: Double,
        val bottom: Double,
    )

    /** Places the views at [f] sheet-mm per view-mm; [margin] is added left and top (the caller adds it right/bottom). */
    private fun place(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        f: Double,
        margin: Double,
    ): Placed {
        require(f.isFinite() && f > 0) { "invalid scale factor" }
        val largest = f * views.values.maxOf { maxOf(it.maxX - it.minX, it.maxY - it.minY) }
        val gap = maxOf(MIN_GAP_MM, GAP_FACTOR * largest)
        require(gap.isFinite()) { "sheet extent exceeds ${MAX_EXTENT_MM.toLong()} mm" }

        val front = views[DrawingView.FRONT]
        val top = views[DrawingView.TOP]
        val side = views[DrawingView.SIDE]
        val iso = views[DrawingView.ISOMETRIC]

        // Columns: 0 = front/top (shared x origin), 1 = side/iso (placed by bounding-box left edge).
        val col0 = listOfNotNull(front, top)
        val col1 = listOfNotNull(side, iso)
        val col0Lo = col0.minOfOrNull { f * it.minX } ?: 0.0
        val col0Hi = col0.maxOfOrNull { f * it.maxX } ?: 0.0
        val col0Width = if (col0.isEmpty()) 0.0 else col0Hi - col0Lo
        val col0Origin = margin - col0Lo
        val col1Left = margin + (if (col0.isEmpty()) 0.0 else col0Width + gap)

        // Rows. Upper row first. Front and side share the y origin (the Z axis); top and iso are aligned to the row top.
        data class Row(
            val shared: List<Pair<DrawingView, ProjectedView?>>,
            val free: List<Pair<DrawingView, ProjectedView?>>,
        )
        val first = method == ProjectionMethod.FIRST_ANGLE
        val upperShared = if (first) listOf(DrawingView.FRONT to front, DrawingView.SIDE to side) else emptyList()
        val upperFree = if (first) emptyList() else listOf(DrawingView.TOP to top, DrawingView.ISOMETRIC to iso)
        val lowerShared = if (first) emptyList() else listOf(DrawingView.FRONT to front, DrawingView.SIDE to side)
        val lowerFree = if (first) listOf(DrawingView.TOP to top, DrawingView.ISOMETRIC to iso) else emptyList()

        val placed = ArrayList<PlacedView>()
        var cursorTop = margin
        var bottom = margin
        var right = margin

        fun xOrigin(
            view: DrawingView,
            pv: ProjectedView,
        ): Double = if (view == DrawingView.FRONT || view == DrawingView.TOP) col0Origin else col1Left - f * pv.minX

        fun layRow(row: Row) {
            val sharedPresent = row.shared.mapNotNull { (v, p) -> p?.let { v to it } }
            val freePresent = row.free.mapNotNull { (v, p) -> p?.let { v to it } }
            if (sharedPresent.isEmpty() && freePresent.isEmpty()) return
            var rowHeight = 0.0
            if (sharedPresent.isNotEmpty()) {
                val lo = sharedPresent.minOf { f * it.second.minY }
                val hi = sharedPresent.maxOf { f * it.second.maxY }
                val originY = cursorTop + hi
                for ((v, p) in sharedPresent) {
                    placed += PlacedView(v, p, xOrigin(v, p), originY, f)
                }
                rowHeight = maxOf(rowHeight, hi - lo)
            }
            for ((v, p) in freePresent) {
                placed += PlacedView(v, p, xOrigin(v, p), cursorTop + f * p.maxY, f)
                rowHeight = maxOf(rowHeight, f * p.maxY - f * p.minY)
            }
            bottom = cursorTop + rowHeight
            cursorTop = bottom + gap
        }
        layRow(Row(upperShared, upperFree))
        layRow(Row(lowerShared, lowerFree))

        for (pv in placed) {
            right = maxOf(right, pv.offsetX + f * pv.projected.maxX)
        }
        return Placed(placed, right, bottom)
    }
}
