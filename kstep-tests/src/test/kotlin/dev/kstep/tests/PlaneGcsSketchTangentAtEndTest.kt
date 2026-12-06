package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.sketch.SketchErrorKind
import dev.kstep.sketch.SketchException
import dev.kstep.sketch.SketchPointRef
import dev.kstep.sketch.sketch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

/** Welle G7 (ADR-0114): `tangentAtEnd(line, arc)` and `tangentAtEnd(arcA, arcB)` through `sketch { }`; PlaneGCS only. */
class PlaneGcsSketchTangentAtEndTest :
    StringSpec({
        val available = PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val tol = 1e-4

        fun near(
            actual: Double,
            expected: Double,
        ) = actual shouldBe (expected plusOrMinus tol)

        "a horizontal line meets an arc tangentially: the centre lands directly above the shared point".config(
            enabled = available,
        ) {
            lateinit var p: SketchPointRef
            lateinit var c: SketchPointRef
            lateinit var e: SketchPointRef
            val solved =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    p = point(9.0, 1.0)
                    c = point(9.0, 6.0)
                    e = point(13.5, 8.0)
                    val l = line(a, p)
                    horizontal(a, p)
                    distance(a, p, 10.0)
                    val arc = arc(c, p, e, 5.0)
                    tangentAtEnd(l, arc)
                    coordinateX(e, 15.0)
                }.solve()
            solved.degreesOfFreedom shouldBe 0
            near(solved.point(p).x, 10.0)
            near(solved.point(p).y, 0.0)
            near(solved.point(c).x, 10.0)
            near(solved.point(c).y, 5.0)
            near(solved.point(e).x, 15.0)
            near(solved.point(e).y, 5.0)
        }

        "the start values choose the side: a centre starting below lands below, with a clockwise arc".config(
            enabled = available,
        ) {
            lateinit var c: SketchPointRef
            lateinit var e: SketchPointRef
            val solved =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    val p = point(9.0, -1.0)
                    c = point(9.0, -6.0)
                    e = point(13.5, -8.0)
                    val l = line(a, p)
                    horizontal(a, p)
                    distance(a, p, 10.0)
                    val arc = arc(c, p, e, 5.0, ccw = false)
                    tangentAtEnd(l, arc)
                    coordinateX(e, 15.0)
                }.solve()
            near(solved.point(c).x, 10.0)
            near(solved.point(c).y, -5.0)
            near(solved.point(e).y, -5.0)
        }

        "a vertical line and an arc that ends at the shared point".config(enabled = available) {
            lateinit var c: SketchPointRef
            lateinit var s: SketchPointRef
            val solved =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    val p = point(1.0, 9.0)
                    c = point(6.0, 9.0)
                    s = point(6.5, 13.5)
                    val l = line(a, p)
                    vertical(a, p)
                    distance(a, p, 10.0)
                    val arc = arc(c, s, p, 5.0)
                    tangentAtEnd(l, arc)
                    coordinateY(s, 15.0)
                }.solve()
            near(solved.point(c).x, 5.0)
            near(solved.point(c).y, 10.0)
            near(solved.point(s).x, 5.0)
            near(solved.point(s).y, 15.0)
        }

        "two arcs touch externally at their shared end point".config(enabled = available) {
            lateinit var p: SketchPointRef
            lateinit var c2: SketchPointRef
            val solved =
                sketch {
                    val c1 = point(0.0, 0.0, fixed = true)
                    p = point(3.0, 0.3)
                    val s1 = point(0.2, 3.2)
                    c2 = point(7.0, 0.5)
                    val e2 = point(8.0, -3.0)
                    val a1 = arc(c1, s1, p, 3.0)
                    val a2 = arc(c2, p, e2, 5.0)
                    tangentAtEnd(a1, a2)
                    coordinateX(s1, 0.0)
                    coordinateX(e2, 8.0)
                    coordinateY(p, 0.0)
                }.solve()
            near(solved.point(p).x, 3.0)
            near(solved.point(p).y, 0.0)
            near(solved.point(c2).x, 8.0)
            near(solved.point(c2).y, 0.0)
        }

        "two arcs touch internally when the second centre starts on the same side".config(enabled = available) {
            lateinit var p: SketchPointRef
            lateinit var c2: SketchPointRef
            val solved =
                sketch {
                    val c1 = point(0.0, 0.0, fixed = true)
                    p = point(4.8, 1.0)
                    val s1 = point(0.2, 5.0)
                    c2 = point(2.8, 0.2)
                    val e2 = point(3.0, 2.0)
                    val a1 = arc(c1, s1, p, 5.0)
                    val a2 = arc(c2, p, e2, 2.0)
                    tangentAtEnd(a1, a2)
                    coordinateX(s1, 0.0)
                    coordinateY(p, 0.0)
                    coordinateX(e2, 3.0)
                }.solve()
            near(solved.point(p).x, 5.0)
            near(solved.point(c2).x, 3.0)
            near(solved.point(c2).y, 0.0)
        }

        "a rounded rectangle is fully constrained and lands on hand-computed coordinates".config(enabled = available) {
            lateinit var c1: SketchPointRef
            lateinit var c2: SketchPointRef
            lateinit var c3: SketchPointRef
            lateinit var c4: SketchPointRef
            lateinit var b2: SketchPointRef
            val solved =
                sketch {
                    val b1 = point(2.3, 0.2)
                    b2 = point(17.6, -0.1)
                    val r1 = point(20.2, 2.1)
                    val r2 = point(19.8, 7.9)
                    val t1 = point(18.1, 10.2)
                    val t2 = point(1.9, 9.8)
                    val l1 = point(-0.2, 8.1)
                    val l2 = point(0.1, 1.8)
                    c1 = point(18.0, 2.0)
                    c2 = point(18.0, 8.0)
                    c3 = point(2.0, 8.0)
                    c4 = point(2.0, 2.0)
                    val bottom = line(b1, b2)
                    val right = line(r1, r2)
                    val top = line(t1, t2)
                    val left = line(l1, l2)
                    val br = arc(c1, b2, r1, 2.0)
                    val tr = arc(c2, r2, t1, 2.0)
                    val tl = arc(c3, t2, l1, 2.0)
                    val bl = arc(c4, l2, b1, 2.0)
                    horizontal(b1, b2)
                    vertical(r1, r2)
                    horizontal(t1, t2)
                    vertical(l1, l2)
                    tangentAtEnd(bottom, br)
                    tangentAtEnd(right, br)
                    tangentAtEnd(right, tr)
                    tangentAtEnd(top, tr)
                    tangentAtEnd(top, tl)
                    tangentAtEnd(left, tl)
                    tangentAtEnd(left, bl)
                    tangentAtEnd(bottom, bl)
                    coordinateY(b1, 0.0)
                    coordinateX(l1, 0.0)
                    coordinateX(r1, 20.0)
                    coordinateY(t1, 10.0)
                }.solve()
            solved.degreesOfFreedom shouldBe 0
            near(solved.point(c1).x, 18.0)
            near(solved.point(c1).y, 2.0)
            near(solved.point(c2).x, 18.0)
            near(solved.point(c2).y, 8.0)
            near(solved.point(c3).x, 2.0)
            near(solved.point(c3).y, 8.0)
            near(solved.point(c4).x, 2.0)
            near(solved.point(c4).y, 2.0)
            near(solved.point(b2).x, 18.0)
            near(solved.point(b2).y, 0.0)
        }

        "tangentAtEnd plus an explicit perpendicular on the same legs is reported as over-constrained".config(
            enabled = available,
        ) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val p = point(9.0, 1.0)
                        val c = point(9.0, 6.0)
                        val en = point(14.0, 6.0)
                        val l = line(a, p)
                        horizontal(a, p)
                        distance(a, p, 10.0)
                        val arc = arc(c, p, en, 5.0)
                        val radius = line(c, p, construction = true)
                        tangentAtEnd(l, arc)
                        perpendicular(radius, l)
                        coordinateX(en, 15.0)
                    }.solve()
                }
            e.kind shouldBe SketchErrorKind.OVER_CONSTRAINED
        }

        "a contradiction with an angle is never reported as success".config(enabled = available) {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val p = point(9.0, 1.0)
                        val c = point(9.0, 6.0)
                        val en = point(14.0, 6.0)
                        val l = line(a, p)
                        horizontal(a, p)
                        distance(a, p, 10.0)
                        val arc = arc(c, p, en, 5.0)
                        tangentAtEnd(l, arc)
                        coordinateX(en, 15.0)
                        coordinateY(c, 3.0)
                    }.solve()
                }
            (e.kind == SketchErrorKind.SOLVER_FAILED || e.kind == SketchErrorKind.OVER_CONSTRAINED) shouldBe true
        }

        "hostile start coordinates are rejected before the native solver".config(enabled = available) {
            for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, 1e300)) {
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0, fixed = true)
                        val p = point(9.0, 1.0)
                        val c = point(9.0, bad)
                        val en = point(14.0, 6.0)
                        tangentAtEnd(line(a, p), arc(c, p, en, 5.0))
                    }.solve(requireFullyConstrained = false)
                }.kind shouldBe SketchErrorKind.INVALID_INPUT
            }
        }

        "a centre starting on the shared point is rejected as INVALID_INPUT".config(enabled = available) {
            shouldThrow<SketchException> {
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    val p = point(10.0, 0.0)
                    val c = point(10.0, 0.0)
                    val en = point(14.0, 6.0)
                    tangentAtEnd(line(a, p), arc(c, p, en, 5.0))
                }.solve(requireFullyConstrained = false)
            }.kind shouldBe SketchErrorKind.INVALID_INPUT
        }
    })
