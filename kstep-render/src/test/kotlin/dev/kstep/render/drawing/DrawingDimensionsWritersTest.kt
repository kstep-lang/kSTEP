package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingDimensions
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
import dev.kstep.render.parseXmlSecurely
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** ADR-0172: SVG and PDF output of the overall dimensions. */
class DrawingDimensionsWritersTest :
    StringSpec({
        val views =
            mapOf(
                DrawingView.FRONT to
                    ProjectedView(
                        ViewDirection.FRONT,
                        listOf(
                            ProjectedPolyline(
                                LineKind.VISIBLE,
                                doubleArrayOf(0.0, 0.0, 100.0, 0.0, 100.0, 60.0, 0.0, 60.0, 0.0, 0.0),
                            ),
                        ),
                    ),
            )

        fun laid(
            sheet: DrawingSheet?,
            tb: TitleBlock? = null,
            dims: DrawingDimensions? = DrawingDimensions.OVERALL,
        ) = DrawingLayout.arrange(
            views,
            ProjectionMethod.FIRST_ANGLE,
            sheet,
            ScaleChoice.parse("1:1")?.takeIf { sheet != null },
            tb,
            dims,
        )

        fun pdf(d: LaidOutDrawing) = String(DrawingPdfWriter.write(d), Charsets.ISO_8859_1)

        "SVG: dimension group with paths, arrowheads, upright and rotated text" {
            val svg = DrawingSvgWriter.write(laid(DrawingSheet(SheetSize.A3)))
            svg shouldContain "<g id=\"dimensions\" stroke-width=\"0.250\">"
            svg shouldContain ">100</text>"
            svg shouldContain ">60</text>"
            svg shouldContain "transform=\"rotate(-90 "
            svg shouldContain "<path fill=\"#000\" stroke=\"none\" d=\"M"
            parseXmlSecurely(svg)
        }

        "SVG without dimensions has no dimensions group and no text" {
            val svg = DrawingSvgWriter.write(laid(DrawingSheet(SheetSize.A3), dims = null))
            svg shouldNotContain "dimensions"
            svg shouldNotContain "<text"
        }

        "PDF without a title block but with dimensions has the font object and a valid xref" {
            for (sheet in listOf<DrawingSheet?>(null, DrawingSheet(SheetSize.A3))) {
                val text = pdf(laid(sheet))
                text shouldContain "/Resources << /Font << /F1 5 0 R >> >>"
                text shouldContain "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica"
                text shouldContain "xref\n0 6\n"
                text shouldContain "trailer\n<< /Size 6 /Root 1 0 R >>"
                // every xref offset points at "<n> 0 obj"
                val xrefStart = text.indexOf("startxref\n") + "startxref\n".length
                text
                    .substring(xrefStart)
                    .trim()
                    .removeSuffix("%%EOF")
                    .trim()
                    .toInt() shouldBe text.indexOf("xref\n0 6")
                val entries = Regex("(\\d{10}) 00000 n ").findAll(text).map { it.groupValues[1].toInt() }.toList()
                entries.size shouldBe 5
                entries.forEachIndexed { i, off -> text.substring(off).startsWith("${i + 1} 0 obj\n") shouldBe true }
            }
        }

        "PDF without dimensions and without a title block still has four objects" {
            val text = pdf(laid(DrawingSheet(SheetSize.A3), dims = null))
            text shouldContain "xref\n0 5\n"
            text shouldContain "/Resources << >>"
            text shouldNotContain "/Font"
        }

        "PDF: fill operator, upright and rotated text matrices" {
            val d = laid(DrawingSheet(SheetSize.A3))
            val text = pdf(d)
            text shouldContain " h f\n"
            text shouldContain "0.250 w [] 0 d\n"
            val dims = d.dimensions
            val h = dims.first { it.horizontal }.text
            val v = dims.first { !it.horizontal }.text
            val n = DrawingSvgWriter::num
            text shouldContain "BT /F1 1 Tf 3.500 0 0 -3.500 ${n(h.x)} ${n(h.y)} Tm (100) Tj ET\n"
            text shouldContain "BT /F1 1 Tf 0 -3.500 -3.500 0 ${n(v.x)} ${n(v.y)} Tm (60) Tj ET\n"
        }

        "PDF with title block and dimensions share one font object" {
            val text = pdf(laid(DrawingSheet(SheetSize.A3), TitleBlock(title = "Bracket")))
            text shouldContain "xref\n0 6\n"
            Regex("/Type /Font").findAll(text).count() shouldBe 1
            text shouldContain "(100) Tj"
            text shouldContain "(Bracket) Tj"
        }

        "text escaping reuses the title block helpers for hostile strings" {
            DrawingSvgWriter.xmlText("<a&\"b'>") shouldBe "&lt;a&amp;&quot;b&apos;&gt;"
            DrawingPdfWriter.pdfString("(a)\\") shouldBe "\\(a\\)\\\\"
        }

        "the byte limit still triggers with dimensions" {
            val d = laid(DrawingSheet(SheetSize.A3))
            shouldThrow<IllegalArgumentException> { DrawingSvgWriter.write(d, 300) }
            shouldThrow<IllegalArgumentException> { DrawingPdfWriter.write(d, 300) }
        }

        "output is deterministic" {
            val a = DrawingSvgWriter.write(laid(DrawingSheet(SheetSize.A3)))
            val b = DrawingSvgWriter.write(laid(DrawingSheet(SheetSize.A3)))
            a shouldBe b
        }
    })
