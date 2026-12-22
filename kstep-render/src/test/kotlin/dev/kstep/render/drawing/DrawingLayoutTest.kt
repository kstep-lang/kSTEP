package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingScale
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** ADR-0166 D4/D5: placement of the views per projection method (OCCT-free). */
class DrawingLayoutTest :
    StringSpec({
        fun rect(
            direction: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            direction,
            listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0))),
        )

        val all =
            mapOf(
                DrawingView.FRONT to rect(ViewDirection.FRONT, 100.0, 60.0),
                DrawingView.TOP to rect(ViewDirection.TOP, 100.0, 40.0),
                DrawingView.SIDE to rect(ViewDirection.LEFT, 40.0, 60.0),
                DrawingView.ISOMETRIC to rect(ViewDirection.ISOMETRIC, 80.0, 80.0),
            )

        fun LaidOutDrawing.of(v: DrawingView) = views.first { it.view == v }

        // Sheet position (y down) of the view's bounding-box top edge.
        fun PlacedView.top() = offsetY - projected.maxY

        "first angle: top below front, side right of front, isometric in the free lower right" {
            val d = DrawingLayout.arrange(all, ProjectionMethod.FIRST_ANGLE)
            val f = d.of(DrawingView.FRONT)
            val t = d.of(DrawingView.TOP)
            val s = d.of(DrawingView.SIDE)
            val i = d.of(DrawingView.ISOMETRIC)
            (t.top() > f.offsetY - f.projected.minY) shouldBe true
            t.offsetX shouldBe (f.offsetX.plusOrMinus(1e-9))
            s.offsetY shouldBe (f.offsetY.plusOrMinus(1e-9))
            (s.offsetX + s.projected.minX > f.offsetX + f.projected.maxX) shouldBe true
            (i.top() > s.offsetY - s.projected.minY) shouldBe true
            (i.offsetX + i.projected.minX > t.offsetX + t.projected.maxX) shouldBe true
        }

        "third angle: top above front, isometric in the free upper right" {
            val d = DrawingLayout.arrange(all, ProjectionMethod.THIRD_ANGLE)
            val f = d.of(DrawingView.FRONT)
            val t = d.of(DrawingView.TOP)
            val s = d.of(DrawingView.SIDE)
            val i = d.of(DrawingView.ISOMETRIC)
            (t.offsetY - t.projected.minY < f.top()) shouldBe true
            t.offsetX shouldBe (f.offsetX.plusOrMinus(1e-9))
            s.offsetY shouldBe (f.offsetY.plusOrMinus(1e-9))
            (i.offsetY - i.projected.minY < s.top()) shouldBe true
        }

        "views keep at least 10 mm apart and the sheet has a 10 mm margin" {
            val d = DrawingLayout.arrange(all, ProjectionMethod.FIRST_ANGLE)
            val f = d.of(DrawingView.FRONT)
            val t = d.of(DrawingView.TOP)
            val s = d.of(DrawingView.SIDE)
            (t.top() - (f.offsetY - f.projected.minY) >= 10.0 - 1e-9) shouldBe true
            (s.offsetX + s.projected.minX - (f.offsetX + f.projected.maxX) >= 10.0 - 1e-9) shouldBe true
            (f.offsetX + f.projected.minX) shouldBe (10.0.plusOrMinus(1e-9))
            f.top() shouldBe (10.0.plusOrMinus(1e-9))
            d.widthMm shouldBe ((d.views.maxOf { it.offsetX + it.projected.maxX } + 10.0).plusOrMinus(1e-9))
        }

        "a view subset still lays out" {
            val d =
                DrawingLayout.arrange(
                    mapOf(DrawingView.FRONT to all.getValue(DrawingView.FRONT)),
                    ProjectionMethod.FIRST_ANGLE,
                )
            d.views.size shouldBe 1
            d.widthMm shouldBe (120.0.plusOrMinus(1e-9))
            d.heightMm shouldBe (80.0.plusOrMinus(1e-9))
        }

        "an empty view and an oversized extent are rejected" {
            val empty = ProjectedView(ViewDirection.FRONT, emptyList())
            shouldThrow<IllegalArgumentException> {
                DrawingLayout.arrange(mapOf(DrawingView.FRONT to empty), ProjectionMethod.FIRST_ANGLE)
            }
            shouldThrow<IllegalArgumentException> {
                DrawingLayout.arrange(
                    mapOf(DrawingView.FRONT to rect(ViewDirection.FRONT, 2e7, 1.0)),
                    ProjectionMethod.FIRST_ANGLE,
                )
            }
            shouldThrow<IllegalArgumentException> { DrawingLayout.arrange(emptyMap(), ProjectionMethod.FIRST_ANGLE) }
        }
    })

/** ADR-0170: sheet formats and standard scales (OCCT-free). */
class DrawingSheetLayoutTest :
    StringSpec({
        fun rect(
            direction: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            direction,
            listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0))),
        )

        fun front(
            w: Double,
            h: Double,
        ) = mapOf(DrawingView.FRONT to rect(ViewDirection.FRONT, w, h))

        val a4 = DrawingSheet(SheetSize.A4)
        val fa = ProjectionMethod.FIRST_ANGLE

        "legacy calls and null/1:1 give the old sizes" {
            val v = front(100.0, 60.0)
            for (
            d in
            listOf(
                DrawingLayout.arrange(v, fa),
                DrawingLayout.arrange(v, fa, null, null),
                DrawingLayout.arrange(v, fa, null, ScaleChoice.Auto),
                DrawingLayout.arrange(v, fa, null, ScaleChoice.parse("1:1")),
            )
            ) {
                d.widthMm shouldBe 120.0
                d.heightMm shouldBe 80.0
                d.sheet shouldBe null
                d.frame shouldBe null
            }
        }

        "a fixed scale without a sheet scales the content and keeps the 10 mm margin" {
            val d = DrawingLayout.arrange(front(100.0, 60.0), fa, null, ScaleChoice.parse("1:2"))
            d.widthMm shouldBe (70.0.plusOrMinus(1e-9))
            d.heightMm shouldBe (50.0.plusOrMinus(1e-9))
            d.views.single().scale shouldBe 0.5
        }

        "the gap is recomputed in sheet mm at each scale" {
            val two =
                mapOf(
                    DrawingView.FRONT to rect(ViewDirection.FRONT, 100.0, 60.0),
                    DrawingView.TOP to rect(ViewDirection.TOP, 100.0, 40.0),
                )
            val d = DrawingLayout.arrange(two, fa, null, ScaleChoice.parse("1:10"))
            // content: 10 + 4 + gap(10, 0.15 * 10 = 1.5 -> 10) + 6... heights 6 and 4 plus a 10 mm gap
            d.heightMm shouldBe ((10.0 + 6.0 + 10.0 + 4.0 + 10.0).plusOrMinus(1e-9))
        }

        "auto picks the largest standard scale that fits and centres the content" {
            // usable on A4 landscape: 247 x 170 mm
            val d = DrawingLayout.arrange(front(500.0, 300.0), fa, a4, ScaleChoice.Auto)
            d.scale.toString() shouldBe "1:5"
            d.widthMm shouldBe 297.0
            d.heightMm shouldBe 210.0
            val f = d.frame!!
            (f.x to f.w) shouldBe (20.0 to 267.0)
            val v = d.views.single()
            val left = v.offsetX + v.scale * v.projected.minX
            val right = v.offsetX + v.scale * v.projected.maxX
            (left - f.x) shouldBe ((f.x + f.w - right).plusOrMinus(1e-9))
            (left >= f.x + 10.0 - 1e-9) shouldBe true
        }

        "auto boundary: exactly fitting fits, slightly over does not" {
            // 1:1 usable is 247 x 170
            DrawingLayout.arrange(front(247.0, 170.0), fa, a4, ScaleChoice.Auto).scale shouldBe DrawingScale.ONE
            DrawingLayout.arrange(front(247.01, 170.0), fa, a4, ScaleChoice.Auto).scale.toString() shouldBe "1:2"
        }

        "auto enlarges a small part" {
            DrawingLayout.arrange(front(10.0, 5.0), fa, a4, ScaleChoice.Auto).scale.toString() shouldBe "20:1"
        }

        "an enlargement scale works when it fits" {
            val d = DrawingLayout.arrange(front(50.0, 40.0), fa, a4, ScaleChoice.parse("2:1"))
            d.scale.factor shouldBe 2.0
            d.views.single().scale shouldBe 2.0
        }

        "portrait swaps the sheet and keeps the filing margin on the left" {
            val d =
                DrawingLayout.arrange(
                    front(100.0, 60.0),
                    fa,
                    DrawingSheet(SheetSize.A4, SheetOrientation.PORTRAIT),
                    null,
                )
            d.widthMm shouldBe 210.0
            d.heightMm shouldBe 297.0
            val f = d.frame!!
            (f.x to f.y) shouldBe (20.0 to 10.0)
            (f.w to f.h) shouldBe (180.0 to 277.0)
        }

        "a fixed scale that does not fit throws with sizes and the largest fitting scale" {
            val e =
                shouldThrow<DrawingDoesNotFitException> {
                    DrawingLayout.arrange(front(500.0, 300.0), fa, a4, ScaleChoice.parse("1:2"))
                }
            e.message!! shouldContain "needs 250.0 x 150.0 mm at 1:2"
            e.message!! shouldContain "usable 247.0 x 170.0 mm on A4 landscape"
            // 250 > 247: 1:2 does not fit, 1:5 would
            e.message!! shouldContain "1:5 would fit"
            (e is IllegalArgumentException) shouldBe true
        }

        "nothing fits even at 1:10000" {
            val e =
                shouldThrow<DrawingDoesNotFitException> {
                    DrawingLayout.arrange(front(9e6, 9e6), fa, a4, ScaleChoice.Auto)
                }
            e.message!! shouldContain "even at 1:10000"
        }

        "no view is clipped: all coordinates lie inside the frame interior" {
            val all =
                mapOf(
                    DrawingView.FRONT to rect(ViewDirection.FRONT, 300.0, 180.0),
                    DrawingView.TOP to rect(ViewDirection.TOP, 300.0, 120.0),
                    DrawingView.SIDE to rect(ViewDirection.LEFT, 120.0, 180.0),
                    DrawingView.ISOMETRIC to rect(ViewDirection.ISOMETRIC, 200.0, 200.0),
                )
            for (size in SheetSize.entries) {
                val d = DrawingLayout.arrange(all, fa, DrawingSheet(size), ScaleChoice.Auto)
                val f = d.frame!!
                for (v in d.views) {
                    val x0 = v.offsetX + v.scale * v.projected.minX
                    val x1 = v.offsetX + v.scale * v.projected.maxX
                    val y0 = v.offsetY - v.scale * v.projected.maxY
                    val y1 = v.offsetY - v.scale * v.projected.minY
                    (x0 >= f.x && x1 <= f.x + f.w && y0 >= f.y && y1 <= f.y + f.h) shouldBe true
                }
            }
        }

        "an oversized view is still rejected on a sheet" {
            shouldThrow<IllegalArgumentException> {
                DrawingLayout.arrange(front(2e7, 1.0), fa, a4, ScaleChoice.Auto)
            }
        }
    })
