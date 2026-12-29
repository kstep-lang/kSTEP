package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingScale
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.TitleBlock
import java.nio.charset.Charset

/** One piece of text of the title block in sheet millimetres; (x, y) is the left end of the baseline (y down). */
class TitleBlockTextItem(
    val id: String,
    val x: Double,
    val y: Double,
    val fontSizeMm: Double,
    val text: String,
    /** True for text that came from the user (value of a settable field), false for captions and automatic values. */
    val userSupplied: Boolean,
)

/** The laid out title block: frame lines, texts and the projection symbol, all in sheet millimetres. */
class TitleBlockLayout(
    val rect: FrameRect,
    /** Inner separator lines as (x1, y1, x2, y2). */
    val lines: List<DoubleArray>,
    val texts: List<TitleBlockTextItem>,
    /** Closed or open polylines of the projection symbol as x,y,x,y,... */
    val symbol: List<DoubleArray>,
    val symbolClosed: List<Boolean>,
    val projection: ProjectionMethod,
) {
    /** Warnings for user text that cannot be drawn in the PDF's WinAnsi font (one per field; never echoes the text). */
    fun nonWinAnsiWarnings(): List<String> =
        texts.filter { it.userSupplied }.mapNotNull { t ->
            val count = countNonWinAnsi(t.text)
            if (count > 0) "title block field '${t.id}': $count character(s) outside WinAnsi replaced by '?'" else null
        }

    /** Warnings for user text that cannot be written to the DXF (ASCII only, ADR-0173); never echoes the text. */
    fun nonAsciiWarnings(): List<String> =
        texts.filter { it.userSupplied }.mapNotNull { t ->
            val count = countNonAscii(t.text)
            if (count > 0) "title block field '${t.id}': $count character(s) outside ASCII replaced by '?'" else null
        }

    companion object {
        /** Number of code points outside 0x20..0x7E. */
        fun countNonAscii(text: String): Int =
            text
                .codePoints()
                .filter { it !in 0x20..0x7E }
                .count()
                .toInt()

        private val CP1252: Charset = Charset.forName("windows-1252")
        private val UNDEFINED_1252 = setOf(0x81, 0x8D, 0x8F, 0x90, 0x9D)

        /** True when [cp] has a printable windows-1252 byte (the PDF font encoding). */
        fun isWinAnsi(cp: Int): Boolean {
            if (cp in 0x20..0x7E) return true
            if (cp < 0x20 || cp == 0x7F) return false
            if (cp > 0xFFFF) return false
            val s = String(Character.toChars(cp))
            val b = s.toByteArray(CP1252)
            if (b.size != 1 || b[0] == '?'.code.toByte()) return false
            return (b[0].toInt() and 0xFF) !in UNDEFINED_1252
        }

        fun countNonWinAnsi(text: String): Int {
            var n = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                if (!isWinAnsi(cp)) n++
            }
            return n
        }
    }
}

/** One cell of the title block grid, relative to the block's top-left corner. */
class TitleBlockCell(
    val id: String,
    val label: String,
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
)

/** Constants and the cell table of the title block (ADR-0171 D10). Our own layout, not the ISO 7200 grid. */
object TitleBlockGeometry {
    const val W: Double = 170.0
    const val H: Double = 40.0
    const val LINE_WIDTH_MM: Double = 0.35
    const val LABEL_FONT_MM: Double = 2.0
    const val VALUE_FONT_MM: Double = 3.5
    const val PADDING_MM: Double = 1.0
    private const val ROW_A = 14.0
    private const val ROW_B = 13.0
    private const val ROW_C = 13.0

    val CELLS: List<TitleBlockCell> =
        listOf(
            TitleBlockCell("title", "TITLE", 0.0, 0.0, 110.0, ROW_A),
            TitleBlockCell("drawingNumber", "DRAWING NO.", 110.0, 0.0, 60.0, ROW_A),
            TitleBlockCell("owner", "OWNER", 0.0, ROW_A, 60.0, ROW_B),
            TitleBlockCell("creator", "CREATED BY", 60.0, ROW_A, 35.0, ROW_B),
            TitleBlockCell("approver", "APPROVED BY", 95.0, ROW_A, 35.0, ROW_B),
            TitleBlockCell("documentType", "DOC. TYPE", 130.0, ROW_A, 40.0, ROW_B),
            TitleBlockCell("date", "DATE", 0.0, ROW_A + ROW_B, 30.0, ROW_C),
            TitleBlockCell("revision", "REV.", 30.0, ROW_A + ROW_B, 20.0, ROW_C),
            TitleBlockCell("scale", "SCALE", 50.0, ROW_A + ROW_B, 25.0, ROW_C),
            TitleBlockCell("sheet", "SHEET", 75.0, ROW_A + ROW_B, 20.0, ROW_C),
            TitleBlockCell("unit", "UNIT", 95.0, ROW_A + ROW_B, 20.0, ROW_C),
            TitleBlockCell("projection", "PROJECTION", 115.0, ROW_A + ROW_B, 55.0, ROW_C),
        )

    /** True when [value] fits the REV. cell unchanged, without shortening or removing anything (ADR-0234). */
    fun fitsRevisionCell(value: String): Boolean {
        val cell = CELLS.first { it.id == "revision" }
        return TitleBlockText.fit(value, cell.w - 2 * PADDING_MM, VALUE_FONT_MM) == value
    }

    /** The block rectangle in the lower right corner of [frame], sharing the frame line. */
    fun rectIn(frame: FrameRect): FrameRect = FrameRect(frame.x + frame.w - W, frame.y + frame.h - H, W, H)

    fun build(
        block: TitleBlock,
        frame: FrameRect,
        scale: DrawingScale,
        method: ProjectionMethod,
    ): TitleBlockLayout {
        require(frame.w >= W && frame.h >= H) { "frame too small for the title block" }
        val r = rectIn(frame)
        val user = block.fields().toMap()
        val texts = ArrayList<TitleBlockTextItem>()
        for (cell in CELLS) {
            val cx = r.x + cell.x
            val cy = r.y + cell.y
            texts += TitleBlockTextItem("label-${cell.id}", cx + PADDING_MM, cy + 2.6, LABEL_FONT_MM, cell.label, false)
            val isUser = cell.id in user
            val raw: String? =
                when (cell.id) {
                    "scale" -> scale.toString()
                    "sheet" -> "1/1"
                    "unit" -> "mm"
                    "projection" -> if (method == ProjectionMethod.FIRST_ANGLE) "1st ANGLE" else "3rd ANGLE"
                    else -> user[cell.id]
                }
            if (raw == null) continue
            val maxW = if (cell.id == "projection") 25.0 - PADDING_MM else cell.w - 2 * PADDING_MM
            val fitted = TitleBlockText.fit(raw, maxW, VALUE_FONT_MM)
            if (fitted.isEmpty()) continue
            texts += TitleBlockTextItem(cell.id, cx + PADDING_MM, cy + cell.h - 2.2, VALUE_FONT_MM, fitted, isUser)
        }
        val lines = ArrayList<DoubleArray>()
        val rowYs = listOf(CELLS.first { it.id == "owner" }.y, CELLS.first { it.id == "date" }.y)
        for (ry in rowYs) lines += doubleArrayOf(r.x, r.y + ry, r.x + W, r.y + ry)
        for (cell in CELLS) {
            if (cell.x > 0.0) lines += doubleArrayOf(r.x + cell.x, r.y + cell.y, r.x + cell.x, r.y + cell.y + cell.h)
        }
        val proj = CELLS.first { it.id == "projection" }
        val symbol = ArrayList<DoubleArray>()
        val closed = ArrayList<Boolean>()
        buildSymbol(
            r.x + proj.x + 27.0,
            r.y + proj.y + proj.h / 2 + 1.0,
            method == ProjectionMethod.THIRD_ANGLE,
            symbol,
            closed,
        )
        return TitleBlockLayout(r, lines, texts, symbol, closed, method)
    }

    // Our own drawing of "truncated cone side view + two-circle end view" (ADR-0171 D10), 26 mm wide, mirrored for third angle.
    private fun buildSymbol(
        x0: Double,
        yc: Double,
        mirrored: Boolean,
        out: MutableList<DoubleArray>,
        closed: MutableList<Boolean>,
    ) {
        fun mx(x: Double) = if (mirrored) x0 + 26.0 - (x - x0) else x

        fun poly(
            pts: List<Pair<Double, Double>>,
            isClosed: Boolean,
        ) {
            val a = DoubleArray(pts.size * 2)
            pts.forEachIndexed { i, p ->
                a[2 * i] = mx(p.first)
                a[2 * i + 1] = p.second
            }
            out += a
            closed += isClosed
        }
        // trapezoid: wide end (9 mm) left, narrow end (5 mm) right
        poly(listOf(x0 to yc - 4.5, x0 + 10 to yc - 2.5, x0 + 10 to yc + 2.5, x0 to yc + 4.5), true)
        val cx = x0 + 19.0
        for (r in listOf(4.5, 2.5)) {
            val n = 36
            poly(
                (0 until n).map { k ->
                    cx + r * StrictMath.cos(2 * Math.PI * k / n) to
                        yc + r * StrictMath.sin(2 * Math.PI * k / n)
                },
                true,
            )
        }
    }
}
