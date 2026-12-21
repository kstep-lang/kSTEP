package dev.kstep.geometry.drawing

import kotlin.math.sqrt

private val SQRT3 = sqrt(3.0)
private val SQRT2 = sqrt(2.0)

/**
 * A concrete orthogonal projection: [normal] points from the model towards the viewer, [xAxis] is the sheet's
 * horizontal axis. The sheet's vertical axis is `normal x xAxis` (Z up for all the orthographic views, ADR-0157).
 */
enum class ViewDirection(
    val normal: DoubleArray,
    val xAxis: DoubleArray,
) {
    FRONT(doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(1.0, 0.0, 0.0)),
    TOP(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(1.0, 0.0, 0.0)),
    RIGHT(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0)),
    LEFT(doubleArrayOf(-1.0, 0.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0)),
    ISOMETRIC(
        doubleArrayOf(1.0 / SQRT3, -1.0 / SQRT3, 1.0 / SQRT3),
        doubleArrayOf(1.0 / SQRT2, 1.0 / SQRT2, 0.0),
    ),
    ;

    /** The sheet's vertical axis, `normal x xAxis`. */
    fun yAxis(): DoubleArray {
        val n = normal
        val x = xAxis
        return doubleArrayOf(
            n[1] * x[2] - n[2] * x[1],
            n[2] * x[0] - n[0] * x[2],
            n[0] * x[1] - n[1] * x[0],
        )
    }
}
