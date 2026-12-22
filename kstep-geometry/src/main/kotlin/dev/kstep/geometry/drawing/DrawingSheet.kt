package dev.kstep.geometry.drawing

/** ISO 216 A-series trimmed sheet sizes in mm (ADR-0170 D1); [shortMm] x [longMm] is the landscape/portrait pair. */
enum class SheetSize(
    val id: String,
    val shortMm: Int,
    val longMm: Int,
) {
    A4("A4", 210, 297),
    A3("A3", 297, 420),
    A2("A2", 420, 594),
    A1("A1", 594, 841),
    A0("A0", 841, 1189),
    ;

    companion object {
        /** Exact (case-insensitive) match of the id; no trimming, so control characters and padding never match. */
        fun parse(text: String): SheetSize? = entries.firstOrNull { it.id.equals(text, ignoreCase = true) }

        fun ids(): List<String> = entries.map { it.id }
    }
}

enum class SheetOrientation(
    val id: String,
) {
    LANDSCAPE("landscape"),
    PORTRAIT("portrait"),
    ;

    companion object {
        fun parse(text: String): SheetOrientation? = entries.firstOrNull { it.id.equals(text, ignoreCase = true) }

        fun ids(): List<String> = entries.map { it.id }
    }
}

/** A sheet: a [SheetSize] in an [orientation] (landscape by default; ISO 5457 prefers landscape for A0..A3). */
data class DrawingSheet(
    val size: SheetSize,
    val orientation: SheetOrientation = SheetOrientation.LANDSCAPE,
) {
    val widthMm: Double
        get() = (if (orientation == SheetOrientation.LANDSCAPE) size.longMm else size.shortMm).toDouble()
    val heightMm: Double
        get() = (if (orientation == SheetOrientation.LANDSCAPE) size.shortMm else size.longMm).toDouble()

    /** For example `A3 landscape`. */
    val label: String get() = "${size.id} ${orientation.id}"
}
