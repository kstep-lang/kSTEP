package dev.kstep.geometry

import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Wave 8b (ADR-0182): every rule of `bsplineSurface(...)` / [OcctKernel.makeBsplineSurface] is checked in Kotlin before
 * any native call, so no OCCT is needed here.
 */
class BsplineSurfaceValidationTest :
    StringSpec({
        fun grid(
            rows: Int,
            cols: Int,
        ) = List(rows) { i -> List(cols) { j -> Point3(i.toDouble(), j.toDouble(), 0.0) } }

        fun message(block: () -> Unit): String {
            val m = shouldThrow<IllegalArgumentException> { block() }.message!!
            (m.length < 300) shouldBe true
            return m
        }

        fun make(
            g: List<List<Point3>> = grid(4, 4),
            degreeU: Int = 3,
            degreeV: Int = 3,
            weights: List<List<Double>>? = null,
            u: BsplineKnots? = null,
            v: BsplineKnots? = null,
        ) = bsplineSurface(g, degreeU, degreeV, weights, u, v)

        "grid sizes outside 2..64 are rejected" {
            message { make(grid(1, 4), 1, 1) } shouldContain "rows"
            message { make(grid(65, 4), 1, 1) } shouldContain "rows"
            message { make(grid(4, 1), 1, 1) } shouldContain "row 0"
            message { make(grid(4, 65), 1, 1) } shouldContain "row 0"
            message { make(emptyList(), 1, 1) } shouldContain "rows"
        }

        "a grid with 64 x 65 points or a non-rectangular grid is rejected" {
            message { make(grid(64, 65), 1, 1) } shouldContain "row 0"
            val ragged = grid(4, 4).toMutableList().also { it[2] = it[2].take(3) }
            message { make(ragged) } shouldContain "rectangular"
            message { make(ragged) } shouldContain "row 2"
        }

        "degree 0, above 8 or not below the point count is rejected" {
            message { make(degreeU = 0) } shouldContain "degreeU"
            message { make(degreeV = 0) } shouldContain "degreeV"
            message { make(grid(20, 20), 9, 3) } shouldContain "degreeU"
            message { make(grid(20, 20), 3, 9) } shouldContain "degreeV"
            message { make(degreeU = 4) } shouldContain "degreeU"
            message { make(grid(3, 4), 3, 3) } shouldContain "degreeU"
        }

        "NaN, infinite and out-of-range coordinates are rejected with the index" {
            fun with(p: Point3) =
                grid(4, 4).mapIndexed { i, row ->
                    row.mapIndexed { j, q ->
                        if (i == 3 &&
                            j == 2
                        ) {
                            p
                        } else {
                            q
                        }
                    }
                }
            message { make(with(Point3(0.0, Double.NaN, 0.0))) } shouldContain "controlPoints[3][2].y"
            message { make(with(Point3(0.0, 0.0, Double.POSITIVE_INFINITY))) } shouldContain "controlPoints[3][2].z"
            message { make(with(Point3(Double.NEGATIVE_INFINITY, 0.0, 0.0))) } shouldContain "controlPoints[3][2].x"
            message { make(with(Point3(2e7, 0.0, 0.0))) } shouldContain "controlPoints[3][2].x"
        }

        "weights of the wrong shape or outside the bounds are rejected" {
            fun w(
                rows: Int = 4,
                cols: Int = 4,
                value: Double = 1.0,
            ) = List(rows) { List(cols) { value } }
            message { make(weights = w(rows = 3)) } shouldContain "weights must have 4 rows"
            message { make(weights = w(cols = 3)) } shouldContain "weights[0]"
            message { make(weights = w(value = 0.0)) } shouldContain "weights[0][0]"
            message { make(weights = w(value = -1.0)) } shouldContain "weights[0][0]"
            message { make(weights = w(value = Double.NaN)) } shouldContain "finite"
            message { make(weights = w(value = 1e4)) } shouldContain "within"
            message { make(weights = w(value = 1e-4)) } shouldContain "within"
        }

        "knot vectors that are not strictly increasing or too close are rejected" {
            val ok = BsplineKnots(listOf(0.0, 1.0), listOf(4, 4))
            message { make(u = BsplineKnots(listOf(1.0, 1.0), listOf(4, 4))) } shouldContain "strictly increasing"
            message { make(u = BsplineKnots(listOf(1.0, 0.0), listOf(4, 4))) } shouldContain "strictly increasing"
            message { make(u = BsplineKnots(listOf(0.0, 1e-10), listOf(4, 4))) } shouldContain "strictly increasing"
            message { make(u = BsplineKnots(listOf(0.0, Double.NaN), listOf(4, 4))) } shouldContain "uKnots.values[1]"
            message { make(u = ok, v = BsplineKnots(listOf(0.0, 1.0, 0.5), listOf(4, 1, 4))) } shouldContain "vKnots"
        }

        "bad multiplicities are rejected" {
            // 4 points, degree 3: end multiplicity must be 4, sum must be 8.
            message { make(u = BsplineKnots(listOf(0.0, 1.0), listOf(3, 4))) } shouldContain "uKnots.multiplicities[0]"
            message { make(u = BsplineKnots(listOf(0.0, 1.0), listOf(4, 5))) } shouldContain "uKnots.multiplicities[1]"
            message { make(g = grid(5, 4), u = BsplineKnots(listOf(0.0, 0.5, 1.0), listOf(4, 4, 4))) } shouldContain
                "within 1..3"
            message { make(g = grid(5, 4), u = BsplineKnots(listOf(0.0, 0.5, 1.0), listOf(4, 2, 4))) } shouldContain
                "sum to 9"
            message { make(g = grid(5, 4), u = BsplineKnots(listOf(0.0, 0.5, 1.0), listOf(4, 0, 4))) } shouldContain
                "within 1..3"
            message { make(u = BsplineKnots(listOf(0.0, 1.0), listOf(4))) } shouldContain "as many entries"
            message { make(u = BsplineKnots(listOf(0.0), listOf(4))) } shouldContain "between 2"
        }

        "clampedUniform matches the validation and the expected values" {
            BsplineSurfaceValidation.clampedUniform(2, 1) shouldBe BsplineKnots(listOf(0.0, 1.0), listOf(2, 2))
            BsplineSurfaceValidation.clampedUniform(4, 3) shouldBe BsplineKnots(listOf(0.0, 1.0), listOf(4, 4))
            BsplineSurfaceValidation.clampedUniform(6, 2) shouldBe
                BsplineKnots(listOf(0.0, 0.25, 0.5, 0.75, 1.0), listOf(3, 1, 1, 1, 3))
            for (points in 2..12) {
                for (degree in 1 until minOf(points, 9)) {
                    val k = BsplineSurfaceValidation.clampedUniform(points, degree)
                    BsplineSurfaceValidation.validate(
                        grid(points, 2),
                        degree,
                        1,
                        null,
                        k,
                        null,
                    )
                    k.multiplicities.sum() shouldBe points + degree + 1
                }
            }
        }

        "a rebuild of an invalid patch feature fails with a rebuild error naming the rule" {
            val seq = FeatureSequence(listOf(BsplineSurfaceFeature(grid(4, 4), 9, 3)))
            val e = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(seq) }
            e.message!! shouldContain "degreeU"
        }
    })
