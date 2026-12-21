package dev.kstep.geometry.drawing

/** Projection method of a multi-view drawing (ISO 5456-2, ADR-0166 D4). */
enum class ProjectionMethod(
    val isoMethodNumber: Int,
    val id: String,
) {
    /** First-angle projection (ISO method 1, the European default): the top view is drawn BELOW the front view. */
    FIRST_ANGLE(1, "first_angle"),

    /** Third-angle projection (ISO method 3): the top view is drawn ABOVE the front view. */
    THIRD_ANGLE(3, "third_angle"),
}
