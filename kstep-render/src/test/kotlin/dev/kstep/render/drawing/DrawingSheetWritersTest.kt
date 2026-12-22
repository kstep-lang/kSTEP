package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.render.parseXmlSecurely
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** ADR-0170: the writers honour sheet, frame and scale. */
class DrawingSheetWritersTest :
    StringSpec({
        val views =
            mapOf(
                DrawingView.FRONT to
                    ProjectedView(
                        dev.kstep.geometry.drawing.ViewDirection.FRONT,
                        listOf(
                            ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 100.0, 0.0, 100.0, 50.0)),
                            ProjectedPolyline(LineKind.HIDDEN, doubleArrayOf(20.0, 10.0, 80.0, 10.0)),
                        ),
                    ),
            )

        fun laid(
            sheet: DrawingSheet?,
            scale: String?,
        ) = DrawingLayout.arrange(views, ProjectionMethod.FIRST_ANGLE, sheet, scale?.let { ScaleChoice.parse(it) })

        fun text(b: ByteArray) = String(b, Charsets.ISO_8859_1)

        "SVG with a sheet: size, viewBox, frame rect and unchanged line widths" {
            val svg = DrawingSvgWriter.write(laid(DrawingSheet(SheetSize.A3), "1:2"))
            svg shouldContain "width=\"420.000mm\" height=\"297.000mm\" viewBox=\"0 0 420.000 297.000\""
            svg shouldContain
                "<rect id=\"frame\" x=\"20.000\" y=\"10.000\" width=\"390.000\" height=\"277.000\" stroke-width=\"0.7\"/>"
            svg shouldContain "stroke-width=\"0.5\""
            svg shouldContain "stroke-width=\"0.25\""
            svg shouldNotContain "<text"
            parseXmlSecurely(svg)
        }

        "SVG without a sheet has no frame" {
            DrawingSvgWriter.write(laid(null, "1:1")) shouldNotContain "frame"
        }

        "scaled coordinates agree between SVG and PDF" {
            val d = laid(DrawingSheet(SheetSize.A4), "1:2")
            val v = d.views.single()
            val x = DrawingSvgWriter.num(v.offsetX + 0.5 * 100.0)
            val y = DrawingSvgWriter.num(v.offsetY - 0.5 * 50.0)
            DrawingSvgWriter.write(d) shouldContain "L$x $y"
            text(DrawingPdfWriter.write(d)) shouldContain "$x $y l"
        }

        "PDF MediaBox equals the sheet for all sizes and orientations, with the frame operator" {
            for (size in SheetSize.entries) {
                for (o in SheetOrientation.entries) {
                    val sheet = DrawingSheet(size, o)
                    val pdf = text(DrawingPdfWriter.write(laid(sheet, null)))
                    val w = String.format(java.util.Locale.ROOT, "%.4f", sheet.widthMm * 72.0 / 25.4)
                    val h = String.format(java.util.Locale.ROOT, "%.4f", sheet.heightMm * 72.0 / 25.4)
                    pdf shouldContain "/MediaBox [0 0 $w $h]"
                    pdf shouldContain "0.7 w [] 0 d 20.000 10.000"
                    pdf shouldContain " re S\n"
                }
            }
            text(
                DrawingPdfWriter.write(laid(DrawingSheet(SheetSize.A4, SheetOrientation.PORTRAIT), null)),
            ) shouldContain
                "/MediaBox [0 0 595.2756 841.8898]"
        }

        "PDF with a sheet keeps /Length and xref correct and is deterministic" {
            val d = laid(DrawingSheet(SheetSize.A2), "auto")
            val a = DrawingPdfWriter.write(d)
            a.toList() shouldBe DrawingPdfWriter.write(d).toList()
            val s = text(a)
            val len = Regex("/Length (\\d+)").find(s)!!.groupValues[1].toInt()
            val start = s.indexOf("stream\n") + "stream\n".length
            s.substring(start, s.indexOf("\nendstream")).length shouldBe len
            val xref = Regex("startxref\n(\\d+)").find(s)!!.groupValues[1].toInt()
            s.substring(xref).startsWith("xref") shouldBe true
        }

        "line widths stay the same at any scale" {
            val a = text(DrawingPdfWriter.write(laid(DrawingSheet(SheetSize.A3), "1:5")))
            val b = text(DrawingPdfWriter.write(laid(DrawingSheet(SheetSize.A3), "1:2")))
            for (s in listOf(a, b)) {
                s shouldContain "0.5 w [] 0 d"
                s shouldContain "0.25 w [3 0.75] 0 d"
            }
        }
    })
