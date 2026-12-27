package dev.kstep.render.pdf

import dev.kstep.geometry.drawing.LineKind
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.CenterLines
import dev.kstep.render.drawing.CuttingPlaneMarks
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.OverallDimensions
import dev.kstep.render.drawing.PartsListLayout
import dev.kstep.render.drawing.PlacedCuttingPlane
import dev.kstep.render.drawing.PlacedDimension
import dev.kstep.render.drawing.PlacedSection
import dev.kstep.render.drawing.SectionHatching
import dev.kstep.render.drawing.TitleBlockLayout
import dev.kstep.render.svg.DrawingSvgWriter
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Writes a [LaidOutDrawing] as a minimal vector PDF 1.4 (ADR-0169): one page whose MediaBox is the drawing size
 * (mm to pt), four objects (five with a title block or dimensions, which add the
 * standard Helvetica font, ADR-0171, ADR-0172), an uncompressed content stream, no `/Info`, no `/ID`, no dates, so the
 * output is deterministic. The content stream uses millimetre user space exactly like the SVG.
 */
object DrawingPdfWriter {
    private const val MM_TO_PT = 72.0 / 25.4
    private const val VISIBLE_WIDTH = "0.5"
    private const val HIDDEN_WIDTH = "0.25"
    private const val HIDDEN_DASH = "[3 0.75] 0 d"
    private const val CHAIN_DASH = "[6 0.75 0.125 0.75] 0 d"
    private const val FRAME_WIDTH = "0.7"

    fun write(
        drawing: LaidOutDrawing,
        maxBytes: Int = RenderLimits.DRAWING_MAX_PDF_BYTES,
    ): ByteArray {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        require(
            drawing.widthMm.isFinite() && drawing.heightMm.isFinite() && drawing.widthMm > 0 && drawing.heightMm > 0,
        ) {
            "invalid drawing size"
        }
        val wPt = num4(drawing.widthMm * MM_TO_PT)
        val hPt = num4(drawing.heightMm * MM_TO_PT)
        val content = content(drawing, hPt, maxBytes)

        val out = BoundedBytes(maxBytes)
        out.append(
            byteArrayOf(
                0x25,
                0x50,
                0x44,
                0x46,
                0x2D,
                0x31,
                0x2E,
                0x34,
                0x0A,
                0x25,
                0xE2.toByte(),
                0xE3.toByte(),
                0xCF.toByte(),
                0xD3.toByte(),
                0x0A,
            ),
        )
        val tb = drawing.titleBlock
        val needsFont =
            tb != null || drawing.partsList != null || drawing.dimensions.isNotEmpty() || drawing.sections.isNotEmpty()
        val objects = if (needsFont) 5 else 4
        val offsets = IntArray(objects)
        offsets[0] = out.size
        out.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        offsets[1] = out.size
        out.append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
        offsets[2] = out.size
        val resources = if (needsFont) "<< /Font << /F1 5 0 R >> >>" else "<< >>"
        out.append(
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $wPt $hPt] /Resources $resources /Contents 4 0 R >>\nendobj\n",
        )
        offsets[3] = out.size
        out.append("4 0 obj\n<< /Length ${content.length} >>\nstream\n")
        out.append(content)
        out.append("\nendstream\nendobj\n")
        if (needsFont) {
            offsets[4] = out.size
            out.append(
                "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
            )
        }
        val xref = out.size
        out.append("xref\n0 ${objects + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append(String.format(Locale.ROOT, "%010d 00000 n \n", o))
        out.append("trailer\n<< /Size ${objects + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    private fun content(
        drawing: LaidOutDrawing,
        hPt: String,
        maxBytes: Int,
    ): String {
        val sb = StringBuilder()
        val scale = String.format(Locale.ROOT, "%.6f", MM_TO_PT)

        fun add(s: String) {
            sb.append(s)
            require(sb.length <= maxBytes) { "drawing PDF exceeds the $maxBytes byte limit" }
        }
        add("q\n1 J 1 j\n1 0 0 -1 0 $hPt cm\n$scale 0 0 $scale 0 0 cm\n")
        drawing.frame?.let { f ->
            val n = DrawingSvgWriter::num
            add("$FRAME_WIDTH w [] 0 d ${n(f.x)} ${n(f.y)} ${n(f.w)} ${n(f.h)} re S\n")
        }
        drawing.titleBlock?.let { titleBlock(it, ::add) }
        drawing.partsList?.let { partsList(it, ::add) }
        for (view in drawing.views) viewLines(view.projected, view.offsetX, view.offsetY, view.scale, ::add)
        for (plane in drawing.cuttingPlanes) cuttingPlane(plane, ::add)
        for (section in drawing.sections) section(section, ::add)
        if (drawing.centerlines.any { !it.isEmpty }) centerLines(drawing.centerlines, ::add)
        if (drawing.dimensions.isNotEmpty()) dimensions(drawing.dimensions, ::add)
        add("Q")
        return sb.toString()
    }

    private fun viewLines(
        projected: dev.kstep.geometry.drawing.ProjectedView,
        offsetX: Double,
        offsetY: Double,
        scale: Double,
        add: (String) -> Unit,
    ) {
        for (kind in listOf(LineKind.HIDDEN, LineKind.VISIBLE)) {
            val lines = projected.polylines.filter { it.kind == kind && it.xy.size >= 4 }
            if (lines.isEmpty()) continue
            if (kind == LineKind.HIDDEN) add("$HIDDEN_WIDTH w $HIDDEN_DASH\n") else add("$VISIBLE_WIDTH w [] 0 d\n")
            for (line in lines) {
                var i = 0
                while (i + 1 < line.xy.size) {
                    val x = DrawingSvgWriter.num(offsetX + scale * line.xy[i])
                    val y = DrawingSvgWriter.num(offsetY - scale * line.xy[i + 1])
                    add("$x $y ${if (i == 0) "m" else "l"}\n")
                    i += 2
                }
                add("S\n")
            }
        }
    }

    private fun text(
        t: dev.kstep.render.drawing.DimensionTextItem,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        val fs = n(t.fontSizeMm)
        add("BT /F1 1 Tf $fs 0 0 -$fs ${n(t.x)} ${n(t.y)} Tm (${pdfString(t.text)}) Tj ET\n")
    }

    private fun cuttingPlane(
        plane: PlacedCuttingPlane,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        plane.chain?.let { c ->
            add("${n(CuttingPlaneMarks.CHAIN_W)} w $CHAIN_DASH\n${n(c[0])} ${n(c[1])} m ${n(c[2])} ${n(c[3])} l S\n")
        }
        add("${n(CuttingPlaneMarks.THICK_W)} w [] 0 d\n")
        for (e in plane.thickEnds) add("${n(e[0])} ${n(e[1])} m ${n(e[2])} ${n(e[3])} l S\n")
        for (a in plane.arrows) {
            add("${n(a[0])} ${n(a[1])} m ${n(a[2])} ${n(a[3])} l ${n(a[4])} ${n(a[5])} l h f\n")
        }
        for (t in plane.letters) text(t, add)
        add("[] 0 d\n")
    }

    private fun centerLines(
        lines: List<dev.kstep.render.drawing.PlacedCenterLines>,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        val dashed = lines.flatMap { it.segments }
        val solid = lines.flatMap { it.solidSegments }
        if (dashed.isNotEmpty()) {
            add("${n(CenterLines.LINE_W)} w $CHAIN_DASH\n")
            for (l in dashed) add("${n(l[0])} ${n(l[1])} m ${n(l[2])} ${n(l[3])} l S\n")
        }
        if (solid.isNotEmpty()) {
            add("${n(CenterLines.LINE_W)} w [] 0 d\n")
            for (l in solid) add("${n(l[0])} ${n(l[1])} m ${n(l[2])} ${n(l[3])} l S\n")
        }
        add("[] 0 d\n")
    }

    private fun section(
        section: PlacedSection,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        if (section.hatch.isNotEmpty()) {
            add("${n(SectionHatching.LINE_W)} w [] 0 d\n")
            for (h in section.hatch) add("${n(h[0])} ${n(h[1])} m ${n(h[2])} ${n(h[3])} l S\n")
        }
        viewLines(section.projected, section.offsetX, section.offsetY, section.scale, add)
        add("[] 0 d\n")
        text(section.label, add)
    }

    private fun dimensions(
        dims: List<PlacedDimension>,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        add("${n(OverallDimensions.LINE_W)} w [] 0 d\n")
        for (d in dims) {
            for (l in d.extensionLines + listOf(d.dimensionLine)) {
                add("${n(l[0])} ${n(l[1])} m ${n(l[2])} ${n(l[3])} l S\n")
            }
            for (a in d.arrows) {
                add("${n(a[0])} ${n(a[1])} m ${n(a[2])} ${n(a[3])} l ${n(a[4])} ${n(a[5])} l h f\n")
            }
            val t = d.text
            val fs = n(t.fontSizeMm)
            // The page content is y-flipped. Upright text needs d = -fs; text rotated by -90 degrees on the sheet
            // (reading bottom to top) has the matrix [0 -fs -fs 0] in this space.
            val matrix = if (t.rotationDeg == 0.0) "$fs 0 0 -$fs" else "0 -$fs -$fs 0"
            add("BT /F1 1 Tf $matrix ${n(t.x)} ${n(t.y)} Tm (${pdfString(t.text)}) Tj ET\n")
        }
    }

    private fun titleBlock(
        tb: TitleBlockLayout,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        val r = tb.rect
        add("$FRAME_WIDTH w [] 0 d ${n(r.x)} ${n(r.y)} ${n(r.w)} ${n(r.h)} re S\n")
        add("0.35 w\n")
        for (l in tb.lines) add("${n(l[0])} ${n(l[1])} m ${n(l[2])} ${n(l[3])} l S\n")
        tb.symbol.forEachIndexed { k, pts ->
            var i = 0
            while (i + 1 < pts.size) {
                add("${n(pts[i])} ${n(pts[i + 1])} ${if (i == 0) "m" else "l"}\n")
                i += 2
            }
            add(if (tb.symbolClosed[k]) "h S\n" else "S\n")
        }
        for (t in tb.texts) {
            // The page content is y-flipped, so the text matrix carries a negative d to stand upright.
            val fs = n(t.fontSizeMm)
            add("BT /F1 1 Tf $fs 0 0 -$fs ${n(t.x)} ${n(t.y)} Tm (${pdfString(t.text)}) Tj ET\n")
        }
    }

    private fun partsList(
        list: PartsListLayout,
        add: (String) -> Unit,
    ) {
        val n = DrawingSvgWriter::num
        val r = list.rect
        add("$FRAME_WIDTH w [] 0 d ${n(r.x)} ${n(r.y)} ${n(r.w)} ${n(r.h)} re S\n")
        add("0.35 w\n")
        for (l in list.lines) add("${n(l[0])} ${n(l[1])} m ${n(l[2])} ${n(l[3])} l S\n")
        for (t in list.texts) {
            val fs = n(t.fontSizeMm)
            add("BT /F1 1 Tf $fs 0 0 -$fs ${n(t.x)} ${n(t.y)} Tm (${pdfString(t.text)}) Tj ET\n")
        }
    }

    /**
     * A PDF string body in WinAnsi, pure ASCII: code points without a windows-1252 byte become `?`, the delimiters
     * `(`, `)` and `\` are backslash-escaped and every byte outside 0x20..0x7E is an octal escape.
     */
    internal fun pdfString(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val b: Int =
                if (!TitleBlockLayout.isWinAnsi(cp)) {
                    '?'.code
                } else {
                    String(
                        Character.toChars(cp),
                    ).toByteArray(
                        java.nio.charset.Charset
                            .forName("windows-1252"),
                    )[0]
                        .toInt() and
                        0xFF
                }
            when {
                b == '('.code || b == ')'.code || b == '\\'.code -> sb.append('\\').append(b.toChar())
                b < 0x20 || b >= 0x7F -> sb.append('\\').append(String.format(Locale.ROOT, "%03o", b))
                else -> sb.append(b.toChar())
            }
        }
        return sb.toString()
    }

    /** Four decimals, Locale.ROOT, never `-0`. */
    private fun num4(v: Double): String {
        require(v.isFinite()) { "non-finite coordinate" }
        var s = String.format(Locale.ROOT, "%.4f", v)
        if (s.startsWith("-") && s.substring(1).all { it == '0' || it == '.' }) s = s.substring(1)
        return s
    }

    private class BoundedBytes(
        private val max: Int,
    ) {
        private val buf = ByteArrayOutputStream()
        val size: Int get() = buf.size()

        fun append(b: ByteArray) {
            require(buf.size().toLong() + b.size <= max) { "drawing PDF exceeds the $max byte limit" }
            buf.write(b)
        }

        /** All appended text is ASCII. */
        fun append(s: String) = append(s.toByteArray(Charsets.ISO_8859_1))

        fun toByteArray(): ByteArray = buf.toByteArray()
    }
}
