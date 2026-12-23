package dev.kstep.desktop.export

/**
 * What a format draws from: [SOLID] needs the model (and OCCT for geometry), [DRAWING] the model's shape projected into
 * 2D views (OCCT, ADR-0168), [SKETCH] only the registered sketches.
 */
enum class FormatKind { SOLID, DRAWING, SKETCH }

/** The export formats of the dialog, in the fixed order of the dialog (ADR-0057, ADR-0137). [workerId] is the `--format` value. */
enum class ExportFormat(
    val label: String,
    val extension: String,
    val purpose: String,
    val workerId: String,
    val kind: FormatKind,
) {
    STEP("STEP AP242", ".step", "Exchange with CAD tools, exact geometry and structure", "step", FormatKind.SOLID),
    GLB("GLB", ".glb", "Viewing and web, triangle mesh with colors", "glb", FormatKind.SOLID),
    STL("STL", ".stl", "3D printing, triangle mesh only", "stl", FormatKind.SOLID),
    THREE_MF("3MF", ".3mf", "3D printing, mesh with units", "3mf", FormatKind.SOLID),
    DRAWING_SVG(
        "SVG drawing",
        ".svg",
        "Technical drawing: orthographic views with hidden lines, mm, scale 1:1",
        "drawing",
        FormatKind.DRAWING,
    ),
    DRAWING_PDF(
        "PDF drawing",
        ".pdf",
        "Technical drawing: orthographic views with hidden lines as vector PDF, mm, scale 1:1",
        "drawing-pdf",
        FormatKind.DRAWING,
    ),
    DRAWING_DXF(
        "DXF drawing",
        ".dxf",
        "Technical drawing: orthographic views with hidden lines as DXF R12 (AC1009), mm, scale 1:1",
        "drawing-dxf",
        FormatKind.DRAWING,
    ),
    DXF("DXF R12", ".dxf", "Laser, CNC and 2D CAD, sketch contours as lines and arcs", "dxf", FormatKind.SKETCH),
    SVG("SVG", ".svg", "Drawings and web, sketch contours as vector paths", "svg", FormatKind.SKETCH),
    ;

    companion object {
        val ALL: List<ExportFormat> = entries.toList()
        val DEFAULT: ExportFormat = STEP
    }
}
