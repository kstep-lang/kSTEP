package dev.kstep.render.drawing

import java.util.Locale

/** One row of the parts list (ADR-0215). Texts are already checked and cleaned; `null` gives an empty cell. */
class PartsListRow(
    val position: String,
    val quantity: Long,
    /** All pieces of the part in the whole assembly; only in the first row of a part. */
    val partTotal: Long?,
    /** The position that shows the total of this part, for every further row of it. */
    val totalSeePosition: String?,
    val partNumber: String?,
    val name: String?,
    val material: String?,
    val purchased: String?,
    val assembly: Boolean,
)

/** The content of a parts list, in the order it is drawn. */
class PartsListInput(
    val rows: List<PartsListRow>,
)

/** One line of text of the parts list in sheet millimetres; (x, y) is the left end of the baseline (y down). */
class PartsListTextItem(
    val id: String,
    val position: String,
    val x: Double,
    val y: Double,
    val fontSizeMm: Double,
    val text: String,
    /** The room of the column inside its padding; writers must not draw wider than this. */
    val maxWidthMm: Double,
    /** True for text that came from the script, false for captions, positions and numbers. */
    val userSupplied: Boolean,
)

/** The laid out parts list: the outer [rect], the inner separator [lines] as (x1, y1, x2, y2) and the [texts]. */
class PartsListLayout(
    val rect: FrameRect,
    val lines: List<DoubleArray>,
    val texts: List<PartsListTextItem>,
    val warnings: List<String>,
) {
    /** At most one warning for text the PDF's WinAnsi font cannot draw; never echoes the text. */
    fun nonWinAnsiWarnings(): List<String> = replacedWarnings("WinAnsi") { TitleBlockLayout.countNonWinAnsi(it) }

    /** At most one warning for text the DXF (ASCII only) cannot carry; never echoes the text. */
    fun nonAsciiWarnings(): List<String> = replacedWarnings("ASCII") { TitleBlockLayout.countNonAscii(it) }

    private fun replacedWarnings(
        charset: String,
        count: (String) -> Int,
    ): List<String> {
        // One entry per cell, not per wrapped line.
        val cells = LinkedHashMap<String, String>()
        for (t in texts) {
            if (t.userSupplied && count(t.text) > 0) cells[t.id.substringBeforeLast('-')] = t.position
        }
        if (cells.isEmpty()) return emptyList()
        return listOf(
            "parts list: ${cells.size} text(s) with characters outside $charset replaced by '?' " +
                "(positions ${positionList(cells.values.toList())})",
        )
    }

    companion object {
        private const val MAX_LISTED = 10
        private const val MAX_POSITION_CHARS = 40

        /** The distinct positions for a warning: at most ten, then `and N more`. */
        fun positionList(positions: List<String>): String {
            val distinct = positions.distinct()
            val listed = distinct.take(MAX_LISTED).joinToString(", ") { it.take(MAX_POSITION_CHARS) }
            val more = distinct.size - MAX_LISTED
            return if (more > 0) "$listed, and $more more" else listed
        }
    }
}

/** Constants, column table and line breaking of the parts list. Our own layout, not a standard's. */
internal object PartsListGeometry {
    const val W: Double = 170.0
    const val HEADER_H: Double = 7.0
    const val MAX_ROWS: Int = 200
    private const val PADDING_MM = 1.0
    private const val HEADER_FONT_MM = 2.0
    private const val FONT_MM = 2.5
    private const val HEADER_BASELINE_1 = 3.0
    private const val HEADER_BASELINE_2 = 6.0
    private const val FIRST_BASELINE = 3.5
    private const val LINE_PITCH = 3.2
    private const val ROW_BASE_H = 5.0

    /** Longer free text is cut before it is broken into lines; longer numbers and designations are refused. */
    private const val MAX_CODE_POINTS = 500
    private const val MAX_TEXT_LINES = 3
    private const val MAX_EXACT_LINES = 8
    private const val MAX_POSITION_LINES = 3
    private const val MAX_POSITION_CHARS = 40

    private class Column(
        val id: String,
        val x: Double,
        val w: Double,
        val head: List<String>,
    )

    private val COLUMNS =
        listOf(
            Column("pos", 0.0, 14.0, listOf("POS.")),
            Column("qty", 14.0, 12.0, listOf("QTY", "PER ASM")),
            Column("total", 26.0, 14.0, listOf("TOTAL", "PER PART")),
            Column("number", 40.0, 37.0, listOf("PART NO.")),
            Column("name", 77.0, 35.0, listOf("NAME")),
            Column("material", 112.0, 28.0, listOf("MATERIAL")),
            Column("purchased", 140.0, 30.0, listOf("PURCHASED")),
        )

    class Cell(
        val lines: List<String>,
        val userSupplied: Boolean,
    )

    class MeasuredRow(
        val position: String,
        /** One per column, in column order. */
        val cells: List<Cell>,
        val height: Double,
    )

    class Measured(
        val rows: List<MeasuredRow>,
        val height: Double,
        val shortened: List<String>,
    )

    /**
     * Breaks every cell into lines and computes the row heights.
     * @throws DrawingDoesNotFitException for a number, designation or position that does not fit its column.
     */
    fun measure(input: PartsListInput): Measured {
        require(input.rows.isNotEmpty()) { "parts list has no rows" }
        require(input.rows.size <= MAX_ROWS) { "parts list has more than $MAX_ROWS rows" }
        val shortened = ArrayList<String>()
        val rows =
            input.rows.map { row ->
                val cells =
                    listOf(
                        exact(row.position, row.position, COLUMNS[0], MAX_POSITION_LINES, "position", false),
                        number(row.position, row.quantity, COLUMNS[1], "quantity"),
                        total(row),
                        exact(row.position, row.partNumber, COLUMNS[3], MAX_EXACT_LINES, "part number", true),
                        free(row.position, row.name, COLUMNS[4], shortened, if (row.assembly) "(assembly)" else null),
                        free(row.position, row.material, COLUMNS[5], shortened, null),
                        exact(
                            row.position,
                            row.purchased,
                            COLUMNS[6],
                            MAX_EXACT_LINES,
                            "purchased designation",
                            true,
                        ),
                    )
                val lines = maxOf(1, cells.maxOf { it.lines.size })
                MeasuredRow(row.position, cells, ROW_BASE_H + (lines - 1) * LINE_PITCH)
            }
        return Measured(rows, HEADER_H + rows.sumOf { it.height }, shortened)
    }

    private fun usable(column: Column): Double = column.w - 2 * PADDING_MM

    private fun doesNotFit(
        position: String,
        column: String,
    ): DrawingDoesNotFitException {
        val remedy =
            when (column) {
                "part number" -> "shorten the product id"
                "purchased designation" -> "shorten the designation in purchased(...) of that part block"
                "position" -> "use fewer assembly levels"
                else -> "reduce the quantity"
            }
        return DrawingDoesNotFitException(
            "parts list: position ${position.take(MAX_POSITION_CHARS)}: the $column does not fit its column; " +
                "it is never shortened and a larger sheet does not help: $remedy",
        )
    }

    /** Text that is broken into lines but never shortened. */
    private fun exact(
        position: String,
        value: String?,
        column: Column,
        maxLines: Int,
        columnName: String,
        userSupplied: Boolean,
    ): Cell {
        if (value == null) return Cell(emptyList(), userSupplied)
        if (value.codePointCount(0, value.length) > MAX_CODE_POINTS) throw doesNotFit(position, columnName)
        val lines = PartsListText.wrap(TitleBlockText.sanitize(value), usable(column), FONT_MM)
        if (lines.size > maxLines) throw doesNotFit(position, columnName)
        return Cell(lines, userSupplied)
    }

    private fun number(
        position: String,
        value: Long,
        column: Column,
        columnName: String,
    ): Cell {
        val text = value.toString()
        if (PartsListText.widthMm(text, FONT_MM) > usable(column)) throw doesNotFit(position, columnName)
        return Cell(listOf(text), false)
    }

    private fun total(row: PartsListRow): Cell {
        val column = COLUMNS[2]
        row.partTotal?.let { return number(row.position, it, column, "total") }
        val see = row.totalSeePosition ?: return Cell(emptyList(), false)
        return exact(row.position, "see $see", column, MAX_POSITION_LINES, "position", false)
    }

    /** Free text: at most three lines, the last one ending in `...` when something had to be left out. */
    private fun free(
        position: String,
        value: String?,
        column: Column,
        shortened: MutableList<String>,
        marker: String?,
    ): Cell {
        val lines = ArrayList<String>()
        if (value != null) {
            val count = value.codePointCount(0, value.length)
            val head =
                if (count > MAX_CODE_POINTS) {
                    value.substring(0, value.offsetByCodePoints(0, MAX_CODE_POINTS))
                } else {
                    value
                }
            val wrapped = PartsListText.wrap(TitleBlockText.sanitize(head), usable(column), FONT_MM)
            if (wrapped.size > MAX_TEXT_LINES || head.length < value.length) {
                lines += wrapped.take(MAX_TEXT_LINES)
                if (lines.isNotEmpty()) {
                    lines[lines.lastIndex] = PartsListText.ellipsize(lines.last(), usable(column), FONT_MM)
                }
                shortened += position
            } else {
                lines += wrapped
            }
        }
        if (marker != null) lines += marker
        return Cell(lines, true)
    }

    /** The list with its lower edge at [bottomY], flush with the right side of [frame]. */
    fun build(
        m: Measured,
        frame: FrameRect,
        bottomY: Double,
    ): PartsListLayout {
        val x0 = frame.x + frame.w - W
        val y0 = bottomY - m.height
        val rect = FrameRect(x0, y0, W, m.height)
        val lines = ArrayList<DoubleArray>()
        val texts = ArrayList<PartsListTextItem>()

        fun item(
            id: String,
            position: String,
            column: Column,
            baseline: Double,
            font: Double,
            text: String,
            userSupplied: Boolean,
        ) {
            texts +=
                PartsListTextItem(
                    id,
                    position,
                    x0 + column.x + PADDING_MM,
                    baseline,
                    font,
                    text,
                    usable(column),
                    userSupplied,
                )
        }
        for (column in COLUMNS) {
            column.head.forEachIndexed { i, head ->
                val baseline = y0 + if (i == 0) HEADER_BASELINE_1 else HEADER_BASELINE_2
                item("parts-head-${column.id}-$i", "", column, baseline, HEADER_FONT_MM, head, false)
            }
        }
        var top = y0 + HEADER_H
        for (row in m.rows) {
            lines += doubleArrayOf(x0, top, x0 + W, top)
            COLUMNS.forEachIndexed { c, column ->
                val cell = row.cells[c]
                cell.lines.forEachIndexed { i, text ->
                    item(
                        "parts-${row.position}-${column.id}-$i",
                        row.position,
                        column,
                        top + FIRST_BASELINE + i * LINE_PITCH,
                        FONT_MM,
                        text,
                        cell.userSupplied,
                    )
                }
            }
            top += row.height
        }
        for (column in COLUMNS.drop(1)) {
            lines += doubleArrayOf(x0 + column.x, y0, x0 + column.x, y0 + m.height)
        }
        val warnings =
            if (m.shortened.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    "parts list: text(s) shortened with '...' " +
                        "(positions ${PartsListLayout.positionList(m.shortened)})",
                )
            }
        return PartsListLayout(rect, lines, texts, warnings)
    }

    /** The message of a list that is too tall or too wide for the sheet. */
    fun tooLarge(
        m: Measured,
        sheetLabel: String,
    ): String =
        "parts list (${m.rows.size} rows, ${String.format(Locale.ROOT, "%.1f", m.height)} mm) does not fit sheet " +
            "$sheetLabel; use a larger sheet"
}
