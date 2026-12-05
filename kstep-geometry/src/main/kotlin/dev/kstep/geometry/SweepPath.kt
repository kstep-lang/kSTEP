package dev.kstep.geometry

import dev.kstep.geometry.select.Point3

/** One element of a [SweepPath]; it starts where the previous one ends. */
sealed interface PathSegment {
    /** A straight segment to [end]. */
    data class Line(
        val end: Point3,
    ) : PathSegment

    /** A circular arc through [mid] to [end] (three-point arc, never a full circle). */
    data class Arc(
        val mid: Point3,
        val end: Point3,
    ) : PathSegment
}

/**
 * The path of `OcctKernel.sweepRegion` (ADR-0108): an open chain of lines and arcs beginning at [start]. It must
 * start at z = 0 with tangent +Z, lie in a plane containing the Z direction and be tangent continuous (no corners).
 */
data class SweepPath(
    val start: Point3,
    val segments: List<PathSegment>,
)

/**
 * The analytic length of this path (lines: distance, arcs: radius times angle).
 *
 * @throws IllegalArgumentException if an arc is degenerate (collinear points).
 */
fun SweepPath.length(): Double = SweepLoftValidation.pieces(this).sumOf { it.length }
