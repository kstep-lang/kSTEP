package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.Placement
import dev.kstep.geometry.drawing.CutSide
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.RevolutionAxes
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.ViewCenterItem
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.preview.drawing.DrawingInstance
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.render.drawing.CenterLines
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0180 (wave 7l): automatic centre lines end to end, from real shapes through the native axis query, the axis
 * building, the projection into the views and the writers. Needs the native bridge (the class name carries `Occt`
 * for the CI skip gate).
 */
class OcctDrawingCenterlinesTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds

        fun items(
            shape: OcctShape,
            dir: ViewDirection,
        ): List<ViewCenterItem> = RevolutionAxes.inView(RevolutionAxes.build(OcctKernel.revolutionAxes(shape)), dir)

        fun lines(l: List<ViewCenterItem>) = l.filterIsInstance<ViewCenterItem.Line>()

        fun crosses(l: List<ViewCenterItem>) = l.filterIsInstance<ViewCenterItem.Cross>()

        fun render(
            shape: OcctShape,
            centerlines: Boolean,
            views: List<DrawingView> = listOf(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE),
            sections: List<DrawingSection> = emptyList(),
            format: DrawingFormat = DrawingFormat.SVG,
        ) = DrawingRenderer.renderInstances(
            listOf(DrawingInstance(shape, Placement.IDENTITY, "part")),
            ProjectionMethod.FIRST_ANGLE,
            views,
            emptyList(),
            format,
            sections = sections,
            centerlines = centerlines,
        )

        "a cylinder has one axis: a line in the front and side views, a cross in the top view".config(
            enabled = available,
            timeout = timeout,
        ) {
            val cyl = OcctKernel.makeCylinder(10.0, 40.0)
            val front = items(cyl, ViewDirection.FRONT)
            val line = lines(front).single()
            line.x1 shouldBe (0.0 plusOrMinus 1e-6)
            line.x2 shouldBe (0.0 plusOrMinus 1e-6)
            minOf(line.y1, line.y2) shouldBe (0.0 plusOrMinus 1e-6)
            maxOf(line.y1, line.y2) shouldBe (40.0 plusOrMinus 1e-6)
            lines(items(cyl, ViewDirection.LEFT)).size shouldBe 1
            val cross = crosses(items(cyl, ViewDirection.TOP)).single()
            cross.cx shouldBe (0.0 plusOrMinus 1e-6)
            cross.cy shouldBe (0.0 plusOrMinus 1e-6)
            cross.rMm shouldBe (10.0 plusOrMinus 1e-6)
            items(cyl, ViewDirection.ISOMETRIC).size shouldBe 0
        }

        "the projection places the axis at the same spot as the hidden-line projection of its model point".config(
            enabled = available,
            timeout = timeout,
        ) {
            // a cylinder with a displaced axis: the projected line must sit where the silhouette says
            val cyl = OcctKernel.makeCylinder(5.0, 30.0, 20.0, 7.0, 3.0, 0.0, 0.0, 1.0)
            val projected =
                OcctKernel.projectHiddenLines(
                    listOf(cyl),
                    listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.LEFT),
                )
            val front = projected[0]
            val line = lines(items(cyl, ViewDirection.FRONT)).single()
            front.minX shouldBe (15.0 plusOrMinus 0.05)
            front.maxX shouldBe (25.0 plusOrMinus 0.05)
            line.x1 shouldBe (((front.minX + front.maxX) / 2) plusOrMinus 0.05)
            minOf(line.y1, line.y2) shouldBe (front.minY plusOrMinus 0.05)
            maxOf(line.y1, line.y2) shouldBe (front.maxY plusOrMinus 0.05)
            val top = projected[1]
            val cross = crosses(items(cyl, ViewDirection.TOP)).single()
            cross.cx shouldBe (((top.minX + top.maxX) / 2) plusOrMinus 0.05)
            cross.cy shouldBe (((top.minY + top.maxY) / 2) plusOrMinus 0.05)
            val left = projected[2]
            lines(items(cyl, ViewDirection.LEFT)).single().x1 shouldBe (((left.minX + left.maxX) / 2) plusOrMinus 0.05)
        }

        "a plate with a through-hole: a cross at the hole in the top view, a line in the side view".config(
            enabled = available,
            timeout = timeout,
        ) {
            val plate = OcctKernel.makeBox(60.0, 40.0, 10.0)
            val drill = OcctKernel.makeCylinder(5.0, 12.0, 30.0, 20.0, -1.0, 0.0, 0.0, 1.0)
            val part = OcctKernel.cut(plate, drill)
            val cross = crosses(items(part, ViewDirection.TOP)).single()
            cross.cx shouldBe (30.0 plusOrMinus 1e-6)
            cross.cy shouldBe (20.0 plusOrMinus 1e-6)
            cross.rMm shouldBe (5.0 plusOrMinus 1e-6)
            val side = lines(items(part, ViewDirection.LEFT)).single()
            maxOf(side.y1, side.y2) - minOf(side.y1, side.y2) shouldBe (10.0 plusOrMinus 1e-6)
            lines(items(part, ViewDirection.FRONT)).size shouldBe 1
        }

        "a sphere is a centre mark in every orthographic view".config(enabled = available, timeout = timeout) {
            val sphere = OcctKernel.makeSphere(12.0)
            for (dir in listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.LEFT, ViewDirection.RIGHT)) {
                val c = crosses(items(sphere, dir)).single()
                c.rMm shouldBe (12.0 plusOrMinus 1e-6)
                lines(items(sphere, dir)).size shouldBe 0
            }
        }

        "a box with all edges rounded has no centre lines (quarter fillets)".config(
            enabled = available,
            timeout = timeout,
        ) {
            val box = OcctKernel.makeBox(40.0, 30.0, 20.0)
            val rounded = OcctKernel.fillet(box, (0 until 12).toList(), 3.0)
            for (dir in listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.LEFT)) {
                items(rounded, dir).size shouldBe 0
            }
        }

        "a cylinder with a cross hole has the axes of both".config(enabled = available, timeout = timeout) {
            val body = OcctKernel.makeCylinder(15.0, 60.0)
            val hole = OcctKernel.makeCylinder(4.0, 40.0, -20.0, 0.0, 30.0, 1.0, 0.0, 0.0)
            val part = OcctKernel.cut(body, hole)
            val axes = RevolutionAxes.build(OcctKernel.revolutionAxes(part))
            axes.size shouldBe 2
            val front = items(part, ViewDirection.FRONT)
            lines(front).size shouldBe 2 // the main axis and the cross-hole axis
            val left = items(part, ViewDirection.LEFT)
            lines(left).size shouldBe 1
            crosses(left).single().rMm shouldBe (4.0 plusOrMinus 1e-6)
        }

        "a script-free render adds the groups only with the option".config(enabled = available, timeout = timeout) {
            val body = OcctKernel.makeCylinder(15.0, 60.0)
            val off = render(body, false).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            String(off.document, Charsets.UTF_8) shouldNotContain "centerlines"
            val on = render(body, true).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val svg = String(on.document, Charsets.UTF_8)
            svg shouldContain "<g id=\"centerlines\""
            svg shouldContain "<title>Centre lines</title>"
            val pdf = render(body, true, format = DrawingFormat.PDF).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            String(pdf.document, Charsets.ISO_8859_1) shouldContain "[6 0.75 0.125 0.75] 0 d"
            val dxf = render(body, true, format = DrawingFormat.DXF).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            String(dxf.document, Charsets.US_ASCII) shouldContain "CENTERLINES"
        }

        "three sections of a cylinder with a cross hole: the axes appear in the section views too".config(
            enabled = available,
            timeout = timeout,
        ) {
            val body = OcctKernel.makeCylinder(15.0, 60.0)
            val hole = OcctKernel.makeCylinder(4.0, 40.0, -20.0, 0.0, 30.0, 1.0, 0.0, 0.0)
            val part = OcctKernel.cut(body, hole)
            val sections =
                listOf(
                    DrawingSection("A", SectionAxis.Y, 0.0),
                    DrawingSection("B", SectionAxis.X, 0.0),
                    DrawingSection("C", SectionAxis.Z, 30.0),
                )
            val r =
                render(part, true, listOf(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE), sections)
                    .shouldBeInstanceOf<DrawingOutcome.Rendered>()
            r.sections.size shouldBe 3
            val svg = String(r.document, Charsets.UTF_8)
            // section A (y = 0) shows both axes as lines; section B (x = 0) the cross-hole as a cross
            val axes = RevolutionAxes.build(OcctKernel.revolutionAxes(part))
            val a = DrawingSection("A", SectionAxis.Y, 0.0)
            val inA =
                RevolutionAxes.inView(
                    axes,
                    a.viewDirection(ProjectionMethod.FIRST_ANGLE),
                    CutSide(a.planePoint(), a.removedNormal(ProjectionMethod.FIRST_ANGLE)),
                )
            lines(inA).size shouldBe 2
            val b = DrawingSection("B", SectionAxis.X, 0.0)
            val inB =
                RevolutionAxes.inView(
                    axes,
                    b.viewDirection(ProjectionMethod.FIRST_ANGLE),
                    CutSide(b.planePoint(), b.removedNormal(ProjectionMethod.FIRST_ANGLE)),
                )
            lines(inB).size shouldBe 1
            crosses(inB).single().rMm shouldBe (4.0 plusOrMinus 1e-6)
            val c = DrawingSection("C", SectionAxis.Z, 30.0)
            val inC =
                RevolutionAxes.inView(
                    axes,
                    c.viewDirection(ProjectionMethod.FIRST_ANGLE),
                    CutSide(c.planePoint(), c.removedNormal(ProjectionMethod.FIRST_ANGLE)),
                )
            crosses(inC).single().rMm shouldBe (15.0 plusOrMinus 1e-6)
            lines(inC).size shouldBe 1
            // the written SVG carries the centre lines after the section groups
            (svg.indexOf("<g id=\"centerlines\"") > svg.indexOf("<g id=\"section-C\"")) shouldBe true
        }

        "more than 256 round faces: the native query stops at 256 and the drawing warns".config(
            enabled = available,
            timeout = timeout,
        ) {
            // a boolean takes at most 200 faces per operand and a compound at most 32 solids, so the round faces come
            // as 32 copies of a stepped shaft with ten different radii (320 cylinder faces in all)
            var shaft = OcctKernel.makeCylinder(1.0, 2.0)
            for (i in 1 until 10) {
                shaft = OcctKernel.union(shaft, OcctKernel.makeCylinder(1.0 + i, 2.0, 0.0, 0.0, 2.0 * i))
            }
            val part =
                OcctKernel.compound(
                    (0 until 32).map { OcctKernel.translate(shaft, 30.0 * (it % 8), 30.0 * (it / 8), 0.0) },
                )
            OcctKernel.revolutionAxes(part).size shouldBe OcctKernel.MAX_REVOLUTION_FACES
            val r = render(part, true).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            r.warnings.any { it.contains("first 256 round faces") } shouldBe true
        }

        "perforations in a thin tube give no spokes, the main axis and its cross stay (ADR-0180 D10)".config(
            enabled = available,
            timeout = timeout,
        ) {
            val outer = OcctKernel.makeCylinder(30.0, 100.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            val bore = OcctKernel.makeCylinder(28.5, 102.0, -1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            var tube = OcctKernel.cut(outer, bore)
            for (k in 0 until 8) {
                val a = k * PI / 4
                val dy = cos(a)
                val dz = sin(a)
                val drill = OcctKernel.makeCylinder(2.0, 70.0, 50.0, -35.0 * dy, -35.0 * dz, 0.0, dy, dz)
                tube = OcctKernel.cut(tube, drill)
            }
            for (f in listOf(0.5, 1.0)) {
                val end = CenterLines.build(items(tube, ViewDirection.LEFT), 0.0, 0.0, f)
                // only the four arms of the main-axis cross, no radial dashes across the bore
                end.segments.size shouldBe 4
                val front = CenterLines.build(items(tube, ViewDirection.FRONT), 0.0, 0.0, f)
                front.segments.size shouldBe 1
                val main = front.segments.single()
                kotlin.math.abs(main[1] - main[3]) shouldBe (0.0 plusOrMinus 1e-6)
                kotlin.math.abs(main[2] - main[0]) shouldBe (100.0 * f + 2 * CenterLines.OVERSHOOT plusOrMinus 1e-3)
            }
        }

        "the axis of a hole through a solid cylinder is no spoke and stays".config(
            enabled = available,
            timeout = timeout,
        ) {
            val body = OcctKernel.makeCylinder(15.0, 60.0)
            val hole = OcctKernel.makeCylinder(4.0, 40.0, -20.0, 0.0, 30.0, 1.0, 0.0, 0.0)
            val part = OcctKernel.cut(body, hole)
            CenterLines.build(items(part, ViewDirection.FRONT), 0.0, 0.0, 1.0).segments.size shouldBe 2
        }

        "a closed shape raises IllegalStateException".config(enabled = available, timeout = timeout) {
            val shape = OcctKernel.makeBox(1.0, 1.0, 1.0)
            shape.close()
            shouldThrow<IllegalStateException> { OcctKernel.revolutionAxes(shape) }
        }

        "revolutionAxes fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = timeout,
        ) {
            // without the native bridge even building the box throws, so everything runs inside shouldThrow
            shouldThrow<OcctUnavailableException> { OcctKernel.revolutionAxes(OcctKernel.makeBox(1.0, 1.0, 1.0)) }
        }
    })
