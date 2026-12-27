package dev.kstep.render.svg

import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.CenterLines
import dev.kstep.render.drawing.CuttingPlaneMarks
import dev.kstep.render.drawing.DimensionTextItem
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.OverallDimensions
import dev.kstep.render.drawing.PartsListLayout
import dev.kstep.render.drawing.PartsListText
import dev.kstep.render.drawing.PlacedCenterLines
import dev.kstep.render.drawing.PlacedCuttingPlane
import dev.kstep.render.drawing.PlacedDimension
import dev.kstep.render.drawing.PlacedSection
import dev.kstep.render.drawing.PlacedView
import dev.kstep.render.drawing.SectionHatching
import dev.kstep.render.drawing.TitleBlockLayout
import java.util.Locale

/**
 * Writes a [LaidOutDrawing] as an SVG in millimetres (ADR-0166 D6/D7; sheet format and scale: ADR-0170). The output contains numbers and fixed
 * ASCII ids, no `<style>`; `<text>` appears only in the title block (ADR-0171) and the parts list (ADR-0215), whose user
 * text is escaped and written as pure ASCII (every non-ASCII code point as a numeric character reference), in section
 * labels, and in the automatic dimensions
 * (ADR-0172), whose text is a formatted number (digits and `.` only). Hidden lines are dashed and drawn first,
 * visible lines on top.
 */
object DrawingSvgWriter {
    private const val VISIBLE_WIDTH = "0.5"
    private const val HIDDEN_WIDTH = "0.25"
    private const val HIDDEN_DASH = "3 0.75"
    private const val FRAME_WIDTH = "0.7"

    fun write(
        drawing: LaidOutDrawing,
        maxBytes: Int = RenderLimits.DRAWING_MAX_SVG_BYTES,
    ): String {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        val out = BoundedBuilder(maxBytes)
        val w = num(drawing.widthMm)
        val h = num(drawing.heightMm)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${w}mm\" height=\"${h}mm\" viewBox=\"0 0 $w $h\">\n",
        )
        out.append("<g fill=\"none\" stroke=\"#000\" stroke-linecap=\"round\" stroke-linejoin=\"round\">\n")
        drawing.frame?.let { f ->
            out.append(
                "<rect id=\"frame\" x=\"${num(f.x)}\" y=\"${num(f.y)}\" width=\"${num(f.w)}\" height=\"${num(f.h)}\" " +
                    "stroke-width=\"$FRAME_WIDTH\"/>\n",
            )
        }
        drawing.titleBlock?.let { writeTitleBlock(out, it) }
        drawing.partsList?.let { writePartsList(out, it) }
        for (view in drawing.views) {
            out.append("<g id=\"view-${view.view.id}\">\n")
            writeKind(out, view, LineKind.HIDDEN)
            writeKind(out, view, LineKind.VISIBLE)
            out.append("</g>\n")
        }
        for (plane in drawing.cuttingPlanes) writeCuttingPlane(out, plane)
        for (section in drawing.sections) writeSection(out, section)
        if (drawing.centerlines.any { !it.isEmpty }) writeCenterLines(out, drawing.centerlines)
        if (drawing.dimensions.isNotEmpty()) writeDimensions(out, drawing.dimensions)
        out.append("</g>\n</svg>\n")
        return out.toString()
    }

    private fun writeCenterLines(
        out: BoundedBuilder,
        lines: List<PlacedCenterLines>,
    ) {
        val dashed = lines.flatMap { it.segments }
        val solid = lines.flatMap { it.solidSegments }
        if (dashed.isNotEmpty()) {
            out.append(
                "<g id=\"centerlines\" stroke-width=\"${num(CenterLines.LINE_W)}\" " +
                    "stroke-dasharray=\"${CenterLines.DASH_SVG}\">\n<title>Centre lines</title>\n",
            )
            for (l in dashed) {
                out.append("<line x1=\"${num(l[0])}\" y1=\"${num(l[1])}\" x2=\"${num(l[2])}\" y2=\"${num(l[3])}\"/>\n")
            }
            out.append("</g>\n")
        }
        if (solid.isNotEmpty()) {
            out.append(
                "<g id=\"centerlines-solid\" stroke-width=\"${num(
                    CenterLines.LINE_W,
                )}\">\n<title>Centre lines</title>\n",
            )
            for (l in solid) {
                out.append("<line x1=\"${num(l[0])}\" y1=\"${num(l[1])}\" x2=\"${num(l[2])}\" y2=\"${num(l[3])}\"/>\n")
            }
            out.append("</g>\n")
        }
    }

    private fun writeCuttingPlane(
        out: BoundedBuilder,
        plane: PlacedCuttingPlane,
    ) {
        out.append("<g id=\"cutting-plane-${plane.name}\">\n")
        plane.chain?.let { c ->
            out.append(
                "<path stroke-width=\"${num(CuttingPlaneMarks.CHAIN_W)}\" " +
                    "stroke-dasharray=\"${CuttingPlaneMarks.CHAIN_DASH_SVG}\" " +
                    "d=\"M${num(c[0])} ${num(c[1])} L${num(c[2])} ${num(c[3])}\"/>\n",
            )
        }
        for (e in plane.thickEnds) {
            out.append(
                "<path stroke-width=\"${num(CuttingPlaneMarks.THICK_W)}\" " +
                    "d=\"M${num(e[0])} ${num(e[1])} L${num(e[2])} ${num(e[3])}\"/>\n",
            )
        }
        for (a in plane.arrows) {
            out.append(
                "<path fill=\"#000\" stroke=\"none\" d=\"M${num(a[0])} ${num(a[1])} " +
                    "L${num(a[2])} ${num(a[3])} L${num(a[4])} ${num(a[5])} Z\"/>\n",
            )
        }
        for (t in plane.letters) writeText(out, t)
        out.append("</g>\n")
    }

    private fun writeSection(
        out: BoundedBuilder,
        section: PlacedSection,
    ) {
        out.append("<g id=\"section-${section.name}\">\n")
        if (section.hatch.isNotEmpty()) {
            out.append("<g id=\"section-${section.name}-hatch\" stroke-width=\"${num(SectionHatching.LINE_W)}\">\n")
            out.append("<path d=\"")
            section.hatch.forEachIndexed { i, h ->
                if (i > 0) out.append(" ")
                out.append("M${num(h[0])} ${num(h[1])} L${num(h[2])} ${num(h[3])}")
            }
            out.append("\"/>\n</g>\n")
        }
        writeKind(out, section.projected, section.offsetX, section.offsetY, section.scale, LineKind.HIDDEN)
        writeKind(out, section.projected, section.offsetX, section.offsetY, section.scale, LineKind.VISIBLE)
        writeText(out, section.label)
        out.append("</g>\n")
    }

    private fun writeText(
        out: BoundedBuilder,
        t: DimensionTextItem,
    ) {
        out.append(
            "<text x=\"${num(t.x)}\" y=\"${num(t.y)}\" font-size=\"${num(t.fontSizeMm)}\" " +
                "font-family=\"$FONT_FAMILY\" fill=\"#000\" stroke=\"none\">${xmlText(t.text)}</text>\n",
        )
    }

    private fun writeDimensions(
        out: BoundedBuilder,
        dims: List<PlacedDimension>,
    ) {
        out.append("<g id=\"dimensions\" stroke-width=\"${num(OverallDimensions.LINE_W)}\">\n")
        for (d in dims) {
            for (l in d.extensionLines + listOf(d.dimensionLine)) {
                out.append("<path d=\"M${num(l[0])} ${num(l[1])} L${num(l[2])} ${num(l[3])}\"/>\n")
            }
            for (a in d.arrows) {
                out.append(
                    "<path fill=\"#000\" stroke=\"none\" d=\"M${num(a[0])} ${num(a[1])} " +
                        "L${num(a[2])} ${num(a[3])} L${num(a[4])} ${num(a[5])} Z\"/>\n",
                )
            }
            val t = d.text
            val rotate = if (t.rotationDeg != 0.0) " transform=\"rotate(-90 ${num(t.x)} ${num(t.y)})\"" else ""
            out.append(
                "<text x=\"${num(t.x)}\" y=\"${num(t.y)}\" font-size=\"${num(t.fontSizeMm)}\" " +
                    "font-family=\"$FONT_FAMILY\" fill=\"#000\" stroke=\"none\"$rotate>${xmlText(t.text)}</text>\n",
            )
        }
        out.append("</g>\n")
    }

    private const val TB_LINE = "0.35"
    private const val FONT_FAMILY = "Helvetica, Arial, sans-serif"

    private fun writeTitleBlock(
        out: BoundedBuilder,
        tb: TitleBlockLayout,
    ) {
        out.append("<g id=\"title-block\">\n")
        val r = tb.rect
        out.append(
            "<rect x=\"${num(r.x)}\" y=\"${num(r.y)}\" width=\"${num(r.w)}\" height=\"${num(r.h)}\" " +
                "stroke-width=\"$FRAME_WIDTH\"/>\n",
        )
        for (l in tb.lines) {
            out.append(
                "<path stroke-width=\"$TB_LINE\" d=\"M${num(l[0])} ${num(l[1])} L${num(l[2])} ${num(l[3])}\"/>\n",
            )
        }
        tb.symbol.forEachIndexed { k, pts ->
            out.append("<path stroke-width=\"$TB_LINE\" d=\"")
            var i = 0
            while (i < pts.size) {
                out.append(if (i == 0) "M" else " L")
                out.append(num(pts[i]))
                out.append(" ")
                out.append(num(pts[i + 1]))
                i += 2
            }
            out.append(if (tb.symbolClosed[k]) " Z\"/>\n" else "\"/>\n")
        }
        for (t in tb.texts) {
            out.append(
                "<text x=\"${num(t.x)}\" y=\"${num(t.y)}\" font-size=\"${num(t.fontSizeMm)}\" " +
                    "font-family=\"$FONT_FAMILY\" fill=\"#000\" stroke=\"none\">${xmlText(t.text)}</text>\n",
            )
        }
        out.append("</g>\n")
    }

    /**
     * The parts list (ADR-0215). `textLength` fixes the drawn width only where every width is known; other scripts are
     * left to the viewer's font, the layout keeps a reserve for them.
     */
    private fun writePartsList(
        out: BoundedBuilder,
        list: PartsListLayout,
    ) {
        out.append("<g id=\"parts-list\">\n")
        val r = list.rect
        out.append(
            "<rect x=\"${num(r.x)}\" y=\"${num(r.y)}\" width=\"${num(r.w)}\" height=\"${num(r.h)}\" " +
                "stroke-width=\"$FRAME_WIDTH\"/>\n",
        )
        for (l in list.lines) {
            out.append(
                "<path stroke-width=\"$TB_LINE\" d=\"M${num(l[0])} ${num(l[1])} L${num(l[2])} ${num(l[3])}\"/>\n",
            )
        }
        for (t in list.texts) {
            val length =
                if (PartsListText.isMeasured(t.text)) {
                    " textLength=\"${num(PartsListText.widthMm(t.text, t.fontSizeMm))}\" " +
                        "lengthAdjust=\"spacingAndGlyphs\""
                } else {
                    ""
                }
            out.append(
                "<text x=\"${num(t.x)}\" y=\"${num(t.y)}\" font-size=\"${num(t.fontSizeMm)}\" " +
                    "font-family=\"$FONT_FAMILY\" fill=\"#000\" stroke=\"none\"$length>${xmlText(t.text)}</text>\n",
            )
        }
        out.append("</g>\n")
    }

    /**
     * Escapes [s] for XML 1.0 text content as pure ASCII: `& < > " '` become entities, every non-ASCII code point a
     * numeric character reference, and characters that XML 1.0 cannot carry are dropped.
     */
    internal fun xmlText(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == '&'.code -> sb.append("&amp;")
                cp == '<'.code -> sb.append("&lt;")
                cp == '>'.code -> sb.append("&gt;")
                cp == '"'.code -> sb.append("&quot;")
                cp == '\''.code -> sb.append("&apos;")
                cp in 0x20..0x7E -> sb.append(cp.toChar())
                cp < 0x20 || cp == 0x7F -> Unit
                cp in 0xD800..0xDFFF || cp == 0xFFFE || cp == 0xFFFF -> Unit
                cp in 0x80..0x9F -> Unit
                else -> sb.append("&#x").append(Integer.toHexString(cp).uppercase()).append(';')
            }
        }
        return sb.toString()
    }

    private fun writeKind(
        out: BoundedBuilder,
        view: PlacedView,
        kind: LineKind,
    ) = writeKind(out, view.projected, view.offsetX, view.offsetY, view.scale, kind)

    private fun writeKind(
        out: BoundedBuilder,
        projected: ProjectedView,
        offsetX: Double,
        offsetY: Double,
        scale: Double,
        kind: LineKind,
    ) {
        val lines = projected.polylines.filter { it.kind == kind }
        if (lines.isEmpty()) return
        val attrs =
            if (kind == LineKind.HIDDEN) {
                "stroke-width=\"$HIDDEN_WIDTH\" stroke-dasharray=\"$HIDDEN_DASH\""
            } else {
                "stroke-width=\"$VISIBLE_WIDTH\""
            }
        for (line in lines) {
            out.append("<path $attrs d=\"")
            appendPath(out, line, offsetX, offsetY, scale)
            out.append("\"/>\n")
        }
    }

    private fun appendPath(
        out: BoundedBuilder,
        line: ProjectedPolyline,
        offsetX: Double,
        offsetY: Double,
        scale: Double,
    ) {
        var i = 0
        while (i < line.xy.size) {
            out.append(if (i == 0) "M" else " L")
            out.append(num(offsetX + scale * line.xy[i]))
            out.append(" ")
            out.append(num(offsetY - scale * line.xy[i + 1]))
            i += 2
        }
    }

    /** Three decimals, Locale.ROOT, never `-0` or `-0.000`. */
    internal fun num(v: Double): String {
        require(v.isFinite()) { "non-finite coordinate" }
        var s = String.format(Locale.ROOT, "%.3f", v)
        if (s.startsWith("-") && s.substring(1).all { it == '0' || it == '.' }) {
            s = s.substring(1)
        }
        return s
    }

    private class BoundedBuilder(
        private val max: Int,
    ) {
        private val sb = StringBuilder()

        fun append(s: String) {
            // Output is pure ASCII, so length == bytes.
            require(sb.length.toLong() + s.length <= max) { "drawing SVG exceeds the $max byte limit" }
            sb.append(s)
        }

        override fun toString(): String = sb.toString()
    }
}
