package dev.kstep.geometry

import dev.kstep.geometry.select.Point3
import kotlin.math.abs

/**
 * OCCT-free validation of a B-spline surface patch request (ADR-0182). Messages name indices and never print the
 * whole grid.
 */
internal object BsplineSurfaceValidation {
    @Suppress("CyclomaticComplexMethod", "LongMethod", "ThrowsCount")
    fun validate(
        controlPoints: List<List<Point3>>,
        degreeU: Int,
        degreeV: Int,
        weights: List<List<Double>>?,
        uKnots: BsplineKnots?,
        vKnots: BsplineKnots?,
    ) {
        val rows = controlPoints.size
        require(rows in OcctKernel.MIN_BSPLINE_POINTS_PER_DIRECTION..OcctKernel.MAX_BSPLINE_POINTS_PER_DIRECTION) {
            "controlPoints must have ${OcctKernel.MIN_BSPLINE_POINTS_PER_DIRECTION}.." +
                "${OcctKernel.MAX_BSPLINE_POINTS_PER_DIRECTION} rows, got $rows"
        }
        val cols = controlPoints[0].size
        require(cols in OcctKernel.MIN_BSPLINE_POINTS_PER_DIRECTION..OcctKernel.MAX_BSPLINE_POINTS_PER_DIRECTION) {
            "controlPoints rows must have ${OcctKernel.MIN_BSPLINE_POINTS_PER_DIRECTION}.." +
                "${OcctKernel.MAX_BSPLINE_POINTS_PER_DIRECTION} points, got $cols in row 0"
        }
        require(rows * cols <= OcctKernel.MAX_BSPLINE_POINTS) {
            "controlPoints must have at most ${OcctKernel.MAX_BSPLINE_POINTS} points, got ${rows * cols}"
        }
        for (i in 1 until rows) {
            require(controlPoints[i].size == cols) {
                "controlPoints must be rectangular: row $i has ${controlPoints[i].size} points, row 0 has $cols"
            }
        }
        require(degreeU in 1..OcctKernel.MAX_BSPLINE_DEGREE && degreeU < rows) {
            "degreeU must be within 1..${OcctKernel.MAX_BSPLINE_DEGREE} and less than the row count $rows, got $degreeU"
        }
        require(degreeV in 1..OcctKernel.MAX_BSPLINE_DEGREE && degreeV < cols) {
            "degreeV must be within 1..${OcctKernel.MAX_BSPLINE_DEGREE} and less than the column count $cols, got $degreeV"
        }
        for (i in 0 until rows) {
            for (j in 0 until cols) {
                val p = controlPoints[i][j]
                checkCoordinate(i, j, "x", p.x)
                checkCoordinate(i, j, "y", p.y)
                checkCoordinate(i, j, "z", p.z)
            }
        }
        if (weights != null) {
            require(weights.size == rows) { "weights must have $rows rows, got ${weights.size}" }
            for (i in 0 until rows) {
                require(weights[i].size == cols) { "weights[$i] must have $cols entries, got ${weights[i].size}" }
                for (j in 0 until cols) {
                    val w = weights[i][j]
                    require(w.isFinite()) { "weights[$i][$j] must be finite, got $w" }
                    require(w >= OcctKernel.MIN_BSPLINE_WEIGHT && w <= OcctKernel.MAX_BSPLINE_WEIGHT) {
                        "weights[$i][$j] must be within ${OcctKernel.MIN_BSPLINE_WEIGHT}..${OcctKernel.MAX_BSPLINE_WEIGHT}, got $w"
                    }
                }
            }
        }
        if (uKnots != null) validateKnots("uKnots", uKnots, rows, degreeU)
        if (vKnots != null) validateKnots("vKnots", vKnots, cols, degreeV)
    }

    private fun checkCoordinate(
        i: Int,
        j: Int,
        axis: String,
        value: Double,
    ) {
        require(value.isFinite()) { "controlPoints[$i][$j].$axis must be finite, got $value" }
        require(abs(value) <= OcctKernel.MAX_ABS_COORDINATE) {
            "controlPoints[$i][$j].$axis must be within +/-${OcctKernel.MAX_ABS_COORDINATE}, got $value"
        }
    }

    private fun validateKnots(
        name: String,
        knots: BsplineKnots,
        points: Int,
        degree: Int,
    ) {
        val n = knots.values.size
        require(n >= 2 && n <= points + degree + 1) {
            "$name must have between 2 and ${points + degree + 1} distinct values, got $n"
        }
        require(knots.multiplicities.size == n) {
            "$name.multiplicities must have as many entries as values ($n), got ${knots.multiplicities.size}"
        }
        for (k in 0 until n) {
            val v = knots.values[k]
            require(v.isFinite() && abs(v) <= OcctKernel.MAX_ABS_COORDINATE) {
                "$name.values[$k] must be finite and within +/-${OcctKernel.MAX_ABS_COORDINATE}, got $v"
            }
            if (k > 0) {
                require(v - knots.values[k - 1] >= OcctKernel.MIN_BSPLINE_KNOT_GAP) {
                    "$name.values must be strictly increasing with gaps of at least ${OcctKernel.MIN_BSPLINE_KNOT_GAP} (at index $k)"
                }
            }
        }
        var sum = 0L
        for (k in 0 until n) {
            val m = knots.multiplicities[k]
            if (k == 0 || k == n - 1) {
                require(m == degree + 1) {
                    "$name.multiplicities[$k] must be ${degree + 1} (clamped end, degree + 1), got $m"
                }
            } else {
                require(m in 1..degree) { "$name.multiplicities[$k] must be within 1..$degree, got $m" }
            }
            sum += m
        }
        require(sum == (points + degree + 1).toLong()) {
            "$name.multiplicities must sum to ${points + degree + 1} (points + degree + 1), got $sum"
        }
    }

    /** Clamped uniform knots on `[0, 1]`: `points - degree + 1` distinct values, end multiplicity `degree + 1`. */
    fun clampedUniform(
        points: Int,
        degree: Int,
    ): BsplineKnots {
        val spans = points - degree
        val values = List(spans + 1) { it.toDouble() / spans }
        val mults = List(spans + 1) { if (it == 0 || it == spans) degree + 1 else 1 }
        return BsplineKnots(values, mults)
    }
}
