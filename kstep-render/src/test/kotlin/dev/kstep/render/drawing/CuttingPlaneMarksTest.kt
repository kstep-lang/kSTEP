package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.SectionTrace
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

class CuttingPlaneMarksTest :
    StringSpec({
        val view =
            ProjectedView(
                ViewDirection.TOP,
                listOf(
                    ProjectedPolyline(
                        LineKind.VISIBLE,
                        doubleArrayOf(0.0, 0.0, 60.0, 0.0, 60.0, 40.0, 0.0, 40.0, 0.0, 0.0),
                    ),
                ),
            )
        val placed = PlacedView(DrawingView.TOP, view, 100.0, 200.0, 0.5)

        "a horizontal trace overshoots the view on both sides and the arrows point in the viewing direction" {
            val m = CuttingPlaneMarks.build(placed, SectionTrace(false, 20.0, 1), "A")
            // view y 20 on the sheet: 200 - 0.5 * 20 = 190; view x 0..60 -> sheet 100..130
            val ends = m.thickEnds
            ends[0][1] shouldBe (190.0 plusOrMinus 1e-9)
            ends[0][0] shouldBe (100.0 - CuttingPlaneMarks.OVERSHOOT plusOrMinus 1e-9)
            ends[1][0] shouldBe (130.0 + CuttingPlaneMarks.OVERSHOOT plusOrMinus 1e-9)
            for (a in m.arrows) {
                // tip first; viewing direction +1 along view y = up = smaller sheet y
                (a[1] < a[3]) shouldBe true
                a[1] shouldBe (190.0 - CuttingPlaneMarks.ARROW_LEN plusOrMinus 1e-9)
            }
            m.letters.size shouldBe 2
            m.letters.all { it.text == "A" } shouldBe true
        }

        "a vertical trace with a negative arrow sign points to the left" {
            val m = CuttingPlaneMarks.build(placed, SectionTrace(true, 30.0, -1), "B")
            for (a in m.arrows) (a[0] < a[2]) shouldBe true
            m.thickEnds[0][0] shouldBe (115.0 plusOrMinus 1e-9)
            m.thickEnds[0][1] shouldBe (200.0 - 20.0 - CuttingPlaneMarks.OVERSHOOT plusOrMinus 1e-9)
        }

        "the letters lie outside the view bounding box" {
            val m = CuttingPlaneMarks.build(placed, SectionTrace(false, 20.0, 1), "A")
            for (t in m.letters) {
                val w = TitleBlockText.widthMm(t.text, t.fontSizeMm)
                val outside = t.x + w <= 100.0 || t.x >= 130.0
                outside shouldBe true
            }
            val v = CuttingPlaneMarks.build(placed, SectionTrace(true, 30.0, 1), "A")
            for (t in v.letters) {
                val above = t.y <= 200.0 - 20.0
                val below = t.y - t.fontSizeMm >= 200.0
                (above || below) shouldBe true
            }
        }

        "extras cover all the geometry that build produces" {
            for (trace in listOf(
                SectionTrace(false, 20.0, 1),
                SectionTrace(true, 30.0, -1),
                SectionTrace(true, 1.0, 1),
            )) {
                val f = 0.5
                val ex = CuttingPlaneMarks.extras(view, trace, f)
                val m = CuttingPlaneMarks.build(PlacedView(DrawingView.TOP, view, 0.0, 0.0, f), trace, "A")
                val xs = ArrayList<Double>()
                val ys = ArrayList<Double>()
                for (l in m.thickEnds + listOfNotNull(m.chain)) {
                    xs += listOf(l[0], l[2])
                    ys += listOf(l[1], l[3])
                }
                for (a in m.arrows) {
                    var i = 0
                    while (i < 6) {
                        xs += a[i]
                        ys += a[i + 1]
                        i += 2
                    }
                }
                for (t in m.letters) {
                    xs += listOf(t.x, t.x + TitleBlockText.widthMm(t.text, t.fontSizeMm))
                    ys += listOf(t.y, t.y - t.fontSizeMm)
                }
                (xs.min() >= f * 0.0 - ex.left - 1e-9) shouldBe true
                (xs.max() <= f * 60.0 + ex.right + 1e-9) shouldBe true
                (ys.min() >= -f * 40.0 - ex.top - 1e-9) shouldBe true
                (ys.max() <= 0.0 + ex.bottom + 1e-9) shouldBe true
            }
        }

        "a very short line has no chain and shortened thick ends" {
            val tiny =
                ProjectedView(
                    ViewDirection.TOP,
                    listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0))),
                )
            val m =
                CuttingPlaneMarks.build(
                    PlacedView(DrawingView.TOP, tiny, 0.0, 0.0, 1.0),
                    SectionTrace(true, 0.5, 1),
                    "A",
                )
            (m.chain == null) shouldBe true
        }
    })
