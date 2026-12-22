package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingScale
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** ADR-0172: dimensions are reserved in the layout, so footprints, dimensions and the title block never overlap. */
class DrawingLayoutDimensionsTest :
    StringSpec({
        fun box(
            d: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            d,
            listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0))),
        )

        fun views(
            four: Boolean,
            w: Double = 100.0,
        ) = buildMap {
            put(DrawingView.FRONT, box(ViewDirection.FRONT, w, 60.0))
            put(DrawingView.TOP, box(ViewDirection.TOP, w, 40.0))
            put(DrawingView.SIDE, box(ViewDirection.LEFT, 40.0, 60.0))
            if (four) put(DrawingView.ISOMETRIC, box(ViewDirection.ISOMETRIC, 70.0, 70.0))
        }

        class Rect(
            val x1: Double,
            val y1: Double,
            val x2: Double,
            val y2: Double,
        ) {
            fun overlaps(o: Rect): Boolean =
                x1 < o.x2 - 1e-6 && o.x1 < x2 - 1e-6 && y1 < o.y2 - 1e-6 && o.y1 < y2 - 1e-6
        }

        fun footprint(
            pv: PlacedView,
            d: LaidOutDrawing,
        ): Rect {
            val e = OverallDimensions.extras(pv.projected, pv.scale)
            return Rect(
                pv.offsetX + pv.scale * pv.projected.minX - e.left,
                pv.offsetY - pv.scale * pv.projected.maxY - e.top,
                pv.offsetX + pv.scale * pv.projected.maxX + e.right,
                pv.offsetY - pv.scale * pv.projected.minY + e.bottom,
            )
        }

        "footprints and the title block are pairwise disjoint for all layouts" {
            for (method in ProjectionMethod.entries) {
                for (four in listOf(false, true)) {
                    for (sheet in listOf<DrawingSheet?>(DrawingSheet(SheetSize.A3), DrawingSheet(SheetSize.A4), null)) {
                        val tb = if (sheet != null) TitleBlock(title = "x") else null
                        val d =
                            DrawingLayout.arrange(
                                views(four),
                                method,
                                sheet,
                                ScaleChoice.Auto.takeIf { sheet != null },
                                tb,
                                DrawingDimensions.OVERALL,
                            )
                        val rects = d.views.map { footprint(it, d) }
                        for (i in rects.indices) {
                            for (j in i + 1 until rects.size) {
                                rects[i].overlaps(rects[j]) shouldBe false
                            }
                        }
                        d.titleBlock?.let { t ->
                            val r = Rect(t.rect.x, t.rect.y, t.rect.x + t.rect.w, t.rect.y + t.rect.h)
                            rects.none { it.overlaps(r) } shouldBe true
                        }
                        d.frame?.let { fr ->
                            for (r in rects) {
                                (r.x1 >= fr.x - 1e-6 && r.y1 >= fr.y - 1e-6) shouldBe true
                                (r.x2 <= fr.x + fr.w + 1e-6 && r.y2 <= fr.y + fr.h + 1e-6) shouldBe true
                            }
                        }
                        d.dimensions.size shouldBe d.views.size * 2
                    }
                }
            }
        }

        "front and top keep their shared x origin and front and side their shared y origin" {
            val d =
                DrawingLayout.arrange(
                    views(false),
                    ProjectionMethod.FIRST_ANGLE,
                    DrawingSheet(SheetSize.A3),
                    ScaleChoice.Auto,
                    null,
                    DrawingDimensions.OVERALL,
                )
            val front = d.views.first { it.view == DrawingView.FRONT }
            val top = d.views.first { it.view == DrawingView.TOP }
            val side = d.views.first { it.view == DrawingView.SIDE }
            front.offsetX shouldBe top.offsetX
            front.offsetY shouldBe side.offsetY
        }

        "null dimensions give the same result as the 5-argument overload" {
            for (sheet in listOf<DrawingSheet?>(DrawingSheet(SheetSize.A3), null)) {
                val tb = TitleBlock(title = "t")
                val a = DrawingLayout.arrange(views(true), ProjectionMethod.THIRD_ANGLE, sheet, null, tb)
                val b = DrawingLayout.arrange(views(true), ProjectionMethod.THIRD_ANGLE, sheet, null, tb, null)
                a.widthMm shouldBe b.widthMm
                a.heightMm shouldBe b.heightMm
                a.scale shouldBe b.scale
                a.warnings shouldBe b.warnings
                a.dimensions shouldBe emptyList()
                b.dimensions shouldBe emptyList()
                a.views.size shouldBe b.views.size
                for (i in a.views.indices) {
                    a.views[i].offsetX shouldBe b.views[i].offsetX
                    a.views[i].offsetY shouldBe b.views[i].offsetY
                    a.views[i].scale shouldBe b.views[i].scale
                }
            }
        }

        "dimensions never enlarge the scale and can shrink it" {
            val sheet = DrawingSheet(SheetSize.A4)
            var shrunk = false
            for (w in listOf(60.0, 90.0, 100.0, 110.0, 120.0, 140.0, 160.0, 200.0)) {
                val vs = views(false, w)
                val plain = DrawingLayout.arrange(vs, ProjectionMethod.FIRST_ANGLE, sheet, ScaleChoice.Auto, null)
                val dim =
                    DrawingLayout.arrange(
                        vs,
                        ProjectionMethod.FIRST_ANGLE,
                        sheet,
                        ScaleChoice.Auto,
                        null,
                        DrawingDimensions.OVERALL,
                    )
                (dim.scale.factor <= plain.scale.factor) shouldBe true
                if (dim.scale.factor < plain.scale.factor) shrunk = true
            }
            shrunk shouldBe true
        }

        "a fixed scale that only fits without the dimension space fails, never clipping" {
            val sheet = DrawingSheet(SheetSize.A4)
            val one = ScaleChoice.Fixed(DrawingScale.ONE)
            var found = false
            for (w in (100..300 step 2).map { it.toDouble() }) {
                val vs = views(false, w)
                val ok =
                    runCatching { DrawingLayout.arrange(vs, ProjectionMethod.FIRST_ANGLE, sheet, one, null) }.isSuccess
                if (!ok) continue
                val e =
                    runCatching {
                        DrawingLayout.arrange(
                            vs,
                            ProjectionMethod.FIRST_ANGLE,
                            sheet,
                            one,
                            null,
                            DrawingDimensions.OVERALL,
                        )
                    }.exceptionOrNull()
                if (e != null) {
                    (e is DrawingDoesNotFitException) shouldBe true
                    e.message!! shouldContain "dimensions reserve space"
                    found = true
                    break
                }
            }
            found shouldBe true
        }

        "a zero extent adds a layout warning and no dimension for that axis" {
            val line =
                ProjectedView(
                    ViewDirection.FRONT,
                    listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 50.0, 0.0))),
                )
            val d =
                DrawingLayout.arrange(
                    mapOf(DrawingView.FRONT to line),
                    ProjectionMethod.FIRST_ANGLE,
                    DrawingSheet(SheetSize.A4),
                    null,
                    null,
                    DrawingDimensions.OVERALL,
                )
            d.dimensions.map { it.horizontal } shouldBe listOf(true)
            d.warnings shouldBe listOf("view front: vertical extent is zero; dimension omitted")
        }
    })
