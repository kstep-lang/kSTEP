package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ViewCenterItem
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The automatic centre lines of one placed view (ADR-0180), in sheet millimetres (x1, y1, x2, y2; y points down).
 * [segments] are drawn long-dash-dot, [solidSegments] solid (the short arms of a small centre mark).
 */
class PlacedCenterLines(
    val segments: List<DoubleArray>,
    val solidSegments: List<DoubleArray> = emptyList(),
) {
    val isEmpty: Boolean get() = segments.isEmpty() && solidSegments.isEmpty()
}

/** The centre-line items of the main views and of the section views (by section name), in view millimetres. */
class CenterlineInput(
    val views: Map<DrawingView, List<ViewCenterItem>>,
    val sections: Map<String, List<ViewCenterItem>> = emptyMap(),
)

/**
 * Turns [ViewCenterItem]s into sheet geometry (ADR-0180). The overshoot beyond the feature is a fixed paper length,
 * independent of the drawing scale. Our own values guided by ISO 128-20 as far as known without the standard text.
 */
object CenterLines {
    /** Paper millimetres a centre line or the arms of a centre mark stick out past the feature. */
    const val OVERSHOOT: Double = 3.0
    const val LINE_W: Double = CuttingPlaneMarks.CHAIN_W
    const val DASH_SVG: String = CuttingPlaneMarks.CHAIN_DASH_SVG
    const val MIN_LINE_LEN_MM: Double = 1.0
    const val MIN_RADIUS_MM: Double = 0.5

    /**
     * A radial axis (spoke, see [ViewCenterItem.Line.spokeRunMm]) whose longest material run is shorter than this on
     * paper is dropped. 6.0 equals the dash length of [DASH_SVG]: a shorter run cannot show the chain pattern, and the
     * line would only cross the empty bore (ADR-0180 D10).
     */
    const val MIN_SPOKE_PAPER_MM: Double = 6.0

    /** An arm no longer than this (paper mm) is shorter than one dash and is drawn solid. */
    const val SOLID_ARM_MM: Double = 6.75

    private const val PARALLEL_SIN = 1e-3
    private const val COLLINEAR_DIST_MM = 0.05

    /**
     * Places [items] of a view at sheet offset ([offsetX], [offsetY]) and scale [f]. Lines that lie on one of the
     * [avoid] lines (cutting-plane marks of the same view, sheet coordinates, `x1 y1 x2 y2`) are dropped when they run
     * along such a piece (overlap > 0.05 mm): the section line has precedence over the centre line.
     */
    fun build(
        items: List<ViewCenterItem>,
        offsetX: Double,
        offsetY: Double,
        f: Double,
        avoid: List<DoubleArray> = emptyList(),
    ): PlacedCenterLines {
        require(f.isFinite() && f > 0) { "invalid scale factor" }
        val dashed = ArrayList<DoubleArray>()
        val solid = ArrayList<DoubleArray>()
        for (item in items) {
            when (item) {
                is ViewCenterItem.Line -> {
                    item.spokeRunMm?.let { if (f * it < MIN_SPOKE_PAPER_MM) continue }
                    var x1 = offsetX + f * item.x1
                    var y1 = offsetY - f * item.y1
                    var x2 = offsetX + f * item.x2
                    var y2 = offsetY - f * item.y2
                    val len = hypot(x2 - x1, y2 - y1)
                    if (!len.isFinite() || len < MIN_LINE_LEN_MM) continue
                    val ux = (x2 - x1) / len
                    val uy = (y2 - y1) / len
                    x1 -= ux * OVERSHOOT
                    y1 -= uy * OVERSHOOT
                    x2 += ux * OVERSHOOT
                    y2 += uy * OVERSHOOT
                    if (avoid.any { collinear(x1, y1, x2, y2, it) }) continue
                    dashed += doubleArrayOf(x1, y1, x2, y2)
                }
                is ViewCenterItem.Cross -> {
                    val cx = offsetX + f * item.cx
                    val cy = offsetY - f * item.cy
                    val r = f * item.rMm
                    if (!(cx.isFinite() && cy.isFinite() && r.isFinite()) || r < MIN_RADIUS_MM) continue
                    val arm = r + OVERSHOOT
                    val target = if (arm <= SOLID_ARM_MM) solid else dashed
                    target += doubleArrayOf(cx, cy, cx + arm, cy)
                    target += doubleArrayOf(cx, cy, cx - arm, cy)
                    target += doubleArrayOf(cx, cy, cx, cy + arm)
                    target += doubleArrayOf(cx, cy, cx, cy - arm)
                }
            }
        }
        return PlacedCenterLines(dashed, solid)
    }

    private fun collinear(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        other: DoubleArray,
    ): Boolean {
        val ax = x2 - x1
        val ay = y2 - y1
        val bx = other[2] - other[0]
        val by = other[3] - other[1]
        val la = hypot(ax, ay)
        val lb = hypot(bx, by)
        if (la < 1e-9 || lb < 1e-9) return false
        if (abs(ax * by - ay * bx) / (la * lb) > PARALLEL_SIN) return false
        // normal distance of the start point to the infinite line through `other`
        val dist = abs((x1 - other[0]) * by - (y1 - other[1]) * bx) / lb
        if (dist > COLLINEAR_DIST_MM) return false
        // overlap along the direction of `other`: collinear lines that only share a gap do not hide each other
        val ux = bx / lb
        val uy = by / lb
        val a1 = (x1 - other[0]) * ux + (y1 - other[1]) * uy
        val a2 = (x2 - other[0]) * ux + (y2 - other[1]) * uy
        val overlap = minOf(maxOf(a1, a2), lb) - maxOf(minOf(a1, a2), 0.0)
        return overlap > COLLINEAR_DIST_MM
    }

    /** All straight pieces of the cutting-plane marks, the lines a centre line must not double. */
    fun cuttingLines(planes: List<PlacedCuttingPlane>): List<DoubleArray> =
        planes.flatMap { listOfNotNull(it.chain) + it.thickEnds }
}
