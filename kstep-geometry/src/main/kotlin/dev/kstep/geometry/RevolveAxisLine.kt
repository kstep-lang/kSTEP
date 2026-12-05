package dev.kstep.geometry

/**
 * An arbitrary rotation axis in the profile's XY plane: the line through `(originX, originY, 0)` with direction
 * `(dirX, dirY, 0)` (need not be normalized). The sense of rotation follows the right-hand rule about the direction.
 * The whole profile must lie on one side of the line; points within [OcctKernel.REVOLVE_AXIS_SIDE_TOLERANCE] of it
 * count as on the line, and no point may be further than [OcctKernel.MAX_ABS_COORDINATE] from it.
 *
 * Values are validated by the kernel when used, not here. `RevolveAxisLine(dirX = 0.0, dirY = 1.0)` describes the
 * same line as [RevolveAxis.Y] but is deliberately not equal to it.
 */
data class RevolveAxisLine(
    val originX: Double = 0.0,
    val originY: Double = 0.0,
    val dirX: Double,
    val dirY: Double,
) : RevolveAxisSpec
