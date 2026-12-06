package dev.kstep.constraints

/**
 * Fixes the direction from [from] to [to], measured counter-clockwise from +x, to [radians] in
 * `[-pi, pi]` (PlaneGCS `P2PAngle`). This is a direction, not a line: 0 and pi differ. The two points
 * must start at different coordinates (atan2(0, 0) is apparently satisfied and the gradient divides by
 * the squared distance). See `docs/adr/ADR-0113-sketch-direction-angle-and-coordinates.adoc`.
 */
data class PointToPointAngleConstraint(
    val from: Int,
    val to: Int,
    val radians: Double,
) : SketchConstraint

/**
 * Fixes the x coordinate of [point] to [x] (PlaneGCS `CoordinateX`); `abs(x) <= MAX_ABS_COORDINATE`.
 * On an already fixed point the raw solver gives no diagnosis; the sketch layer reports it.
 */
data class CoordinateXConstraint(
    val point: Int,
    val x: Double,
) : SketchConstraint

/** Fixes the y coordinate of [point] to [y] (PlaneGCS `CoordinateY`); see [CoordinateXConstraint]. */
data class CoordinateYConstraint(
    val point: Int,
    val y: Double,
) : SketchConstraint
