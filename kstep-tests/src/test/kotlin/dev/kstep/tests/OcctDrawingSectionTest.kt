package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.Placement
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingErrorKind
import dev.kstep.preview.drawing.DrawingInstance
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.hypot
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0176 (wave 7h): the full section end to end, from a script or from shapes through the native cut, hidden-line
 * removal, hatching and the three writers. Needs the native bridge (the class name carries `Occt` for the CI skip gate).
 */
class OcctDrawingSectionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds
        val script =
            requireNotNull(OcctDrawingSectionTest::class.java.getResourceAsStream("/drawing-section-block.kstep.kts"))
                .use { String(it.readBytes(), Charsets.UTF_8) }
        val noSectionScript = script.replace("section(\"A\", SectionAxis.Y, 20.0)", "")

        fun render(
            code: String = script,
            sections: List<DrawingSection> = emptyList(),
            format: DrawingFormat = DrawingFormat.SVG,
            projection: ProjectionMethod? = null,
            views: List<DrawingView>? = null,
        ): DrawingOutcome =
            DrawingRenderer.render(
                DrawingRequest(
                    PreviewSource.InlineScript(code, "t.kstep.kts"),
                    projection = projection,
                    views = views,
                    format = format,
                    sections = sections,
                ),
            )

        fun hatchSegments(svg: String): List<DoubleArray> {
            val start = svg.indexOf("<g id=\"section-A-hatch\"")
            if (start < 0) return emptyList()
            val d = svg.substring(svg.indexOf(" d=\"", start) + 4).substringBefore('"')
            return d.split('M').filter { it.isNotBlank() }.map { seg ->
                val (a, b) = seg.trim().split('L')
                val p = a.trim().split(' ') + b.trim().split(' ')
                p.map { it.toDouble() }.toDoubleArray()
            }
        }

        fun instance(
            shape: OcctShape,
            placement: Placement = Placement.IDENTITY,
        ) = DrawingInstance(shape, placement, "part")

        "a script section on a block with a through-hole: area, hatch density and the slot".config(
            enabled = available,
            timeout = timeout,
        ) {
            val r = render().shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val svg = String(r.document, Charsets.UTF_8)
            svg shouldContain "<g id=\"cutting-plane-A\">"
            svg shouldContain "<g id=\"section-A\">"
            svg shouldContain ">A-A</text>"
            val stats = r.sections.single()
            stats.name shouldBe "A"
            stats.directionId shouldBe "front"
            stats.parentView shouldBe DrawingView.TOP
            stats.cutAreaMm2 shouldBe (1000.0 plusOrMinus 10.0)
            // no sheet, 1:1: hatch area = sum of segment length x spacing
            val segs = hatchSegments(svg)
            stats.hatchLines shouldBe segs.size
            val area = segs.sumOf { hypot(it[2] - it[0], it[3] - it[1]) } * 2.5
            area shouldBe (1000.0 plusOrMinus 30.0)
            val xMin = segs.minOf { minOf(it[0], it[2]) }
            for (s in segs) {
                val mx = (s[0] + s[2]) / 2 - xMin
                (mx > 27.5 && mx < 32.5) shouldBe false
            }
        }

        "the request section wins and no section means no section output".config(
            enabled = available,
            timeout = timeout,
        ) {
            val plain = String((render(noSectionScript) as DrawingOutcome.Rendered).document, Charsets.UTF_8)
            plain shouldNotContain "section-"
            plain shouldNotContain "cutting-plane"
            val viaRequest =
                render(
                    noSectionScript,
                    listOf(DrawingSection("A", SectionAxis.Y, 20.0)),
                ).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            String(viaRequest.document, Charsets.UTF_8) shouldContain "section-A-hatch"
        }

        "two sections A and B are both cut, hatched and labelled; each reports its own area".config(
            enabled = available,
            timeout = timeout,
        ) {
            val r =
                render(
                    noSectionScript,
                    listOf(DrawingSection("A", SectionAxis.Y, 20.0), DrawingSection("B", SectionAxis.X, 30.0)),
                ).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val svg = String(r.document, Charsets.UTF_8)
            for (n in listOf("A", "B")) {
                svg shouldContain "<g id=\"cutting-plane-$n\">"
                svg shouldContain "<g id=\"section-$n\">"
                svg shouldContain "<g id=\"section-$n-hatch\""
                svg shouldContain ">$n-$n</text>"
            }
            r.sections.map { it.name } shouldBe listOf("A", "B")
            r.sections.all { it.hatchLines > 0 } shouldBe true
            r.sections[0].cutAreaMm2 shouldBe (1000.0 plusOrMinus 10.0)
            r.sections[1].cutAreaMm2 shouldBe (600.0 plusOrMinus 10.0)
        }

        "a duplicate section name in the request is an invalid request".config(enabled = available, timeout = timeout) {
            val f =
                render(
                    noSectionScript,
                    listOf(DrawingSection("A", SectionAxis.Y, 20.0), DrawingSection("A", SectionAxis.X, 30.0)),
                ).shouldBeInstanceOf<DrawingOutcome.Failed>()
            f.kind shouldBe DrawingErrorKind.INVALID_REQUEST
        }

        "PDF and DXF carry the section".config(enabled = available, timeout = timeout) {
            val pdf = render(format = DrawingFormat.PDF).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            String(pdf.document, Charsets.ISO_8859_1) shouldContain "[6 0.75 0.125 0.75] 0 d"
            val dxf = render(format = DrawingFormat.DXF).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val text = String(dxf.document, Charsets.US_ASCII)
            text shouldContain "8\nHATCH\n"
            text shouldContain "8\nSECTION\n"
            val off = render(noSectionScript, format = DrawingFormat.DXF).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            String(off.document, Charsets.US_ASCII) shouldNotContain "HATCH"
        }

        "a tube cut across its axis hatches an annulus without the bore".config(
            enabled = available,
            timeout = timeout,
        ) {
            val outer = OcctKernel.makeCylinder(20.0, 50.0)
            val inner = OcctKernel.makeCylinder(15.0, 52.0, 0.0, 0.0, -1.0, 0.0, 0.0, 1.0)
            val tube = OcctKernel.cut(outer, inner)
            val r =
                DrawingRenderer
                    .renderInstances(
                        listOf(instance(tube)),
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT, DrawingView.TOP),
                        emptyList(),
                        sections = listOf(DrawingSection("B", SectionAxis.X, 0.0)),
                    ).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            r.sections.single().cutAreaMm2 shouldBe (2 * 5.0 * 50.0 plusOrMinus 5.0)
            val ring =
                DrawingRenderer
                    .renderInstances(
                        listOf(instance(tube)),
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT, DrawingView.TOP),
                        emptyList(),
                        sections = listOf(DrawingSection("A", SectionAxis.Z, 25.0)),
                    ).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            ring.sections.single().cutAreaMm2 shouldBe (Math.PI * (400.0 - 225.0) plusOrMinus 5.5)
            ring.sections.single().directionId shouldBe "top"
            ring.sections.single().parentView shouldBe DrawingView.FRONT
        }

        "first and third angle look at the cut face from opposite sides".config(
            enabled = available,
            timeout = timeout,
        ) {
            val block = OcctKernel.makeBox(10.0, 20.0, 30.0)
            for ((method, id) in listOf(
                ProjectionMethod.FIRST_ANGLE to "left",
                ProjectionMethod.THIRD_ANGLE to "right",
            )) {
                val r =
                    DrawingRenderer
                        .renderInstances(
                            listOf(instance(block)),
                            method,
                            listOf(DrawingView.FRONT, DrawingView.TOP),
                            emptyList(),
                            sections = listOf(DrawingSection("A", SectionAxis.X, 5.0)),
                        ).shouldBeInstanceOf<DrawingOutcome.Rendered>()
                r.sections.single().directionId shouldBe id
                r.sections.single().cutAreaMm2 shouldBe (600.0 plusOrMinus 1e-6)
            }
        }

        "a plane outside the part is an invalid request that names section, axis and range".config(
            enabled = available,
            timeout = timeout,
        ) {
            val f =
                render(
                    sections = listOf(DrawingSection("A", SectionAxis.Y, 120.0)),
                ).shouldBeInstanceOf<DrawingOutcome.Failed>()
            f.kind shouldBe DrawingErrorKind.INVALID_REQUEST
            f.message shouldContain "section A"
            f.message shouldContain "y = 120 mm"
            f.message shouldContain "y 0 .. 40 mm"
        }

        "a plane through the gap of an assembly cuts no material".config(enabled = available, timeout = timeout) {
            val a = OcctKernel.makeBox(10.0, 10.0, 10.0)
            val b = OcctKernel.makeBox(10.0, 10.0, 10.0)
            val f =
                DrawingRenderer
                    .renderInstances(
                        listOf(instance(a), instance(b, Placement.translation(30.0, 0.0, 0.0))),
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT, DrawingView.TOP),
                        emptyList(),
                        sections = listOf(DrawingSection("A", SectionAxis.X, 20.0)),
                    ).shouldBeInstanceOf<DrawingOutcome.Failed>()
            f.kind shouldBe DrawingErrorKind.EMPTY
            f.message shouldContain "cuts no material"
        }

        "an assembly is hatched per instance".config(enabled = available, timeout = timeout) {
            val a = OcctKernel.makeBox(10.0, 10.0, 10.0)
            val b = OcctKernel.makeBox(10.0, 10.0, 10.0)
            val r =
                DrawingRenderer
                    .renderInstances(
                        listOf(instance(a), instance(b, Placement.translation(10.0, 0.0, 0.0))),
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT, DrawingView.TOP),
                        emptyList(),
                        sections = listOf(DrawingSection("A", SectionAxis.Y, 5.0)),
                    ).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            r.sections.single().cutAreaMm2 shouldBe (200.0 plusOrMinus 1e-6)
        }

        "no view shows the cutting plane: invalid request".config(enabled = available, timeout = timeout) {
            val f =
                render(views = listOf(DrawingView.FRONT), sections = listOf(DrawingSection("A", SectionAxis.Y, 20.0)))
                    .shouldBeInstanceOf<DrawingOutcome.Failed>()
            f.kind shouldBe DrawingErrorKind.INVALID_REQUEST
            f.message shouldContain "section A: needs a top or side view"
        }

        "more instances than the section cap is a limit error".config(enabled = available, timeout = timeout) {
            val a = OcctKernel.makeBox(1.0, 1.0, 1.0)
            val many = (0..64).map { instance(a, Placement.translation(it * 2.0, 0.0, 0.0)) }
            val f =
                DrawingRenderer
                    .renderInstances(
                        many,
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT, DrawingView.TOP),
                        emptyList(),
                        sections = listOf(DrawingSection("A", SectionAxis.Y, 0.5)),
                    ).shouldBeInstanceOf<DrawingOutcome.Failed>()
            f.kind shouldBe DrawingErrorKind.LIMIT_EXCEEDED
        }
    })
