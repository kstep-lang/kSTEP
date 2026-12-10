package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

class SketchSvgWriterTest :
    StringSpec({
        val v = VectorTestSupport

        fun svg(vararg sketches: List<SketchCurve>) = SketchSvgWriter.write(sketches.toList())

        "the document is well-formed XML with the millimetre size and a flipped viewBox" {
            val text = svg(listOf(SketchFixtures.line(0.0, 0.0, 10.0, 5.0)))
            val doc = v.parseSvg(text)
            val root = doc.documentElement
            root.tagName shouldBe "svg"
            root.getAttribute("width") shouldBe "10mm"
            root.getAttribute("height") shouldBe "5mm"
            root.getAttribute("viewBox") shouldBe "0 -5 10 5"
        }

        "y is negated on every coordinate and round-trips" {
            val text = svg(listOf(SketchFixtures.line(0.0, 0.0, 10.0, 5.0), SketchFixtures.line(2.0, 7.0, 3.0, 7.0)))
            val lines = v.elements(v.parseSvg(text), "line")
            lines[0].getAttribute("y1") shouldBe "0"
            lines[0].getAttribute("y2") shouldBe "-5"
            lines[1].getAttribute("y1") shouldBe "-7"
            // un-flip
            -lines[1].getAttribute("y2").toDouble() shouldBe 7.0
            v.parseSvg(text).documentElement.getAttribute("viewBox") shouldBe "0 -7 10 7"
        }

        "the viewBox starts at minX and minus maxY, also off the origin and with negative coordinates" {
            val text = svg(listOf(SketchFixtures.line(-3.0, -4.0, 5.0, 2.0)))
            v.parseSvg(text).documentElement.getAttribute("viewBox") shouldBe "-3 -2 8 6"
        }

        "a circle is a circle with the flipped centre" {
            val c =
                v
                    .elements(
                        v.parseSvg(svg(listOf(SketchCurve.Circle(ProfilePoint(3.0, 4.0), 2.0)))),
                        "circle",
                    ).single()
            c.getAttribute("cx") shouldBe "3"
            c.getAttribute("cy") shouldBe "-4"
            c.getAttribute("r") shouldBe "2"
        }

        "arc flags for all four direction and size combinations" {
            fun flags(
                from: Double,
                to: Double,
                ccw: Boolean,
            ): Pair<Int, Int> {
                val p = v.elements(v.parseSvg(svg(listOf(v.arc(0.0, 0.0, 1.0, from, to, ccw)))), "path").single()
                val a = v.svgArc(p)
                return a.large to a.sweep
            }
            flags(0.0, 90.0, true) shouldBe (0 to 0)
            flags(0.0, 90.0, false) shouldBe (1 to 1)
            flags(0.0, 270.0, true) shouldBe (1 to 0)
            flags(0.0, 270.0, false) shouldBe (0 to 1)
            // exactly 180 degrees: large 0, the sweep flag decides
            flags(0.0, 180.0, true) shouldBe (0 to 0)
            flags(0.0, 180.0, false) shouldBe (0 to 1)
        }

        "the SVG arc recovers the sketch arc: centre and span (endpoint to centre conversion, F.6.5)" {
            val cases =
                listOf(
                    v.arc(3.0, -2.0, 5.0, 0.0, 90.0, true),
                    v.arc(3.0, -2.0, 5.0, 0.0, 90.0, false),
                    v.arc(3.0, -2.0, 5.0, 10.0, 280.0, true),
                    v.arc(3.0, -2.0, 5.0, 10.0, 280.0, false),
                    v.arc(-1.0, 4.0, 2.0, 100.0, 220.0, true),
                    v.arc(-1.0, 4.0, 2.0, 100.0, 220.0, false),
                    v.arc(0.0, 0.0, 1.0, 350.0, 20.0, true),
                    v.arc(0.0, 0.0, 1.0, 350.0, 20.0, false),
                    v.arc(0.0, 0.0, 1.0, 0.0, 180.0, true),
                    v.arc(0.0, 0.0, 1.0, 0.0, 180.0, false),
                )
            for (arc in cases) {
                val path = v.elements(v.parseSvg(svg(listOf(arc))), "path").single()
                val form = v.centreForm(v.svgArc(path))
                v.near(form.cx, arc.center.x) shouldBe true
                // SVG space has y negated
                v.near(form.cy, -arc.center.y) shouldBe true
                val expectedSpan = SketchVectorGeometry.ccwArc(arc).spanDeg
                v.near(kotlin.math.abs(form.sweepDeg), expectedSpan, 1e-4) shouldBe true
                // sweep 0 turns negative in SVG space (counter-clockwise on screen), sweep 1 positive
                (form.sweepDeg < 0) shouldBe arc.ccw
            }
        }

        "the bounds follow the true arc extent" {
            // upper half circle, ccw from (1,0) to (-1,0): height 1, not 0
            val root = v.parseSvg(svg(listOf(v.arc(0.0, 0.0, 1.0, 0.0, 180.0, true)))).documentElement
            root.getAttribute("height") shouldBe "1mm"
            root.getAttribute("viewBox") shouldBe "-1 -1 2 1"
        }

        "several sketches are groups sketch-1 and sketch-2 in one file" {
            val doc =
                v.parseSvg(
                    svg(
                        listOf(SketchFixtures.line(0.0, 0.0, 1.0, 0.0)),
                        listOf(SketchFixtures.line(0.0, 1.0, 1.0, 1.0)),
                    ),
                )
            v.elements(doc, "g").map { it.getAttribute("id") }.filter { it.isNotEmpty() } shouldBe
                listOf("sketch-1", "sketch-2")
            v.elements(doc, "line").size shouldBe 2
        }

        "units stay millimetres, no scientific notation, no negative zero" {
            val text =
                svg(listOf(SketchFixtures.line(0.0, 0.0, 25.4, 1e-7 + 1.0), SketchFixtures.line(0.0, 0.0, 1e6, 5.0)))
            text shouldContain "x2=\"25.4\""
            text shouldContain "width=\"1000000mm\""
            Regex("[0-9][eE][-+0-9]").containsMatchIn(text) shouldBe false
            text shouldNotContain "-0\""
            text shouldNotContain "-0 "
        }

        "output is deterministic and carries no user text" {
            val curves = listOf(SketchFixtures.line(0.0, 0.0, 1.0, 1.0))
            val a = SketchSvgWriter.writeAssignments(listOf(SketchAssignment(SketchFixtures.pd(), curves, "<evil>")))
            a shouldBe SketchSvgWriter.writeAssignments(listOf(SketchAssignment(SketchFixtures.pd(), curves, "other")))
            a shouldNotContain "evil"
            svg(curves) shouldBe svg(curves)
        }

        "hostile numbers are refused" {
            shouldThrow<SketchExportException> { SketchSvgWriter.write(emptyList()) }.kind shouldBe
                SketchExportErrorKind.EMPTY
            shouldThrow<SketchExportException> {
                svg(listOf(SketchFixtures.line(0.0, 0.0, Double.NEGATIVE_INFINITY, 0.0)))
            }.kind shouldBe SketchExportErrorKind.NON_FINITE
            shouldThrow<SketchExportException> {
                svg(listOf(SketchCurve.Circle(ProfilePoint(0.0, 0.0), 1e8)))
            }.kind shouldBe SketchExportErrorKind.OUT_OF_RANGE
        }
    })
