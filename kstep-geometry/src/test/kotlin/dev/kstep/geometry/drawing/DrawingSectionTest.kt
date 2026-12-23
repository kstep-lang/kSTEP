package dev.kstep.geometry.drawing

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class DrawingSectionTest :
    StringSpec({
        "parse accepts valid specs" {
            DrawingSection.parse("A:y=12.5") shouldBe DrawingSection("A", SectionAxis.Y, 12.5)
            DrawingSection.parse("B:front=-3") shouldBe DrawingSection("B", SectionAxis.Y, -3.0)
            DrawingSection.parse("Z:side=0") shouldBe DrawingSection("Z", SectionAxis.X, 0.0)
            DrawingSection.parse("C:TOP=1e2") shouldBe DrawingSection("C", SectionAxis.Z, 100.0)
        }

        "parse rejects malformed specs" {
            val bad =
                listOf(
                    "a:y=1",
                    "AB:y=1",
                    "A:w=1",
                    "A:isometric=1",
                    "A:y=",
                    ":y=1",
                    "A:y=NaN",
                    "A:y=Infinity",
                    "A:y=1e8",
                    "A y=1",
                    "A: y=1",
                    "A:y=1 ",
                    "A:y=1:2",
                    "A:y=1=2",
                    "A:y=1f",
                    "A:y=0x10",
                    "A:y=-1e8",
                    "",
                )
            for (b in bad) DrawingSection.parse(b) shouldBe null
        }

        "constructor validates name and offset" {
            shouldThrow<IllegalArgumentException> { DrawingSection("a", SectionAxis.X, 0.0) }
            shouldThrow<IllegalArgumentException> { DrawingSection("A", SectionAxis.X, Double.NaN) }
            shouldThrow<IllegalArgumentException> { DrawingSection("A", SectionAxis.X, 2e7) }
        }

        "axis ids and views" {
            SectionAxis.IDS shouldBe listOf("x", "y", "z", "front", "top", "side")
            SectionAxis.parse("front") shouldBe SectionAxis.Y
            SectionAxis.of(DrawingView.ISOMETRIC) shouldBe null
            SectionAxis.of(DrawingView.SIDE) shouldBe SectionAxis.X
        }

        "viewDirection per axis and method" {
            DrawingSection("A", SectionAxis.Y, 0.0).viewDirection(ProjectionMethod.FIRST_ANGLE) shouldBe
                ViewDirection.FRONT
            DrawingSection("A", SectionAxis.Z, 0.0).viewDirection(ProjectionMethod.THIRD_ANGLE) shouldBe
                ViewDirection.TOP
            DrawingSection("A", SectionAxis.X, 0.0).viewDirection(ProjectionMethod.FIRST_ANGLE) shouldBe
                ViewDirection.LEFT
            DrawingSection("A", SectionAxis.X, 0.0).viewDirection(ProjectionMethod.THIRD_ANGLE) shouldBe
                ViewDirection.RIGHT
        }

        "plane point and removed normal" {
            val s = DrawingSection("A", SectionAxis.Y, 12.5)
            s.planePoint().toList() shouldBe listOf(0.0, 12.5, 0.0)
            s.removedNormal(ProjectionMethod.FIRST_ANGLE).toList() shouldBe listOf(0.0, -1.0, 0.0)
        }

        "parentView follows the preference order" {
            val y = DrawingSection("A", SectionAxis.Y, 0.0)
            y.parentView(listOf(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE)) shouldBe DrawingView.TOP
            y.parentView(listOf(DrawingView.FRONT, DrawingView.SIDE)) shouldBe DrawingView.SIDE
            y.parentView(listOf(DrawingView.FRONT, DrawingView.ISOMETRIC)) shouldBe null
            val z = DrawingSection("A", SectionAxis.Z, 0.0)
            z.parentView(listOf(DrawingView.TOP, DrawingView.FRONT)) shouldBe DrawingView.FRONT
            z.parentView(listOf(DrawingView.TOP, DrawingView.SIDE)) shouldBe DrawingView.SIDE
            val x = DrawingSection("A", SectionAxis.X, 0.0)
            x.parentView(listOf(DrawingView.TOP, DrawingView.FRONT)) shouldBe DrawingView.FRONT
            x.parentView(listOf(DrawingView.TOP, DrawingView.SIDE)) shouldBe DrawingView.TOP
            x.parentView(listOf(DrawingView.SIDE)) shouldBe null
        }

        "traceIn: X in FRONT is vertical at x = offset, looking in +x or -x per method" {
            val s = DrawingSection("A", SectionAxis.X, 7.0)
            // first angle: section looks from -X (LEFT, normal -X) so the viewing direction is +X = view +x of FRONT
            val first = s.traceIn(ViewDirection.FRONT, ProjectionMethod.FIRST_ANGLE)
            first shouldBe SectionTrace(true, 7.0, 1)
            val third = s.traceIn(ViewDirection.FRONT, ProjectionMethod.THIRD_ANGLE)
            third shouldBe SectionTrace(true, 7.0, -1)
        }

        "traceIn: Y in TOP is horizontal at y = offset, looking up" {
            val s = DrawingSection("A", SectionAxis.Y, 20.0)
            s.traceIn(ViewDirection.TOP, ProjectionMethod.FIRST_ANGLE) shouldBe SectionTrace(false, 20.0, 1)
        }

        "traceIn: Y in SIDE/LEFT is vertical at x = -offset" {
            val s = DrawingSection("A", SectionAxis.Y, 20.0)
            val t = s.traceIn(ViewDirection.LEFT, ProjectionMethod.FIRST_ANGLE)
            t.vertical shouldBe true
            t.coordinate shouldBe -20.0
            // viewing direction +Y; LEFT xAxis = -Y, so the arrow runs along view -x
            t.arrowSign shouldBe -1
        }

        "traceIn: Z in FRONT is horizontal at y = offset, looking down" {
            val s = DrawingSection("A", SectionAxis.Z, 5.0)
            s.traceIn(ViewDirection.FRONT, ProjectionMethod.FIRST_ANGLE) shouldBe SectionTrace(false, 5.0, -1)
        }

        "traceIn fails when the plane is not edge-on" {
            val s = DrawingSection("A", SectionAxis.Y, 5.0)
            shouldThrow<IllegalArgumentException> { s.traceIn(ViewDirection.FRONT, ProjectionMethod.FIRST_ANGLE) }
            shouldThrow<IllegalArgumentException> { s.traceIn(ViewDirection.ISOMETRIC, ProjectionMethod.FIRST_ANGLE) }
        }

        "label" {
            DrawingSection("C", SectionAxis.X, 0.0).label shouldBe "C-C"
        }
    })
