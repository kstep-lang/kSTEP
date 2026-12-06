package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.sketch.SketchErrorKind
import dev.kstep.sketch.SketchException
import dev.kstep.sketch.SketchPointRef
import dev.kstep.sketch.SketchSolverUnavailableException
import dev.kstep.sketch.sketch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Welle G6 (ADR-0113): `angle(a, b, degrees)` and `coordinateX/Y` through `sketch { }`; PlaneGCS only. */
class PlaneGcsSketchDirectionCoordinateTest :
    StringSpec({
        val available = PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val tol = 1e-7

        "a triangle placed by coordinates, directions and distances is fully constrained".config(enabled = available) {
            lateinit var a: SketchPointRef
            lateinit var b: SketchPointRef
            lateinit var c: SketchPointRef
            val solved =
                sketch {
                    a = point(1.0, 1.0)
                    b = point(30.0, 2.0)
                    c = point(9.0, 15.0)
                    coordinateX(a, 0.0)
                    coordinateY(a, 0.0)
                    angle(a, b, 0.0)
                    distance(a, b, 40.0)
                    angle(a, c, 60.0)
                    distance(a, c, 20.0)
                    line(a, b)
                    line(b, c)
                    line(c, a)
                }.solve()
            solved.degreesOfFreedom shouldBe 0
            solved.point(a).x shouldBe (0.0 plusOrMinus tol)
            solved.point(a).y shouldBe (0.0 plusOrMinus tol)
            solved.point(b).x shouldBe (40.0 plusOrMinus tol)
            solved.point(b).y shouldBe (0.0 plusOrMinus tol)
            solved.point(c).x shouldBe (10.0 plusOrMinus tol)
            solved.point(c).y shouldBe (17.320508075688775 plusOrMinus tol)
        }

        "the line overload fixes a direction: 90 degrees points straight up".config(enabled = available) {
            lateinit var b: SketchPointRef
            val solved =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    b = point(2.0, 3.0)
                    val l = line(a, b)
                    angle(l, 90.0)
                    length(l, 10.0)
                }.solve()
            solved.point(b).x shouldBe (0.0 plusOrMinus tol)
            solved.point(b).y shouldBe (10.0 plusOrMinus tol)
        }

        "a half-constrained sketch reports one degree of freedom when full constraint is not required".config(
            enabled = available,
        ) {
            val solved =
                sketch {
                    val p = point(1.0, 1.0)
                    coordinateX(p, 4.0)
                }.solve(requireFullyConstrained = false)
            solved.degreesOfFreedom shouldBe 1
        }

        "contradicting coordinates are over-constrained and name the second constraint".config(enabled = available) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val p = point(1.0, 1.0)
                        coordinateX(p, 5.0)
                        coordinateX(p, 7.0)
                        coordinateY(p, 0.0)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.OVER_CONSTRAINED
            e.details.single() shouldContain "coordinateX"
            e.details.single() shouldContain "7.0"
        }

        "a coordinate on a fixed point is over-constrained and says the point is fixed".config(enabled = available) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val p = point(1.0, 1.0, fixed = true)
                        coordinateX(p, 1.0)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.OVER_CONSTRAINED
            e.details.single() shouldContain "(point is fixed)"
        }

        "a direction of 0 together with horizontal is over-constrained".config(enabled = available) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val b = point(5.0, 0.0)
                        angle(a, b, 0.0)
                        horizontal(a, b)
                        distance(a, b, 5.0)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.OVER_CONSTRAINED
        }

        "a direction of 0 together with vertical is caught after solving, not a silent collapse".config(
            enabled = available,
        ) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val b = point(5.0, 1.0)
                        angle(a, b, 0.0)
                        vertical(a, b)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.SOLVER_FAILED
        }

        "a contradicting direction pair is still caught at large coordinates".config(enabled = available) {
            val base = 9.0e6
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(base, base, fixed = true)
                        val b = point(base + 5.0, base + 1.0)
                        angle(a, b, 0.0)
                        vertical(a, b)
                    }.solve(requireFullyConstrained = false)
                }
            e.kind shouldBe SketchErrorKind.SOLVER_FAILED
        }

        "coincident points with a direction are over-constrained before the solver runs".config(enabled = available) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val b = point(5.0, 3.0)
                        coincident(a, b)
                        angle(a, b, 30.0)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.OVER_CONSTRAINED
        }

        "an under-constrained sketch with a direction names the free point".config(enabled = available) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val b = point(5.0, 3.0, name = "tip")
                        angle(a, b, 30.0)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.UNDER_CONSTRAINED
            e.details shouldBe listOf("tip")
        }

        "solving fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<SketchSolverUnavailableException> {
                sketch {
                    val p = point(1.0, 1.0)
                    coordinateX(p, 5.0)
                    coordinateY(p, 5.0)
                }.solve()
            }
        }
    })
