package dev.kstep.render.dxf

import dev.kstep.geometry.drawing.LineKind
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.DimensionTextItem
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.PartsListText
import dev.kstep.render.drawing.PlacedDimension
import java.util.Locale

/**
 * Writes a [LaidOutDrawing] as an ASCII DXF R12 (AC1009) file (ADR-0173): LINE and TEXT entities on the layers
 * VISIBLE, HIDDEN, FRAME, TITLE and DIM, millimetres by convention, LF line ends, no handles, no timestamps, so the
 * output is deterministic. The layout is y-down, DXF is y-up: every y is written as `heightMm - y`.
 */
object DrawingDxfWriter {
    const val LAYER_VISIBLE = "VISIBLE"
    const val LAYER_HIDDEN = "HIDDEN"
    const val LAYER_FRAME = "FRAME"
    const val LAYER_TITLE = "TITLE"
    const val LAYER_DIM = "DIM"
    const val LAYER_HATCH = "HATCH"
    const val LAYER_SECTION = "SECTION"
    const val LAYER_CENTERLINES = "CENTERLINES"

    private const val MAX_TEXT = 255
    private const val DXF_FONT_FACTOR = 1.4

    fun write(
        drawing: LaidOutDrawing,
        maxBytes: Int = RenderLimits.DRAWING_MAX_DXF_BYTES,
    ): ByteArray {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        require(
            drawing.widthMm.isFinite() && drawing.heightMm.isFinite() && drawing.widthMm > 0 && drawing.heightMm > 0,
        ) {
            "invalid drawing size"
        }
        val sb = StringBuilder()

        fun pair(
            code: Int,
            value: String,
        ) {
            sb
                .append(code)
                .append('\n')
                .append(value)
                .append('\n')
            require(sb.length <= maxBytes) { "drawing DXF exceeds the $maxBytes byte limit" }
        }
        val h = drawing.heightMm

        fun fy(y: Double) = h - y

        fun line(
            layer: String,
            x1: Double,
            y1: Double,
            x2: Double,
            y2: Double,
            linetype: String? = null,
        ) {
            pair(0, "LINE")
            pair(8, layer)
            if (linetype != null) pair(6, linetype)
            pair(10, fmt(x1))
            pair(20, fmt(fy(y1)))
            pair(30, "0")
            pair(11, fmt(x2))
            pair(21, fmt(fy(y2)))
            pair(31, "0")
        }

        fun rect(
            layer: String,
            x: Double,
            y: Double,
            w: Double,
            hh: Double,
        ) {
            line(layer, x, y, x + w, y)
            line(layer, x + w, y, x + w, y + hh)
            line(layer, x + w, y + hh, x, y + hh)
            line(layer, x, y + hh, x, y)
        }

        fun text(
            layer: String,
            x: Double,
            y: Double,
            height: Double,
            value: String,
            rotation: Double,
            linetype: String? = null,
            widthFactor: Double? = null,
        ) {
            pair(0, "TEXT")
            pair(8, layer)
            if (linetype != null) pair(6, linetype)
            pair(10, fmt(x))
            pair(20, fmt(fy(y)))
            pair(30, "0")
            pair(40, fmt(height))
            pair(1, dxfText(value))
            if (widthFactor != null) pair(41, fmt(widthFactor))
            if (rotation != 0.0) pair(50, fmt(rotation))
        }

        fun section(name: String) {
            pair(0, "SECTION")
            pair(2, name)
        }

        fun endsec() = pair(0, "ENDSEC")

        section("HEADER")
        pair(9, "\$ACADVER")
        pair(1, "AC1009")
        pair(9, "\$EXTMIN")
        pair(10, "0")
        pair(20, "0")
        pair(30, "0")
        pair(9, "\$EXTMAX")
        pair(10, fmt(drawing.widthMm))
        pair(20, fmt(h))
        pair(30, "0")
        endsec()

        val withSections = drawing.sections.isNotEmpty()
        val withCenter = drawing.centerlines.any { !it.isEmpty }
        section("TABLES")
        pair(0, "TABLE")
        pair(2, "LTYPE")
        pair(70, (2 + (if (withSections) 1 else 0) + (if (withCenter) 1 else 0)).toString())
        pair(0, "LTYPE")
        pair(2, "CONTINUOUS")
        pair(70, "0")
        pair(3, "Solid line")
        pair(72, "65")
        pair(73, "0")
        pair(40, "0")
        pair(0, "LTYPE")
        pair(2, "DASHED")
        pair(70, "0")
        pair(3, "Dashed (hidden)")
        pair(72, "65")
        pair(73, "2")
        pair(40, "3.75")
        pair(49, "3")
        pair(49, "-0.75")
        if (withSections) {
            pair(0, "LTYPE")
            pair(2, "DASHDOT")
            pair(70, "0")
            pair(3, "Long dash dot (cutting plane)")
            pair(72, "65")
            pair(73, "4")
            pair(40, "7.625")
            pair(49, "6")
            pair(49, "-0.75")
            pair(49, "0.125")
            pair(49, "-0.75")
        }
        if (withCenter) {
            pair(0, "LTYPE")
            pair(2, "CENTER")
            pair(70, "0")
            pair(3, "Long dash dot (centre line)")
            pair(72, "65")
            pair(73, "4")
            pair(40, "7.625")
            pair(49, "6")
            pair(49, "-0.75")
            pair(49, "0.125")
            pair(49, "-0.75")
        }
        pair(0, "ENDTAB")
        pair(0, "TABLE")
        pair(2, "LAYER")
        val layers =
            listOf(
                LAYER_VISIBLE to "CONTINUOUS",
                LAYER_HIDDEN to "DASHED",
                LAYER_FRAME to "CONTINUOUS",
                LAYER_TITLE to "CONTINUOUS",
                LAYER_DIM to "CONTINUOUS",
            ) +
                (if (withSections) listOf(LAYER_HATCH to "CONTINUOUS", LAYER_SECTION to "DASHDOT") else emptyList()) +
                (if (withCenter) listOf(LAYER_CENTERLINES to "CENTER") else emptyList())
        pair(70, layers.size.toString())
        for ((name, lt) in layers) {
            pair(0, "LAYER")
            pair(2, name)
            pair(70, "0")
            pair(62, "7")
            pair(6, lt)
        }
        pair(0, "ENDTAB")
        pair(0, "TABLE")
        pair(2, "STYLE")
        pair(70, "1")
        pair(0, "STYLE")
        pair(2, "STANDARD")
        pair(70, "0")
        pair(40, "0")
        pair(41, "1")
        pair(50, "0")
        pair(71, "0")
        pair(42, "3.5")
        pair(3, "txt")
        pair(4, "")
        pair(0, "ENDTAB")
        endsec()

        section("BLOCKS")
        endsec()

        section("ENTITIES")
        drawing.frame?.let { rect(LAYER_FRAME, it.x, it.y, it.w, it.h) }
        drawing.titleBlock?.let { tb ->
            rect(LAYER_TITLE, tb.rect.x, tb.rect.y, tb.rect.w, tb.rect.h)
            for (l in tb.lines) line(LAYER_TITLE, l[0], l[1], l[2], l[3])
            tb.symbol.forEachIndexed { k, pts ->
                var i = 0
                while (i + 3 < pts.size) {
                    line(LAYER_TITLE, pts[i], pts[i + 1], pts[i + 2], pts[i + 3])
                    i += 2
                }
                if (tb.symbolClosed[k] && pts.size >= 6) {
                    line(LAYER_TITLE, pts[pts.size - 2], pts[pts.size - 1], pts[0], pts[1])
                }
            }
            for (t in tb.texts) text(LAYER_TITLE, t.x, t.y, t.fontSizeMm, t.text, 0.0)
        }

        drawing.partsList?.let { list ->
            rect(LAYER_TITLE, list.rect.x, list.rect.y, list.rect.w, list.rect.h)
            for (l in list.lines) line(LAYER_TITLE, l[0], l[1], l[2], l[3])
            for (t in list.texts) {
                text(
                    LAYER_TITLE,
                    t.x,
                    t.y,
                    t.fontSizeMm,
                    t.text,
                    0.0,
                    widthFactor = widthFactor(t.text, t.fontSizeMm, t.maxWidthMm),
                )
            }
        }

        fun polylines(
            projected: dev.kstep.geometry.drawing.ProjectedView,
            offsetX: Double,
            offsetY: Double,
            scale: Double,
        ) {
            for (kind in listOf(LineKind.HIDDEN, LineKind.VISIBLE)) {
                val layer = if (kind == LineKind.HIDDEN) LAYER_HIDDEN else LAYER_VISIBLE
                for (pl in projected.polylines.filter { it.kind == kind && it.xy.size >= 4 }) {
                    var i = 0
                    while (i + 3 < pl.xy.size) {
                        line(
                            layer,
                            offsetX + scale * pl.xy[i],
                            offsetY - scale * pl.xy[i + 1],
                            offsetX + scale * pl.xy[i + 2],
                            offsetY - scale * pl.xy[i + 3],
                        )
                        i += 2
                    }
                }
            }
        }
        for (view in drawing.views) polylines(view.projected, view.offsetX, view.offsetY, view.scale)
        // Sections (ADR-0176). R12 has no HATCH entity: the hatching is written as plain LINEs (non-associative).
        val solid = "CONTINUOUS"
        for (plane in drawing.cuttingPlanes) {
            plane.chain?.let { line(LAYER_SECTION, it[0], it[1], it[2], it[3]) }
            for (e in plane.thickEnds) line(LAYER_SECTION, e[0], e[1], e[2], e[3], solid)
            for (a in plane.arrows) {
                line(LAYER_SECTION, a[0], a[1], a[2], a[3], solid)
                line(LAYER_SECTION, a[2], a[3], a[4], a[5], solid)
                line(LAYER_SECTION, a[4], a[5], a[0], a[1], solid)
            }
            for (t in plane.letters) text(LAYER_SECTION, t.x, t.y, t.fontSizeMm, t.text, 0.0, solid)
        }
        for (sec in drawing.sections) {
            for (h in sec.hatch) line(LAYER_HATCH, h[0], h[1], h[2], h[3])
            polylines(sec.projected, sec.offsetX, sec.offsetY, sec.scale)
            val t: DimensionTextItem = sec.label
            text(LAYER_SECTION, t.x, t.y, t.fontSizeMm, t.text, 0.0, solid)
        }
        for (c in drawing.centerlines) {
            for (l in c.segments) line(LAYER_CENTERLINES, l[0], l[1], l[2], l[3])
            for (l in c.solidSegments) line(LAYER_CENTERLINES, l[0], l[1], l[2], l[3], "CONTINUOUS")
        }
        for (d in drawing.dimensions) dimension(d, ::line) { x, y, hh, v, r -> text(LAYER_DIM, x, y, hh, v, r) }
        endsec()
        pair(0, "EOF")
        return sb.toString().toByteArray(Charsets.US_ASCII)
    }

    /**
     * The horizontal compression of a parts list text (ADR-0215), assuming a substitute font whose text height is the
     * cap height, so that glyphs come out [DXF_FONT_FACTOR] times as wide as in Helvetica. Not measured.
     */
    private fun widthFactor(
        text: String,
        fontSizeMm: Double,
        maxWidthMm: Double,
    ): Double {
        val width = PartsListText.widthMm(dxfText(text), fontSizeMm)
        return if (width <= 0.0) 1.0 else minOf(1.0, maxWidthMm / (DXF_FONT_FACTOR * width))
    }

    private fun dimension(
        d: PlacedDimension,
        line: (String, Double, Double, Double, Double) -> Unit,
        text: (Double, Double, Double, String, Double) -> Unit,
    ) {
        for (l in d.extensionLines + listOf(d.dimensionLine)) line(LAYER_DIM, l[0], l[1], l[2], l[3])
        for (a in d.arrows) {
            line(LAYER_DIM, a[0], a[1], a[2], a[3])
            line(LAYER_DIM, a[2], a[3], a[4], a[5])
            line(LAYER_DIM, a[4], a[5], a[0], a[1])
        }
        val t = d.text
        // On the y-down sheet the text reads bottom to top (-90); in y-up DXF space that is +90.
        text(t.x, t.y, t.fontSizeMm, t.text, if (t.rotationDeg == 0.0) 0.0 else 90.0)
    }

    /** At most six decimals, Locale.ROOT, no exponent, no trailing zeros, never `-0`. */
    internal fun fmt(v: Double): String {
        require(v.isFinite()) { "non-finite coordinate" }
        var s = String.format(Locale.ROOT, "%.6f", v)
        s = s.trimEnd('0').trimEnd('.')
        if (s == "-0" || s.isEmpty()) s = "0"
        return s
    }

    /**
     * A DXF string value: only 0x20..0x7E survive (everything else, including line breaks, becomes `?`), a
     * percent directly followed by a percent is written as `%%%` so AutoCAD does not read a control code, and the
     * result is cut at 255 characters.
     */
    internal fun dxfText(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length && sb.length < MAX_TEXT) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            sb.append(if (cp in 0x20..0x7E) cp.toChar() else '?')
        }
        val escaped = sb.toString().replace("%%", "%%%")
        return if (escaped.length > MAX_TEXT) escaped.substring(0, MAX_TEXT) else escaped
    }
}
