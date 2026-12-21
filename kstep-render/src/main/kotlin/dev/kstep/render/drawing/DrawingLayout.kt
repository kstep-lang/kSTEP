package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod

/**
 * A view placed on the sheet. A view point `(x, y)` (x right, y up) lands at sheet position
 * `(offsetX + x, offsetY - y)` in sheet coordinates with y pointing DOWN (the SVG convention).
 */
class PlacedView(
    val view: DrawingView,
    val projected: ProjectedView,
    val offsetX: Double,
    val offsetY: Double,
)

/** The arranged views and the sheet extent in mm (1:1). */
class LaidOutDrawing(
    val views: List<PlacedView>,
    val widthMm: Double,
    val heightMm: Double,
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

    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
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
        val largest = views.values.maxOf { maxOf(it.maxX - it.minX, it.maxY - it.minY) }
        val gap = maxOf(MIN_GAP_MM, GAP_FACTOR * largest)

        val front = views[DrawingView.FRONT]
        val top = views[DrawingView.TOP]
        val side = views[DrawingView.SIDE]
        val iso = views[DrawingView.ISOMETRIC]

        // Columns: 0 = front/top (shared x origin), 1 = side/iso (placed by bounding-box left edge).
        val col0 = listOfNotNull(front, top)
        val col1 = listOfNotNull(side, iso)
        val col0Lo = col0.minOfOrNull { it.minX } ?: 0.0
        val col0Hi = col0.maxOfOrNull { it.maxX } ?: 0.0
        val col0Width = if (col0.isEmpty()) 0.0 else col0Hi - col0Lo
        val col0Origin = MARGIN_MM - col0Lo
        val col1Left = MARGIN_MM + (if (col0.isEmpty()) 0.0 else col0Width + gap)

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
        var cursorTop = MARGIN_MM
        var bottom = MARGIN_MM
        var right = MARGIN_MM

        fun xOrigin(
            view: DrawingView,
            pv: ProjectedView,
        ): Double = if (view == DrawingView.FRONT || view == DrawingView.TOP) col0Origin else col1Left - pv.minX

        fun layRow(row: Row) {
            val sharedPresent = row.shared.mapNotNull { (v, p) -> p?.let { v to it } }
            val freePresent = row.free.mapNotNull { (v, p) -> p?.let { v to it } }
            if (sharedPresent.isEmpty() && freePresent.isEmpty()) return
            var rowHeight = 0.0
            if (sharedPresent.isNotEmpty()) {
                val lo = sharedPresent.minOf { it.second.minY }
                val hi = sharedPresent.maxOf { it.second.maxY }
                val originY = cursorTop + hi
                for ((v, p) in sharedPresent) {
                    placed += PlacedView(v, p, xOrigin(v, p), originY)
                }
                rowHeight = maxOf(rowHeight, hi - lo)
            }
            for ((v, p) in freePresent) {
                placed += PlacedView(v, p, xOrigin(v, p), cursorTop + p.maxY)
                rowHeight = maxOf(rowHeight, p.maxY - p.minY)
            }
            bottom = cursorTop + rowHeight
            cursorTop = bottom + gap
        }
        layRow(Row(upperShared, upperFree))
        layRow(Row(lowerShared, lowerFree))

        for (pv in placed) {
            right = maxOf(right, pv.offsetX + pv.projected.maxX)
        }
        val width = right + MARGIN_MM
        val height = bottom + MARGIN_MM
        require(width.isFinite() && height.isFinite() && width <= MAX_EXTENT_MM && height <= MAX_EXTENT_MM) {
            "sheet extent exceeds ${MAX_EXTENT_MM.toLong()} mm"
        }
        val order = views.keys.toList()
        return LaidOutDrawing(placed.sortedBy { order.indexOf(it.view) }, width, height)
    }
}
