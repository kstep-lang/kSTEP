package dev.kstep.geometry

import dev.kstep.geometry.select.Point3

/** Which mass property the centroid of a [ShapeMeasurement] was computed from. */
enum class CentroidKind(
    val id: String,
) {
    VOLUME("volume"),
    SURFACE("surface"),
}

/**
 * Mass properties of one shape in model units (mm, mm2, mm3); ADR-0188.
 * Never estimated: absent values are `null`.
 */
data class ShapeMeasurement(
    val volume: Double,
    val area: Double,
    val boundingBox: BoundingBox?,
    val centroid: Point3?,
    val centroidKind: CentroidKind?,
    val valid: Boolean,
    val solidCount: Int,
) {
    companion object {
        private const val NATIVE_LENGTH = 9

        /** Pure decoder of the native array (testable without OCCT); throws [IllegalStateException] on a wrong length. */
        internal fun decode(
            raw: DoubleArray,
            box: BoundingBox?,
        ): ShapeMeasurement {
            check(raw.size == NATIVE_LENGTH) { "native measurement has ${raw.size} values, expected $NATIVE_LENGTH" }
            val kind =
                when (raw[5].toInt()) {
                    1 -> CentroidKind.VOLUME
                    2 -> CentroidKind.SURFACE
                    else -> null
                }
            val centroid =
                if (kind != null && raw[2].isFinite() && raw[3].isFinite() && raw[4].isFinite()) {
                    Point3(raw[2], raw[3], raw[4])
                } else {
                    null
                }
            return ShapeMeasurement(
                volume = raw[0],
                area = raw[1],
                boundingBox = box,
                centroid = centroid,
                centroidKind = if (centroid != null) kind else null,
                valid = raw[6] != 0.0,
                solidCount = raw[7].toInt(),
            )
        }
    }
}
