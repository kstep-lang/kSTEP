package dev.kstep.desktop.export

/** What a format draws from: [SOLID] needs the model (and OCCT for geometry), [SKETCH] only the registered sketches. */
enum class FormatKind { SOLID, SKETCH }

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
    DXF("DXF R12", ".dxf", "Laser, CNC and 2D CAD, sketch contours as lines and arcs", "dxf", FormatKind.SKETCH),
    SVG("SVG", ".svg", "Drawings and web, sketch contours as vector paths", "svg", FormatKind.SKETCH),
    ;

    companion object {
        val ALL: List<ExportFormat> = entries.toList()
        val DEFAULT: ExportFormat = STEP
    }
}
