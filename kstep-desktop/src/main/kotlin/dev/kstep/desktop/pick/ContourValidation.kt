package dev.kstep.desktop.pick

import kotlin.math.abs
import kotlin.math.hypot

/** The result of [ContourRules.validate]. */
sealed interface ContourCheck {
    /** [points] are `u0, v0, u1, v1, ...` in percent, in the given order and without a repeated closing point. */
    class Ok(
        val points: DoubleArray,
        val areaPercent: Double,
    ) : ContourCheck

    class Bad(
        val reason: String,
    ) : ContourCheck
}

/**
 * What a contour of the section view must be (ADR-0155 D11), the same for the window and the MCP tool. The texts are
 * fixed and never name a value.
 */
object ContourRules {
    const val MIN_POINTS = 3
    const val MAX_POINTS = 64
    const val BAD_COUNT = "points: 3 to 64 needed"
    const val BAD_VALUE = "points: each value must be a finite number from 0 to 100"
    const val BAD_NEIGHBOURS = "points: neighbouring points closer than 0.5 %"
    const val BAD_CROSSING = "points: the contour crosses itself"
    const val BAD_AREA = "points: area under 1 % of the face"
    const val NEEDED = "points: needed for mode contour"
    const val BAD_KEEP = "keep: inside or outside only with mode contour"
    const val FLAT_FACE = "contour: the model has no size across this face"

    private const val MIN_DISTANCE = 0.5
    private const val MIN_AREA = 1.0
    private const val PERCENT = 100.0
    private const val EPSILON = 1e-9

    fun validate(points: DoubleArray): ContourCheck {
        // one more than the limit, for a repeated closing point; checked before any value is looked at
        if (points.size % 2 != 0 || points.size > MAX_POINTS * 2) return ContourCheck.Bad(BAD_COUNT)
        if (points.any { !it.isFinite() || it < 0.0 || it > PERCENT }) return ContourCheck.Bad(BAD_VALUE)
        var n = points.size / 2
        if (n > 1 && distance(points, 0, n - 1) <= MIN_DISTANCE) n--
        if (n < MIN_POINTS) return ContourCheck.Bad(BAD_COUNT)
        val p = points.copyOf(n * 2)
        if ((0 until n).any { distance(p, it, (it + 1) % n) < MIN_DISTANCE }) return ContourCheck.Bad(BAD_NEIGHBOURS)
        if (crosses(p, n)) return ContourCheck.Bad(BAD_CROSSING)
        var twice = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            twice += p[i * 2] * p[j * 2 + 1] - p[j * 2] * p[i * 2 + 1]
        }
        // of a face of 100 x 100 percent
        val area = abs(twice) / 2.0 / PERCENT
        if (area < MIN_AREA) return ContourCheck.Bad(BAD_AREA)
        return ContourCheck.Ok(p, area)
    }

    private fun distance(
        p: DoubleArray,
        a: Int,
        b: Int,
    ): Double = hypot(p[b * 2] - p[a * 2], p[b * 2 + 1] - p[a * 2 + 1])

    private fun side(
        p: DoubleArray,
        a: Int,
        b: Int,
        c: Int,
    ): Int {
        val x =
            (p[b * 2] - p[a * 2]) * (p[c * 2 + 1] - p[a * 2 + 1]) -
                (p[b * 2 + 1] - p[a * 2 + 1]) * (p[c * 2] - p[a * 2])
        return if (abs(x) <= EPSILON * distance(p, a, b)) {
            0
        } else if (x > 0) {
            1
        } else {
            -1
        }
    }

    private fun within(
        p: DoubleArray,
        a: Int,
        b: Int,
        q: Int,
    ): Boolean =
        (0..1).all { k ->
            p[q * 2 + k] >= minOf(p[a * 2 + k], p[b * 2 + k]) - EPSILON &&
                p[q * 2 + k] <= maxOf(p[a * 2 + k], p[b * 2 + k]) + EPSILON
        }

    private fun meet(
        p: DoubleArray,
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): Boolean {
        val o1 = side(p, a, b, c)
        val o2 = side(p, a, b, d)
        val o3 = side(p, c, d, a)
        val o4 = side(p, c, d, b)
        if (o1 * o2 < 0 && o3 * o4 < 0) return true
        return (o1 == 0 && within(p, a, b, c)) ||
            (o2 == 0 && within(p, a, b, d)) ||
            (o3 == 0 && within(p, c, d, a)) ||
            (o4 == 0 && within(p, c, d, b))
    }

    /** Edges that are not neighbours cross or touch, or neighbours run back on each other. */
    private fun crosses(
        p: DoubleArray,
        n: Int,
    ): Boolean {
        for (i in 0 until n) {
            val a = i
            val b = (i + 1) % n
            val c = (i + 2) % n
            val dot =
                (p[b * 2] - p[a * 2]) * (p[c * 2] - p[b * 2]) +
                    (p[b * 2 + 1] - p[a * 2 + 1]) * (p[c * 2 + 1] - p[b * 2 + 1])
            if (side(p, a, b, c) == 0 && dot < 0.0) return true
            for (j in i + 2 until n) {
                if (i == 0 && j == n - 1) continue
                if (meet(p, a, b, j, (j + 1) % n)) return true
            }
        }
        return false
    }
}
