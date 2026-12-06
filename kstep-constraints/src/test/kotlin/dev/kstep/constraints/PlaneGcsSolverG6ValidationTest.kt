package dev.kstep.constraints

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec

/** Welle G6 (ADR-0113): input validation of the direction and coordinate constraints. Runs before any native call. */
class PlaneGcsSolverG6ValidationTest :
    StringSpec({
        val pts = listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(5.0, 5.0))

        fun rejects(c: SketchConstraint) {
            shouldThrow<IllegalArgumentException> { PlaneGcsSolver.solve(pts, listOf(c)) }
        }

        "a direction needs in-range, different points" {
            rejects(PointToPointAngleConstraint(0, 2, 0.5))
            rejects(PointToPointAngleConstraint(-1, 1, 0.5))
            rejects(PointToPointAngleConstraint(1, 1, 0.5))
        }

        "a direction needs different start coordinates" {
            val same = listOf(SketchPoint(1.0, 1.0, fixed = true), SketchPoint(1.0, 1.0))
            shouldThrow<IllegalArgumentException> {
                PlaneGcsSolver.solve(same, listOf(PointToPointAngleConstraint(0, 1, 0.5)))
            }
        }

        "a direction angle must be finite and within [-pi, pi]" {
            rejects(PointToPointAngleConstraint(0, 1, Double.NaN))
            rejects(PointToPointAngleConstraint(0, 1, Double.POSITIVE_INFINITY))
            rejects(PointToPointAngleConstraint(0, 1, Double.NEGATIVE_INFINITY))
            rejects(PointToPointAngleConstraint(0, 1, Math.PI + 1e-12))
            rejects(PointToPointAngleConstraint(0, 1, -Math.PI - 1e-12))
        }

        "a coordinate constraint needs an in-range point and a finite bounded value" {
            rejects(CoordinateXConstraint(2, 1.0))
            rejects(CoordinateYConstraint(-1, 1.0))
            rejects(CoordinateXConstraint(1, Double.NaN))
            rejects(CoordinateYConstraint(1, Double.POSITIVE_INFINITY))
            rejects(CoordinateXConstraint(1, 1e9 + 1))
            rejects(CoordinateYConstraint(1, -1e9 - 1))
        }
    })
