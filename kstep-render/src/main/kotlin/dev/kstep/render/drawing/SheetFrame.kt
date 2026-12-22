package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.SheetSize

/** The frame interior in sheet coordinates (mm, y down, origin top-left of the trimmed sheet). */
data class FrameRect(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
)

/**
 * The drawing frame of a sheet (ADR-0170 D2). The border widths are one table so a correction is a one-line change.
 * ISO 5457:1999 reading: 20 mm on the left edge (filing margin, including the frame), 10 mm on all other edges, for
 * every A size; the frame is a continuous 0.7 mm line. See the ADR's verification section for what was checked.
 */
object SheetFrame {
    data class Borders(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
    )

    const val FRAME_LINE_WIDTH_MM: Double = 0.7

    /** Our own clearance between frame and content (not from ISO). */
    const val INNER_CLEARANCE_MM: Double = 10.0

    /** Borders of the landscape sheet; portrait rotates the sheet, the filing margin stays on the left. */
    fun borderMm(size: SheetSize): Borders =
        when (size) {
            SheetSize.A4, SheetSize.A3, SheetSize.A2, SheetSize.A1, SheetSize.A0 -> Borders(20.0, 10.0, 10.0, 10.0)
        }

    fun areaOf(sheet: DrawingSheet): FrameRect {
        val b = borderMm(sheet.size)
        return FrameRect(b.left, b.top, sheet.widthMm - b.left - b.right, sheet.heightMm - b.top - b.bottom)
    }
}
