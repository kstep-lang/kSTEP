package dev.kstep.shape

/** Why [Ap242SketchExporter], [SketchDxfWriter] or [SketchSvgWriter] refused a sketch. */
enum class SketchExportErrorKind {
    /** There is no curve to export. */
    EMPTY,

    /**
     * More curves than [Ap242SketchExporter.MAX_CURVES] in one sketch, more sketches than
     * [Ap242SketchExporter.MAX_SKETCHES], more curves than [Ap242SketchExporter.MAX_TOTAL_CURVES] in total, or an id
     * overflow while numbering the instances.
     */
    LIMIT_EXCEEDED,

    /** A coordinate or radius is NaN or infinite. */
    NON_FINITE,

    /** A coordinate has a magnitude above [Ap242SketchExporter.MAX_MAGNITUDE], or a radius is not positive. */
    OUT_OF_RANGE,

    /** A zero-length line, a vanishing radius, an arc whose end points are off its circle or coincide. */
    DEGENERATE,

    /** The same product definition is bound to more than one sketch (ADR-0132): it carries exactly one representation. */
    DUPLICATE_PRODUCT,

    /** A curve type the DXF/SVG export cannot draw (for example a spline or an ellipse); fail closed (ADR-0136). */
    UNSUPPORTED_ELEMENT,
}

/**
 * Thrown by [Ap242SketchExporter] for numbers it must not write into a STEP file (ADR-0116). Nothing has been
 * emitted when it is thrown. [message] names the zero-based curve index and kind, never user-supplied text.
 */
class SketchExportException(
    val kind: SketchExportErrorKind,
    message: String,
    val details: List<String> = emptyList(),
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)
