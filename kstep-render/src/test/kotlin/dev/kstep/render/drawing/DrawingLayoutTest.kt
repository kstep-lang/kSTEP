package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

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
