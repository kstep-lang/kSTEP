package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.util.Locale

class SketchVectorGeometryTest :
    StringSpec({
        val f = SketchVectorGeometry::fmt

        fun refusal(vararg sketches: List<SketchCurve>): SketchExportException =
            shouldThrow<SketchExportException> { SketchVectorGeometry.check(sketches.toList()) }

        val ok = SketchFixtures.line(0.0, 0.0, 3.0, 4.0)

        "numbers are plain decimals with at most six places, never scientific, never negative zero" {
            f(25.4) shouldBe "25.4"
            f(10.0) shouldBe "10"
            f(0.0) shouldBe "0"
            f(-0.0) shouldBe "0"
            f(-1e-9) shouldBe "0"
            f(1e-7) shouldBe "0"
            f(1e6) shouldBe "1000000"
            f(1e7) shouldBe "10000000"
            f(-12.3456789) shouldBe "-12.345679"
            f(0.1 + 0.2) shouldBe "0.3"
            f(6e-7) shouldBe "0.000001"
        }

        "the default locale never changes the output" {
            val saved = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                f(1234567.5) shouldBe "1234567.5"
                SketchDxfWriter.write(listOf(listOf(SketchFixtures.line(0.0, 0.0, 1234.5, 0.25)))) shouldContain
                    "1234.5\r\n"
                SketchSvgWriter.write(listOf(listOf(SketchFixtures.line(0.0, 0.0, 1234.5, 0.25)))) shouldNotContain ","
            } finally {
                Locale.setDefault(saved)
            }
        }

        "angles are normalised into [0, 360)" {
            SketchVectorGeometry.normalize(-90.0) shouldBe 270.0
            SketchVectorGeometry.normalize(360.0) shouldBe 0.0
            SketchVectorGeometry.normalize(359.9999999) shouldBe 0.0
            SketchVectorGeometry.normalize(725.0) shouldBe 5.0
        }

        "a clockwise arc is the counter-clockwise arc from its end to its start" {
            val cw = VectorTestSupport.arc(0.0, 0.0, 1.0, 0.0, 90.0, ccw = false)
            val a = SketchVectorGeometry.ccwArc(cw)
            a.startDeg shouldBe (90.0 plusOrMinus 1e-6)
            a.endDeg shouldBe (0.0 plusOrMinus 1e-6)
            a.spanDeg shouldBe (270.0 plusOrMinus 1e-6)
            val ccw = SketchVectorGeometry.ccwArc(VectorTestSupport.arc(0.0, 0.0, 1.0, 350.0, 10.0, ccw = true))
            ccw.startDeg shouldBe (350.0 plusOrMinus 1e-6)
            ccw.spanDeg shouldBe (20.0 plusOrMinus 1e-6)
        }

        "bounds use the true arc extents, not only the end points" {
            // upper half circle from (1,0) to (-1,0): the top (0,1) is inside the span
            val b = SketchVectorGeometry.bounds(listOf(listOf(VectorTestSupport.arc(0.0, 0.0, 1.0, 0.0, 180.0, true))))
            b.maxY shouldBe (1.0 plusOrMinus 1e-9)
            b.minY shouldBe (0.0 plusOrMinus 1e-9)
            b.minX shouldBe (-1.0 plusOrMinus 1e-9)
            // the same half circle clockwise from (1,0) to (-1,0) goes through the bottom
            val c = SketchVectorGeometry.bounds(listOf(listOf(VectorTestSupport.arc(0.0, 0.0, 1.0, 0.0, 180.0, false))))
            c.minY shouldBe (-1.0 plusOrMinus 1e-9)
            c.maxY shouldBe (0.0 plusOrMinus 1e-9)
            val d = SketchVectorGeometry.bounds(listOf(listOf(SketchCurve.Circle(ProfilePoint(5.0, 5.0), 2.0))))
            d.minX shouldBe 3.0
            d.maxY shouldBe 7.0
        }

        "the guard refuses what the AP242 export refuses, with the curve index and kind" {
            refusal(emptyList()).kind shouldBe SketchExportErrorKind.EMPTY
            SketchVectorGeometry.let { g ->
                shouldThrow<SketchExportException> { g.check(emptyList()) }.kind shouldBe SketchExportErrorKind.EMPTY
            }
            refusal(listOf(ok, SketchFixtures.line(0.0, 0.0, Double.NaN, 1.0))).let {
                it.kind shouldBe SketchExportErrorKind.NON_FINITE
                it.message shouldContain "curve 1 (line)"
            }
            refusal(listOf(SketchFixtures.line(0.0, 0.0, Double.POSITIVE_INFINITY, 1.0))).kind shouldBe
                SketchExportErrorKind.NON_FINITE
            refusal(listOf(SketchFixtures.line(0.0, 0.0, 1.0000001e7, 1.0))).kind shouldBe
                SketchExportErrorKind.OUT_OF_RANGE
            refusal(listOf(SketchCurve.Circle(ProfilePoint(0.0, 0.0), 0.0))).kind shouldBe
                SketchExportErrorKind.OUT_OF_RANGE
            refusal(listOf(SketchFixtures.line(1.0, 1.0, 1.0, 1.0))).kind shouldBe SketchExportErrorKind.DEGENERATE
            refusal(listOf(VectorTestSupport.arc(0.0, 0.0, 1.0, 10.0, 10.0, true))).kind shouldBe
                SketchExportErrorKind.DEGENERATE
            val off = SketchCurve.Arc(ProfilePoint(0.0, 0.0), ProfilePoint(1.0, 0.0), ProfilePoint(0.0, 2.0), 1.0, true)
            refusal(listOf(off)).kind shouldBe SketchExportErrorKind.DEGENERATE
        }

        "limits: curves per sketch, curves in total and an empty sketch" {
            refusal(
                List(Ap242SketchExporter.MAX_CURVES + 1) { SketchFixtures.line(0.0, 0.0, 1.0 + it, 1.0) },
            ).kind shouldBe
                SketchExportErrorKind.LIMIT_EXCEEDED
            val full = List(Ap242SketchExporter.MAX_CURVES) { SketchFixtures.line(0.0, 0.0, 1.0 + it, 1.0) }
            refusal(full, full, full, full, full, full).kind shouldBe SketchExportErrorKind.LIMIT_EXCEEDED
            refusal(emptyList<SketchCurve>()).kind shouldBe SketchExportErrorKind.EMPTY
            refusal(listOf(ok), emptyList()).message shouldContain "sketch 2: "
        }

        "an unsupported element fails closed with a fixed message" {
            val e = shouldThrow<SketchExportException> { SketchVectorGeometry.unsupported("spline") }
            e.kind shouldBe SketchExportErrorKind.UNSUPPORTED_ELEMENT
            e.message shouldBe "sketch element spline is not supported by the DXF/SVG export; nothing was written"
        }
    })
