package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.SectionTrace

/**
 * The cutting-plane mark of a section in its parent view (ADR-0176): a thin long-dash-dot line across the view, thick
 * pieces at both ends, an arrow at each end pointing in the viewing direction and the section letter beside each arrow.
 * All sizes are sheet millimetres. Our own values guided by ISO 128-40/-44 as far as known without the standard text.
 */
class PlacedCuttingPlane(
    val name: String,
    /** The thin long-dash-dot middle part (x1, y1, x2, y2), or `null` when the ends meet. */
    val chain: DoubleArray?,
    /** The two thick end pieces, each (x1, y1, x2, y2). */
    val thickEnds: List<DoubleArray>,
    /** Two filled triangles of 6 doubles each; the first vertex is the tip. */
    val arrows: List<DoubleArray>,
    val letters: List<DimensionTextItem>,
)

object CuttingPlaneMarks {
    const val OVERSHOOT: Double = 3.0
    const val THICK_LEN: Double = 5.0
    const val THICK_W: Double = 0.7
    const val CHAIN_W: Double = 0.25

    /** Long-dash-dot pattern in sheet mm: dash, gap, dot, gap. */
    const val CHAIN_DASH_SVG: String = "6 0.75 0.125 0.75"
    const val ARROW_LEN: Double = 4.0
    const val ARROW_HALF_W: Double = 1.0
    const val LETTER_H: Double = 5.0
    private const val LETTER_GAP = 1.5

    /** Free space kept between a section letter and a dimension element (equals [OverallDimensions.TEXT_CLEAR]). */
    const val CLEARANCE: Double = OverallDimensions.TEXT_CLEAR

    /**
     * Boxes (minX, minY, maxX, maxY, sheet mm) of everything the [dims] draw: extension lines, dimension lines, arrowheads
     * and value texts. Section letters keep clear of them (ADR-0190 D2). Non-finite values are skipped.
     */
    internal fun dimensionObstacles(dims: List<PlacedDimension>): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()

        fun add(
            minX: Double,
            minY: Double,
            maxX: Double,
            maxY: Double,
        ) {
            if (minX.isFinite() && minY.isFinite() && maxX.isFinite() && maxY.isFinite()) {
                out += doubleArrayOf(minX, minY, maxX, maxY)
            }
        }

        fun segment(l: DoubleArray) {
            val h = OverallDimensions.LINE_W / 2
            add(minOf(l[0], l[2]) - h, minOf(l[1], l[3]) - h, maxOf(l[0], l[2]) + h, maxOf(l[1], l[3]) + h)
        }
        for (d in dims) {
            d.extensionLines.forEach(::segment)
            segment(d.dimensionLine)
            for (a in d.arrows) {
                add(
                    minOf(a[0], a[2], a[4]),
                    minOf(a[1], a[3], a[5]),
                    maxOf(a[0], a[2], a[4]),
                    maxOf(a[1], a[3], a[5]),
                )
            }
            val t = d.text
            val tw = TitleBlockText.widthMm(t.text, t.fontSizeMm)
            if (t.rotationDeg == 0.0) {
                add(t.x, t.y - t.fontSizeMm, t.x + tw, t.y)
            } else {
                add(t.x - t.fontSizeMm, t.y - tw, t.x, t.y)
            }
        }
        return out
    }

    /** Space the mark needs beyond the scaled bounding box of [parent] at scale [f]; measures the geometry [build] makes. */
    fun extras(
        parent: ProjectedView,
        trace: SectionTrace,
        f: Double,
    ): DimensionExtras {
        val bx1 = f * parent.minX
        val bx2 = f * parent.maxX
        val byTop = -f * parent.maxY
        val byBot = -f * parent.minY
        val m = geometry("A", trace, f, 0.0, 0.0, bx1, bx2, byTop, byBot)
        var minX = bx1
        var maxX = bx2
        var minY = byTop
        var maxY = byBot

        fun pt(
            x: Double,
            y: Double,
        ) {
            minX = minOf(minX, x)
            maxX = maxOf(maxX, x)
            minY = minOf(minY, y)
            maxY = maxOf(maxY, y)
        }
        for (l in m.thickEnds + listOfNotNull(m.chain)) {
            pt(l[0], l[1])
            pt(l[2], l[3])
        }
        for (a in m.arrows) {
            var i = 0
            while (i < a.size) {
                pt(a[i], a[i + 1])
                i += 2
            }
        }
        for (t in m.letters) {
            val tw = TitleBlockText.widthMm(t.text, t.fontSizeMm)
            pt(t.x, t.y)
            pt(t.x + tw, t.y - t.fontSizeMm)
        }
        return DimensionExtras(left = bx1 - minX, right = maxX - bx2, bottom = maxY - byBot, top = byTop - minY)
    }

    /** The mark on the placed [parent] view. */
    fun build(
        parent: PlacedView,
        trace: SectionTrace,
        name: String,
        obstacles: List<DoubleArray> = emptyList(),
        warnings: MutableList<String>? = null,
    ): PlacedCuttingPlane {
        val p = parent.projected
        val f = parent.scale
        return geometry(
            name,
            trace,
            f,
            parent.offsetX,
            parent.offsetY,
            parent.offsetX + f * p.minX,
            parent.offsetX + f * p.maxX,
            parent.offsetY - f * p.maxY,
            parent.offsetY - f * p.minY,
            obstacles,
            warnings,
        )
    }

    /** Sheet coordinates (y down) of the mark for a parent view whose sheet bounding box is given. */
    private fun geometry(
        name: String,
        trace: SectionTrace,
        f: Double,
        offsetX: Double,
        offsetY: Double,
        bx1: Double,
        bx2: Double,
        byTop: Double,
        byBot: Double,
        obstacles: List<DoubleArray> = emptyList(),
        warnings: MutableList<String>? = null,
    ): PlacedCuttingPlane {
        require(f.isFinite() && f > 0) { "invalid scale factor" }
        val s = trace.arrowSign.toDouble()
        // (ax, ay): the end points of the line; (ux, uy): outward unit vectors at the two ends; (dx, dy): arrow direction.
        val p1x: Double
        val p1y: Double
        val p2x: Double
        val p2y: Double
        val u1x: Double
        val u1y: Double
        val dx: Double
        val dy: Double
        if (trace.vertical) {
            val x = offsetX + f * trace.coordinate
            p1x = x
            p1y = byTop - OVERSHOOT
            p2x = x
            p2y = byBot + OVERSHOOT
            u1x = 0.0
            u1y = -1.0
            dx = s
            dy = 0.0
        } else {
            val y = offsetY - f * trace.coordinate
            p1x = bx1 - OVERSHOOT
            p1y = y
            p2x = bx2 + OVERSHOOT
            p2y = y
            u1x = -1.0
            u1y = 0.0
            // view y points up, the sheet y down
            dx = 0.0
            dy = -s
        }
        val len = Math.hypot(p2x - p1x, p2y - p1y)
        val thick = minOf(THICK_LEN, len / 2)
        val ux = -u1x // unit vector from end 1 to end 2
        val uy = -u1y
        val thickEnds =
            listOf(
                doubleArrayOf(p1x, p1y, p1x + ux * thick, p1y + uy * thick),
                doubleArrayOf(p2x, p2y, p2x - ux * thick, p2y - uy * thick),
            )
        val chain =
            if (len - 2 * thick > 1e-9) {
                doubleArrayOf(p1x + ux * thick, p1y + uy * thick, p2x - ux * thick, p2y - uy * thick)
            } else {
                null
            }

        fun arrow(
            ex: Double,
            ey: Double,
        ): DoubleArray {
            // tip beyond the line end in the viewing direction; base across the line end
            val tipX = ex + dx * ARROW_LEN
            val tipY = ey + dy * ARROW_LEN
            return doubleArrayOf(
                tipX,
                tipY,
                ex + ux * ARROW_HALF_W,
                ey + uy * ARROW_HALF_W,
                ex - ux * ARROW_HALF_W,
                ey - uy * ARROW_HALF_W,
            )
        }

        val letterW = TitleBlockText.widthMm(name, LETTER_H)
        var overlapWarned = false

        fun hits(
            x: Double,
            y: Double,
        ): Boolean =
            obstacles.any {
                x - CLEARANCE < it[2] &&
                    it[0] < x + letterW + CLEARANCE &&
                    y - LETTER_H - CLEARANCE < it[3] &&
                    it[1] < y + CLEARANCE
            }

        fun letterAt(
            ex: Double,
            ey: Double,
            outX: Double,
            outY: Double,
        ): DimensionTextItem {
            val w = letterW
            val vertical = outY != 0.0
            // K1: beside the line end, outward
            val x1: Double
            val y1: Double
            if (vertical) {
                x1 = ex - w / 2
                y1 = if (outY < 0) ey - LETTER_GAP else ey + LETTER_GAP + LETTER_H
            } else {
                x1 = if (outX < 0) ex - LETTER_GAP - w else ex + LETTER_GAP
                y1 = ey + LETTER_H / 2
            }
            if (obstacles.isEmpty() || !hits(x1, y1)) return DimensionTextItem(x1, y1, LETTER_H, name, 0.0)
            // K2: beside the arrow tip, in the viewing direction
            val x2: Double
            val y2: Double
            if (vertical) {
                val tipX = ex + dx * ARROW_LEN
                x2 = if (dx > 0) tipX + LETTER_GAP else tipX - LETTER_GAP - w
                y2 = ey + LETTER_H / 2
            } else {
                val tipY = ey + dy * ARROW_LEN
                x2 = ex - w / 2
                y2 = if (dy < 0) tipY - LETTER_GAP else tipY + LETTER_GAP + LETTER_H
            }
            if (!hits(x2, y2)) return DimensionTextItem(x2, y2, LETTER_H, name, 0.0)
            // K3: outside everything that crosses the letter's strip
            var x3 = x1
            var y3 = y1
            if (vertical) {
                val strip = obstacles.filter { x1 - CLEARANCE < it[2] && it[0] < x1 + w + CLEARANCE }
                if (strip.isNotEmpty()) {
                    y3 =
                        if (outY < 0) {
                            minOf(y1, strip.minOf { it[1] } - LETTER_GAP)
                        } else {
                            maxOf(y1, strip.maxOf { it[3] } + LETTER_GAP + LETTER_H)
                        }
                }
            } else {
                val strip = obstacles.filter { y1 - LETTER_H - CLEARANCE < it[3] && it[1] < y1 + CLEARANCE }
                if (strip.isNotEmpty()) {
                    x3 =
                        if (outX < 0) {
                            minOf(x1, strip.minOf { it[0] } - LETTER_GAP - w)
                        } else {
                            maxOf(x1, strip.maxOf { it[2] } + LETTER_GAP)
                        }
                }
            }
            if (hits(x3, y3) && !overlapWarned) {
                overlapWarned = true
                warnings?.add("section $name: letter overlaps a dimension")
            }
            return DimensionTextItem(x3, y3, LETTER_H, name, 0.0)
        }
        return PlacedCuttingPlane(
            name,
            chain,
            thickEnds,
            listOf(arrow(p1x, p1y), arrow(p2x, p2y)),
            listOf(letterAt(p1x, p1y, u1x, u1y), letterAt(p2x, p2y, -u1x, -u1y)),
        )
    }
}
