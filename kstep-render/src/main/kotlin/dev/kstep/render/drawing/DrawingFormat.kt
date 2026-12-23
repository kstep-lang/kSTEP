package dev.kstep.render.drawing

/** Output format of a technical drawing (ADR-0169). The file extension decides it. */
enum class DrawingFormat(
    val id: String,
    val extension: String,
) {
    SVG("svg", ".svg"),
    PDF("pdf", ".pdf"),
    DXF("dxf", ".dxf"),
    PNG("png", ".png"),
    ;

    companion object {
        /** The format for a file name by its final extension (case-insensitive), or null. */
        fun fromFileName(name: String): DrawingFormat? =
            entries.firstOrNull { name.endsWith(it.extension, ignoreCase = true) }
    }
}
