package dev.kstep.geometry

/**
 * An explicit knot vector of a clamped B-spline direction in the compact form "distinct values plus multiplicities"
 * (ADR-0182). The rules (strictly increasing values, end multiplicity `degree + 1`, interior multiplicity
 * `1..degree`, multiplicities summing to `points + degree + 1`) are checked by [OcctKernel.makeBsplineSurface],
 * not here.
 */
data class BsplineKnots(
    val values: List<Double>,
    val multiplicities: List<Int>,
)
