package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import java.util.Locale

/** ADR-0172: geometry, footprint and number format of the overall dimensions. */
class OverallDimensionsTest :
    StringSpec({
        fun rect(
            w: Double,
            h: Double,
            x0: Double = 0.0,
            y0: Double = 0.0,
        ) = ProjectedView(
            ViewDirection.FRONT,
            listOf(
                ProjectedPolyline(
                    LineKind.VISIBLE,
                    doubleArrayOf(x0, y0, x0 + w, y0, x0 + w, y0 + h, x0, y0 + h, x0, y0),
                ),
            ),
        )

        fun placed(
            p: ProjectedView,
            f: Double,
            ox: Double = 50.0,
            oy: Double = 100.0,
        ) = PlacedView(DrawingView.FRONT, p, ox, oy, f)

        val eps = 1e-9

        "horizontal dimension at 1:1: extension lines, dimension line, arrows and text" {
            val d = OverallDimensions.build(placed(rect(100.0, 60.0), 1.0)).first { it.horizontal }
            d.valueMm shouldBe 100.0
            d.text.text shouldBe "100"
            // bbox bottom at sheet y = 100, x from 50 to 150
            d.dimensionLine.toList() shouldBe listOf(50.0, 110.0, 150.0, 110.0)
            d.extensionLines[0].toList() shouldBe listOf(50.0, 101.0, 50.0, 112.0)
            d.extensionLines[1].toList() shouldBe listOf(150.0, 101.0, 150.0, 112.0)
            d.arrows[0].toList() shouldBe listOf(50.0, 110.0, 53.0, 110.5, 53.0, 109.5)
            d.arrows[1].toList() shouldBe listOf(150.0, 110.0, 147.0, 109.5, 147.0, 110.5)
            d.text.y shouldBe (109.0 plusOrMinus eps)
            d.text.rotationDeg shouldBe 0.0
            val tw = TitleBlockText.widthMm("100", 3.5)
            d.text.x shouldBe (100.0 - tw / 2 plusOrMinus eps)
        }

        "scale changes the geometry but not the value text" {
            val a = OverallDimensions.build(placed(rect(100.0, 60.0), 1.0))
            val b = OverallDimensions.build(placed(rect(100.0, 60.0), 0.5))
            a.map { it.text.text } shouldBe b.map { it.text.text }
            val bh = b.first { it.horizontal }
            bh.dimensionLine[0] shouldBe 50.0
            bh.dimensionLine[2] shouldBe 100.0
            bh.valueMm shouldBe 100.0
        }

        "vertical dimension: line right of the view, text rotated -90 left of the line" {
            val d = OverallDimensions.build(placed(rect(100.0, 60.0), 1.0)).first { !it.horizontal }
            d.text.text shouldBe "60"
            // bbox right = 150, line at 160, y from 100-60=40 to 100
            d.dimensionLine.toList() shouldBe listOf(160.0, 40.0, 160.0, 100.0)
            d.extensionLines[0].toList() shouldBe listOf(151.0, 40.0, 162.0, 40.0)
            d.extensionLines[1].toList() shouldBe listOf(151.0, 100.0, 162.0, 100.0)
            d.text.rotationDeg shouldBe -90.0
            d.text.x shouldBe 159.0
            val tw = TitleBlockText.widthMm("60", 3.5)
            d.text.y shouldBe (70.0 + tw / 2 plusOrMinus eps)
        }

        "footprint equals the bounds of the built geometry" {
            for (f in listOf(1.0, 0.5, 0.2)) {
                for (size in listOf(100.0 to 60.0, 3.0 to 4.0, 30.0 to 2.0)) {
                    val p = rect(size.first, size.second, 5.0, -7.0)
                    val e = OverallDimensions.extras(p, f)
                    val dims = OverallDimensions.build(placed(p, f, 0.0, 0.0))
                    val bx1 = f * p.minX
                    val bx2 = f * p.maxX
                    val byTop = -f * p.maxY
                    val byBot = -f * p.minY
                    var minX = bx1
                    var maxX = bx2
                    var minY = byTop
                    var maxY = byBot
                    for (d in dims) {
                        for (l in d.extensionLines + listOf(d.dimensionLine)) {
                            minX = minOf(minX, l[0], l[2])
                            maxX = maxOf(maxX, l[0], l[2])
                            minY = minOf(minY, l[1], l[3])
                            maxY = maxOf(maxY, l[1], l[3])
                        }
                        for (a in d.arrows) {
                            for (i in a.indices step 2) {
                                minX = minOf(minX, a[i])
                                maxX = maxOf(maxX, a[i])
                                minY = minOf(minY, a[i + 1])
                                maxY = maxOf(maxY, a[i + 1])
                            }
                        }
                    }
                    (e.left >= bx1 - minX - 1e-9) shouldBe true
                    (e.right >= maxX - bx2 - 1e-9) shouldBe true
                    (e.bottom >= maxY - byBot - 1e-9) shouldBe true
                    (e.top >= byTop - minY - 1e-9) shouldBe true
                    listOf(e.left, e.right, e.bottom, e.top).all { it >= 0.0 } shouldBe true
                }
            }
        }

        "footprint of a normal view is exact: 12 mm right and below, nothing left or above" {
            val e = OverallDimensions.extras(rect(100.0, 60.0), 1.0)
            e.left shouldBe (0.0 plusOrMinus eps)
            e.top shouldBe (0.0 plusOrMinus eps)
            e.right shouldBe (12.0 plusOrMinus eps)
            e.bottom shouldBe (12.0 plusOrMinus eps)
        }

        "narrow view: arrows outside pointing inward, text outside" {
            val d = OverallDimensions.build(placed(rect(2.0, 60.0), 1.0)).first { it.horizontal }
            // arrow tips stay on the extension lines (x = 50 and 52); bodies lie outside the interval
            d.arrows[0][0] shouldBe 50.0
            d.arrows[0][2] shouldBe 47.0
            d.arrows[1][0] shouldBe 52.0
            d.arrows[1][2] shouldBe 55.0
            d.dimensionLine[0] shouldBe 46.0
            d.dimensionLine[2] shouldBe 56.0
            (d.text.x > 56.0) shouldBe true
            val e = OverallDimensions.extras(rect(2.0, 60.0), 1.0)
            ((e.left >= 4.0)) shouldBe true
        }

        "zero extent in x, in y and in both is omitted with a warning, never an exception" {
            val xs = ArrayList<String>()
            val onlyH =
                ProjectedView(
                    ViewDirection.FRONT,
                    listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 50.0, 0.0))),
                )
            OverallDimensions.build(placed(onlyH, 1.0), xs).map { it.horizontal } shouldBe listOf(true)
            xs shouldBe listOf("view front: vertical extent is zero; dimension omitted")
            val onlyV =
                ProjectedView(
                    ViewDirection.FRONT,
                    listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 0.0, 40.0))),
                )
            val ys = ArrayList<String>()
            OverallDimensions.build(placed(onlyV, 1.0), ys).map { it.horizontal } shouldBe listOf(false)
            ys shouldBe listOf("view front: horizontal extent is zero; dimension omitted")
            val dot =
                ProjectedView(
                    ViewDirection.FRONT,
                    listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(1.0, 1.0, 1.0, 1.0))),
                )
            val zs = ArrayList<String>()
            OverallDimensions.build(placed(dot, 1.0), zs) shouldBe emptyList()
            zs.size shouldBe 2
            OverallDimensions.extras(dot, 1.0) shouldBe DimensionExtras.NONE
        }

        "huge extent still builds" {
            val d = OverallDimensions.build(placed(rect(1e7, 1e7), 1e-6))
            d.size shouldBe 2
            d[0].text.text shouldBe "10000000"
        }

        "number format" {
            DimensionFormat.value(12.5) shouldBe "12.5"
            DimensionFormat.value(12.50) shouldBe "12.5"
            DimensionFormat.value(100.0) shouldBe "100"
            DimensionFormat.value(3.0) shouldBe "3"
            DimensionFormat.value(0.004) shouldBe "0"
            DimensionFormat.value(0.005) shouldBe "0.01"
            DimensionFormat.value(1e7) shouldBe "10000000"
            DimensionFormat.value(-0.0) shouldBe "0"
            DimensionFormat.value(-0.001) shouldBe "0"
            DimensionFormat.value(10.0) shouldBe "10"
            DimensionFormat.value(0.1 + 0.2) shouldBe "0.3"
        }

        "number format ignores the default locale" {
            val old = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                DimensionFormat.value(12.5) shouldBe "12.5"
                DimensionFormat.value(1234567.891) shouldBe "1234567.89"
            } finally {
                Locale.setDefault(old)
            }
        }
    })
