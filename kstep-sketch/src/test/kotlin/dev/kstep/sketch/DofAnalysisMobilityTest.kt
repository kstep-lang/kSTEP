package dev.kstep.sketch

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs

class DofAnalysisMobilityTest :
    StringSpec({
        fun mobilityOf(
            s: Sketch,
            ref: SketchPointRef,
            coords: DoubleArray,
        ): PointMobility = s.mobilityAt(coords, ref.index)

        "a free point has rank 2" {
            lateinit var p: SketchPointRef
            val s = sketch { p = point(1.0, 2.0) }
            mobilityOf(s, p, doubleArrayOf(1.0, 2.0)).rank shouldBe 2
        }

        "a fixed point has rank 0" {
            lateinit var p: SketchPointRef
            val s = sketch { p = point(1.0, 2.0, fixed = true) }
            mobilityOf(s, p, doubleArrayOf(1.0, 2.0)).rank shouldBe 0
        }

        "a point held by both coordinates has rank 0" {
            lateinit var p: SketchPointRef
            val s =
                sketch {
                    p = point(1.0, 2.0)
                    coordinateX(p, 1.0)
                    coordinateY(p, 2.0)
                }
            mobilityOf(s, p, doubleArrayOf(1.0, 2.0)).rank shouldBe 0
        }

        "a point on a horizontal line slides along x" {
            lateinit var p: SketchPointRef
            val s =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    val b = point(10.0, 0.0, fixed = true)
                    p = point(4.0, 0.0)
                    horizontal(a, p)
                    line(a, b)
                }
            val m = mobilityOf(s, p, doubleArrayOf(0.0, 0.0, 10.0, 0.0, 4.0, 0.0))
            m.rank shouldBe 1
            abs(m.dx) shouldBe (1.0 plusOrMinus 1e-9)
            abs(m.dy) shouldBe (0.0 plusOrMinus 1e-9)
        }

        "a point on a circle slides perpendicular to the radius" {
            lateinit var p: SketchPointRef
            val s =
                sketch {
                    val c = point(0.0, 0.0, fixed = true)
                    val a = point(-5.0, 0.0, fixed = true)
                    p = point(3.0, 4.0)
                    arc(c, a, p, 5.0)
                }
            val m = mobilityOf(s, p, doubleArrayOf(0.0, 0.0, -5.0, 0.0, 3.0, 4.0, 5.0))
            m.rank shouldBe 1
            // Tangent direction at (3,4) is (-4,3)/5 up to sign.
            abs(m.dx) shouldBe (0.8 plusOrMinus 1e-9)
            abs(m.dy) shouldBe (0.6 plusOrMinus 1e-9)
            (m.dx * m.dy < 0.0) shouldBe true
        }

        "a point of a fully dimensioned rectangle has rank 0, a corner of an undimensioned one rank 2" {
            lateinit var full: SketchPointRef
            val s = sketch { full = rectangle(0.0, 0.0, 10.0, 5.0).topRight }
            mobilityOf(s, full, doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 5.0, 0.0, 5.0)).rank shouldBe 0
            lateinit var corner: SketchPointRef
            val loose =
                sketch {
                    val p0 = point(0.0, 0.0, fixed = true)
                    val p1 = point(10.0, 0.0)
                    corner = point(10.0, 5.0)
                    val p3 = point(0.0, 5.0)
                    horizontal(p0, p1)
                    vertical(p1, corner)
                    horizontal(corner, p3)
                    vertical(p3, p0)
                }
            mobilityOf(loose, corner, doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 5.0, 0.0, 5.0)).rank shouldBe 2
        }

        "a radius that is free does not change the rank of a centre held by coordinates" {
            lateinit var c: SketchPointRef
            val s =
                sketch {
                    c = point(2.0, 3.0)
                    coordinateX(c, 2.0)
                    circle(c, 4.0, fixedRadius = false)
                }
            val m = mobilityOf(s, c, doubleArrayOf(2.0, 3.0, 4.0))
            m.rank shouldBe 1
            abs(m.dy) shouldBe (1.0 plusOrMinus 1e-9)
        }
    })
