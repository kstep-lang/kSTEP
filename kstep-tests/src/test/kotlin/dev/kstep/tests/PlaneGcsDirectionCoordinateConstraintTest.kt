package dev.kstep.tests

import dev.kstep.constraints.CoordinateXConstraint
import dev.kstep.constraints.CoordinateYConstraint
import dev.kstep.constraints.DistanceConstraint
import dev.kstep.constraints.HorizontalConstraint
import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.constraints.PlaneGcsUnavailableException
import dev.kstep.constraints.PointToPointAngleConstraint
import dev.kstep.constraints.SketchPoint
import dev.kstep.constraints.SolveStatus
import dev.kstep.constraints.VerticalConstraint
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

/** Welle G6 (ADR-0113): P2PAngle (direction) and CoordinateX/Y through the real PlaneGCS bridge. */
class PlaneGcsDirectionCoordinateConstraintTest :
    StringSpec({
        val available = PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val tol = 1e-7

        fun direction(degrees: Double) =
            PlaneGcsSolver.solve(
                listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(5.0, 5.0)),
                listOf(DistanceConstraint(0, 1, 10.0), PointToPointAngleConstraint(0, 1, Math.toRadians(degrees))),
            )

        "a direction places the point on the right ray for 30, -30, 150 and 180 degrees".config(enabled = available) {
            val s = 10.0 * Math.sqrt(3.0) / 2.0
            direction(30.0).points[1].let {
                it.x shouldBe (s plusOrMinus tol)
                it.y shouldBe (5.0 plusOrMinus tol)
            }
            direction(-30.0).points[1].let {
                it.x shouldBe (s plusOrMinus tol)
                it.y shouldBe (-5.0 plusOrMinus tol)
            }
            direction(150.0).points[1].let {
                it.x shouldBe (-s plusOrMinus tol)
                it.y shouldBe (5.0 plusOrMinus tol)
            }
            direction(180.0).points[1].let {
                it.x shouldBe (-10.0 plusOrMinus tol)
                it.y shouldBe (0.0 plusOrMinus tol)
            }
        }

        "the boundary values pi, -pi and 1e9 are accepted".config(enabled = available) {
            for (rad in listOf(Math.PI, -Math.PI)) {
                PlaneGcsSolver
                    .solve(
                        listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(5.0, 5.0)),
                        listOf(DistanceConstraint(0, 1, 10.0), PointToPointAngleConstraint(0, 1, rad)),
                    ).points[1]
                    .x shouldBe (-10.0 plusOrMinus tol)
            }
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(0.0, 0.0)),
                    listOf(CoordinateXConstraint(0, 1e9), CoordinateYConstraint(0, -1e9)),
                )
            r.points[0].x shouldBe (1e9 plusOrMinus 1e-3)
        }

        "a start on the opposite side still converges to the requested direction".config(enabled = available) {
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(-5.0, -5.0)),
                    listOf(DistanceConstraint(0, 1, 10.0), PointToPointAngleConstraint(0, 1, Math.toRadians(30.0))),
                )
            r.points[1].x shouldBe (10.0 * Math.sqrt(3.0) / 2.0 plusOrMinus tol)
            r.points[1].y shouldBe (5.0 plusOrMinus tol)
        }

        "coordinateX and coordinateY place a free point, also from a distant start".config(enabled = available) {
            for (start in listOf(0.0, 1e6)) {
                val r =
                    PlaneGcsSolver.solve(
                        listOf(SketchPoint(start, start)),
                        listOf(CoordinateXConstraint(0, 7.0), CoordinateYConstraint(0, -3.0)),
                    )
                r.points[0].x shouldBe (7.0 plusOrMinus tol)
                r.points[0].y shouldBe (-3.0 plusOrMinus tol)
            }
        }

        "a point from coordinates, a direction and a distance combine".config(enabled = available) {
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(2.0, 1.0, fixed = true), SketchPoint(5.0, 3.0)),
                    listOf(
                        PointToPointAngleConstraint(0, 1, Math.toRadians(45.0)),
                        DistanceConstraint(0, 1, Math.sqrt(2.0) * 4.0),
                    ),
                )
            r.points[1].x shouldBe (6.0 plusOrMinus tol)
            r.points[1].y shouldBe (5.0 plusOrMinus tol)
        }

        // Measured behaviour of the raw layer (ADR-0113, Measurements S4); the sketch layer is the diagnosis.
        "the same coordinate twice converges".config(enabled = available) {
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(0.0, 0.0)),
                    listOf(CoordinateXConstraint(0, 5.0), CoordinateXConstraint(0, 5.0)),
                )
            r.status shouldBe SolveStatus.CONVERGED
            r.points[0].x shouldBe (5.0 plusOrMinus tol)
        }

        "contradicting coordinates fail".config(enabled = available) {
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(0.0, 0.0)),
                    listOf(CoordinateXConstraint(0, 5.0), CoordinateXConstraint(0, 7.0)),
                )
            r.status shouldBe SolveStatus.FAILED
        }

        "a constraint system on fixed points only has no unknowns and is rejected".config(enabled = available) {
            shouldThrow<IllegalArgumentException> {
                PlaneGcsSolver.solve(listOf(SketchPoint(5.0, 0.0, fixed = true)), listOf(CoordinateXConstraint(0, 5.0)))
            }
        }

        "a direction of 0 together with horizontal is accepted by the raw solver".config(enabled = available) {
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(5.0, 1.0)),
                    listOf(PointToPointAngleConstraint(0, 1, 0.0), HorizontalConstraint(0, 1)),
                )
            r.status shouldBe SolveStatus.SUCCESS
            r.points[1].y shouldBe (0.0 plusOrMinus tol)
        }

        "a direction of 0 together with vertical collapses the point onto the origin (silent success)".config(
            enabled = available,
        ) {
            val r =
                PlaneGcsSolver.solve(
                    listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(5.0, 1.0)),
                    listOf(PointToPointAngleConstraint(0, 1, 0.0), VerticalConstraint(0, 1)),
                )
            // documented hazard: PlaneGCS reports success although the points collapsed; the sketch layer catches it
            r.points[1].x shouldBe (0.0 plusOrMinus 1e-6)
            r.points[1].y shouldBe (0.0 plusOrMinus 1e-6)
        }

        "direction and coordinate solving fails predictably when the native bridge is unavailable".config(
            enabled = !available,
        ) {
            shouldThrow<PlaneGcsUnavailableException> {
                PlaneGcsSolver.solve(listOf(SketchPoint(0.0, 0.0)), listOf(CoordinateXConstraint(0, 1.0)))
            }
        }
    })
