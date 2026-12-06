package dev.kstep.sketch

import dev.kstep.geometry.ProfilePoint
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * Sketches whose points are all fixed solve without the native PlaneGCS bridge. Arcs (which need a solve) are covered in
 * kstep-tests, `SketchAp242ExportOcctTest`.
 */
class SolvedSketchCurvesTest :
    StringSpec({
        "lines come in builder order with their solved coordinates" {
            val curves =
                sketch {
                    val p =
                        listOf(
                            point(0.0, 0.0, true),
                            point(20.0, 0.0, true),
                            point(20.0, 10.0, true),
                            point(0.0, 10.0, true),
                        )
                    p.indices.forEach { line(p[it], p[(it + 1) % 4]) }
                }.solve().curves()
            curves.size shouldBe 4
            curves[0] shouldBe SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(20.0, 0.0))
            curves[2] shouldBe SketchCurve.Line(ProfilePoint(20.0, 10.0), ProfilePoint(0.0, 10.0))
        }

        "construction lines are left out" {
            val curves =
                sketch {
                    val a = point(0.0, 0.0, true)
                    val b = point(5.0, 0.0, true)
                    val c = point(5.0, 5.0, true)
                    line(a, b)
                    line(b, c, construction = true)
                }.solve().curves()
            curves.size shouldBe 1
            curves.single().shouldBeInstanceOf<SketchCurve.Line>()
        }

        "lines are listed before circles, whatever the creation order" {
            val curves =
                sketch {
                    val c1 = point(0.0, 0.0, true)
                    circle(c1, 3.0)
                    val s = point(10.0, 0.0, true)
                    val e = point(0.0, 10.0, true)
                    line(s, e)
                }.solve().curves()
            curves.map { it::class.simpleName } shouldBe listOf("Line", "Circle")
            (curves[1] as SketchCurve.Circle).radius shouldBe 3.0
            (curves[1] as SketchCurve.Circle).center shouldBe ProfilePoint(0.0, 0.0)
        }

        "the result is a snapshot, independent per call" {
            val solved =
                sketch {
                    val a = point(0.0, 0.0, true)
                    val b = point(1.0, 0.0, true)
                    line(a, b)
                }.solve()
            val first = solved.curves()
            val second = solved.curves()
            (first === second) shouldBe false
            first shouldBe second
        }
    })
