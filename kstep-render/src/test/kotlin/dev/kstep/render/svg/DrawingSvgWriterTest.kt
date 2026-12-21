package dev.kstep.render.svg

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.PlacedView
import dev.kstep.render.parseXmlSecurely
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** ADR-0166 D6/D7: the writer is pure Kotlin on hand-built polylines, so a byte-exact golden is allowed here. */
class DrawingSvgWriterTest :
    StringSpec({
        val view =
            ProjectedView(
                ViewDirection.FRONT,
                listOf(
                    ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 5.5)),
                    ProjectedPolyline(LineKind.HIDDEN, doubleArrayOf(2.0, 1.0, 8.0, 1.0)),
                ),
            )
        val drawing = LaidOutDrawing(listOf(PlacedView(DrawingView.FRONT, view, 10.0, 20.0)), 30.0, 40.0)

        "golden output" {
            DrawingSvgWriter.write(drawing) shouldBe
                """<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="30.000mm" height="40.000mm" viewBox="0 0 30.000 40.000">
<g fill="none" stroke="#000" stroke-linecap="round" stroke-linejoin="round">
<g id="view-front">
<path stroke-width="0.25" stroke-dasharray="3 0.75" d="M12.000 19.000 L18.000 19.000"/>
<path stroke-width="0.5" d="M10.000 20.000 L20.000 20.000 L20.000 14.500"/>
</g>
</g>
</svg>
"""
        }

        "the output carries no text, style or font and parses as XML" {
            val svg = DrawingSvgWriter.write(drawing)
            svg shouldNotContain "<text"
            svg shouldNotContain "<style"
            svg shouldNotContain "font"
            svg shouldNotContain "script"
            parseXmlSecurely(svg)
        }

        "hidden lines are dashed and come before the visible ones" {
            val svg = DrawingSvgWriter.write(drawing)
            svg shouldContain "stroke-dasharray"
            (svg.indexOf("<path stroke-width=\"0.25\"") in 0 until svg.indexOf("<path stroke-width=\"0.5\"")) shouldBe
                true
        }

        "y is mirrored: a higher view y is a smaller sheet y" {
            val svg = DrawingSvgWriter.write(drawing)
            svg shouldContain "M10.000 20.000"
            svg shouldContain "L20.000 14.500"
        }

        "negative zero is normalised" {
            DrawingSvgWriter.num(-0.0) shouldBe "0.000"
            DrawingSvgWriter.num(-0.0004) shouldBe "0.000"
            DrawingSvgWriter.num(-1.5) shouldBe "-1.500"
        }

        "non-finite coordinates are refused" {
            shouldThrow<IllegalArgumentException> { DrawingSvgWriter.num(Double.NaN) }
            shouldThrow<IllegalArgumentException> { DrawingSvgWriter.num(Double.POSITIVE_INFINITY) }
        }

        "a small byte limit fails the write" {
            shouldThrow<IllegalArgumentException> { DrawingSvgWriter.write(drawing, maxBytes = 100) }
        }
    })
