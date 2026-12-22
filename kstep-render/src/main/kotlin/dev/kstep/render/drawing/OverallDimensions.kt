package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.ProjectedView
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** One piece of dimension text; `(x, y)` is the start of the baseline in sheet mm (y down); [rotationDeg] is 0 or -90. */
class DimensionTextItem(
    val x: Double,
    val y: Double,
    val fontSizeMm: Double,
    val text: String,
    val rotationDeg: Double,
)

/** One placed dimension (ADR-0172): extension lines, dimension line, two filled arrowheads and the value text. */
class PlacedDimension(
    val viewId: String,
    val horizontal: Boolean,
    /** The true size in model mm, independent of the sheet scale. */
    val valueMm: Double,
    /** Extension lines as (x1, y1, x2, y2). */
    val extensionLines: List<DoubleArray>,
    /** The dimension line as (x1, y1, x2, y2). */
    val dimensionLine: DoubleArray,
    /** Arrowhead triangles, 6 doubles each (x1, y1, x2, y2, x3, y3); the first vertex is the tip. */
    val arrows: List<DoubleArray>,
    val text: DimensionTextItem,
)

/** Space a view's dimensions need beyond its scaled bounding box, in sheet mm (each >= 0). */
data class DimensionExtras(
    val left: Double,
    val right: Double,
    val bottom: Double,
    val top: Double,
) {
    companion object {
        val NONE = DimensionExtras(0.0, 0.0, 0.0, 0.0)
    }
}

/** Number format of dimension values: two decimals, trailing zeros trimmed, `.` always, no `-0`, no unit (ADR-0172). */
internal object DimensionFormat {
    fun value(v: Double): String {
        require(v.isFinite()) { "non-finite dimension value" }
        val s = BigDecimal(String.format(Locale.ROOT, "%.6f", v)).setScale(2, RoundingMode.HALF_UP)
        var text = s.abs().toPlainString()
        if (text.contains('.')) text = text.trimEnd('0').trimEnd('.')
        if (text.isEmpty()) text = "0"
        return if (s.signum() < 0 && text != "0") "-$text" else text
    }
}

/**
 * The overall dimensions of a placed view (ADR-0172): one horizontal dimension below the view and one vertical
 * dimension right of it. All sizes are sheet millimetres and independent of the view scale; the value is the true
 * model size. [extras] reports the space the dimensions need so the layout can reserve it (one source of truth: it
 * measures the very geometry [build] produces).
 */
object OverallDimensions {
    const val TEXT_H: Double = 3.5
    const val EXT_GAP: Double = 1.0
    const val EXT_OVERSHOOT: Double = 2.0
    const val OFFSET: Double = 10.0
    const val ARROW_LEN: Double = 3.0
    const val ARROW_HALF_W: Double = 0.5
    const val TEXT_CLEAR: Double = 1.0
    const val LINE_W: Double = 0.25

    /** Smallest text-to-line padding used when deciding whether the text fits between the arrows. */
    private const val TEXT_PAD: Double = 2.0

    fun build(
        view: PlacedView,
        warnings: MutableList<String>? = null,
    ): List<PlacedDimension> {
        val p = view.projected
        require(view.scale > 0 && view.scale.isFinite()) { "invalid scale factor" }
        val id = view.view.id
        val out = ArrayList<PlacedDimension>(2)

        val w = p.maxX - p.minX
        val wText = DimensionFormat.value(w)
        if (wText == "0") {
            warnings?.add("view $id: horizontal extent is zero; dimension omitted")
        } else {
            out += horizontal(id, view, w, wText)
        }
        val h = p.maxY - p.minY
        val hText = DimensionFormat.value(h)
        if (hText == "0") {
            warnings?.add("view $id: vertical extent is zero; dimension omitted")
        } else {
            out += vertical(id, view, h, hText)
        }
        return out
    }

    private fun triangle(
        tipX: Double,
        tipY: Double,
        dirX: Double,
        dirY: Double,
    ): DoubleArray {
        // dir is the unit vector from the tip along the arrow body; the base lies ARROW_LEN away.
        val bx = tipX + dirX * ARROW_LEN
        val by = tipY + dirY * ARROW_LEN
        val nx = -dirY
        val ny = dirX
        return doubleArrayOf(
            tipX,
            tipY,
            bx + nx * ARROW_HALF_W,
            by + ny * ARROW_HALF_W,
            bx - nx * ARROW_HALF_W,
            by - ny * ARROW_HALF_W,
        )
    }

    private fun horizontal(
        id: String,
        view: PlacedView,
        value: Double,
        text: String,
    ): PlacedDimension {
        val p = view.projected
        val f = view.scale
        val x1 = view.offsetX + f * p.minX
        val x2 = view.offsetX + f * p.maxX
        val bottom = view.offsetY - f * p.minY
        val lineY = bottom + OFFSET
        val len = x2 - x1
        val ext =
            listOf(
                doubleArrayOf(x1, bottom + EXT_GAP, x1, lineY + EXT_OVERSHOOT),
                doubleArrayOf(x2, bottom + EXT_GAP, x2, lineY + EXT_OVERSHOOT),
            )
        val tw = TitleBlockText.widthMm(text, TEXT_H)
        val arrowsOutside = len < 2 * ARROW_LEN + 1
        val arrows: List<DoubleArray>
        val line: DoubleArray
        if (arrowsOutside) {
            arrows = listOf(triangle(x1, lineY, -1.0, 0.0), triangle(x2, lineY, 1.0, 0.0))
            line = doubleArrayOf(x1 - ARROW_LEN - 1, lineY, x2 + ARROW_LEN + 1, lineY)
        } else {
            arrows = listOf(triangle(x1, lineY, 1.0, 0.0), triangle(x2, lineY, -1.0, 0.0))
            line = doubleArrayOf(x1, lineY, x2, lineY)
        }
        val textOutside = tw + TEXT_PAD > len
        val tx =
            if (textOutside) {
                (if (arrowsOutside) x2 + ARROW_LEN + 1 else x2) + 1.0
            } else {
                (x1 + x2) / 2 - tw / 2
            }
        return PlacedDimension(
            id,
            true,
            value,
            ext,
            line,
            arrows,
            DimensionTextItem(tx, lineY - TEXT_CLEAR, TEXT_H, text, 0.0),
        )
    }

    private fun vertical(
        id: String,
        view: PlacedView,
        value: Double,
        text: String,
    ): PlacedDimension {
        val p = view.projected
        val f = view.scale
        val right = view.offsetX + f * p.maxX
        val lineX = right + OFFSET
        val yTop = view.offsetY - f * p.maxY
        val yBot = view.offsetY - f * p.minY
        val len = yBot - yTop
        val ext =
            listOf(
                doubleArrayOf(right + EXT_GAP, yTop, lineX + EXT_OVERSHOOT, yTop),
                doubleArrayOf(right + EXT_GAP, yBot, lineX + EXT_OVERSHOOT, yBot),
            )
        val tw = TitleBlockText.widthMm(text, TEXT_H)
        val arrowsOutside = len < 2 * ARROW_LEN + 1
        val arrows: List<DoubleArray>
        val line: DoubleArray
        if (arrowsOutside) {
            arrows = listOf(triangle(lineX, yTop, 0.0, -1.0), triangle(lineX, yBot, 0.0, 1.0))
            line = doubleArrayOf(lineX, yTop - ARROW_LEN - 1, lineX, yBot + ARROW_LEN + 1)
        } else {
            arrows = listOf(triangle(lineX, yTop, 0.0, 1.0), triangle(lineX, yBot, 0.0, -1.0))
            line = doubleArrayOf(lineX, yTop, lineX, yBot)
        }
        val textOutside = tw + TEXT_PAD > len
        // Rotated -90: the text reads bottom to top; (x, y) is the baseline start (lower end), the glyphs rise left of x.
        val ty =
            if (textOutside) {
                (if (arrowsOutside) yTop - ARROW_LEN - 1 else yTop) - 1.0
            } else {
                (yTop + yBot) / 2 + tw / 2
            }
        return PlacedDimension(
            id,
            false,
            value,
            ext,
            line,
            arrows,
            DimensionTextItem(lineX - TEXT_CLEAR, ty, TEXT_H, text, -90.0),
        )
    }

    /**
     * The space the dimensions of [projected] need beyond its scaled bounding box at scale factor [f]; measured on a
     * placeholder view at the origin from the geometry [build] produces.
     */
    fun extras(
        projected: ProjectedView,
        f: Double,
    ): DimensionExtras {
        val probe = PlacedView(dev.kstep.geometry.drawing.DrawingView.FRONT, projected, 0.0, 0.0, f)
        val dims = build(probe)
        if (dims.isEmpty()) return DimensionExtras.NONE
        val bx1 = f * projected.minX
        val bx2 = f * projected.maxX
        val byTop = -f * projected.maxY
        val byBot = -f * projected.minY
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
        for (d in dims) {
            for (l in d.extensionLines) {
                pt(l[0], l[1])
                pt(l[2], l[3])
            }
            pt(d.dimensionLine[0], d.dimensionLine[1])
            pt(d.dimensionLine[2], d.dimensionLine[3])
            for (a in d.arrows) {
                var i = 0
                while (i < a.size) {
                    pt(a[i], a[i + 1])
                    i += 2
                }
            }
            val t = d.text
            val tw = TitleBlockText.widthMm(t.text, t.fontSizeMm)
            if (t.rotationDeg == 0.0) {
                pt(t.x, t.y)
                pt(t.x + tw, t.y - t.fontSizeMm)
            } else {
                // Baseline runs upward from (x, y); the glyphs extend to the left (negative x) by the font size.
                pt(t.x, t.y)
                pt(t.x - t.fontSizeMm, t.y - tw)
            }
        }
        return DimensionExtras(
            left = bx1 - minX,
            right = maxX - bx2,
            bottom = maxY - byBot,
            top = byTop - minY,
        )
    }
}
