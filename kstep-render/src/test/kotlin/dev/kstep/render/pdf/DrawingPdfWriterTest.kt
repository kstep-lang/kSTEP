package dev.kstep.render.pdf

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.PlacedView
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

class DrawingPdfWriterTest :
    StringSpec({
        fun drawingOf(vararg lines: ProjectedPolyline): LaidOutDrawing =
            LaidOutDrawing(
                listOf(PlacedView(DrawingView.FRONT, ProjectedView(ViewDirection.FRONT, lines.toList()), 10.0, 20.0)),
                30.0,
                40.0,
            )

        val visible = ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 5.5))
        val hidden = ProjectedPolyline(LineKind.HIDDEN, doubleArrayOf(2.0, 1.0, 8.0, 1.0))
        val drawing = drawingOf(visible, hidden)

        fun text(b: ByteArray) = String(b, Charsets.ISO_8859_1)

        "header carries the binary marker and the file ends with EOF" {
            val b = DrawingPdfWriter.write(drawing)
            b.take(15) shouldBe
                listOf(
                    0x25,
                    0x50,
                    0x44,
                    0x46,
                    0x2D,
                    0x31,
                    0x2E,
                    0x34,
                    0x0A,
                    0x25,
                    0xE2,
                    0xE3,
                    0xCF,
                    0xD3,
                    0x0A,
                ).map { it.toByte() }
            text(b).endsWith("%%EOF\n") shouldBe true
        }

        "xref offsets point at the objects and entries are 20 bytes" {
            val s = text(DrawingPdfWriter.write(drawing))
            val startxref = s.substringAfter("startxref\n").substringBefore("\n").toInt()
            s.substring(startxref).startsWith("xref\n0 5\n") shouldBe true
            val entries =
                s
                    .substring(startxref)
                    .lines()
                    .drop(2)
                    .take(5)
            entries.forEach { it.length shouldBe 19 } // plus LF = 20 bytes
            for (n in 1..4) {
                val off = entries[n].substring(0, 10).toInt()
                s.substring(off).startsWith("$n 0 obj") shouldBe true
            }
            s shouldContain "/Size 5"
            s shouldContain "/Count 1"
            Regex("/Type /Page\\b(?!s)").findAll(s).count() shouldBe 1
        }

        "MediaBox is the drawing size in points" {
            val s = text(DrawingPdfWriter.write(drawing))
            s shouldContain "/MediaBox [0 0 85.0394 113.3858]"
        }

        "Length equals the stream bytes" {
            val s = text(DrawingPdfWriter.write(drawing))
            val len = Regex("/Length (\\d+)").find(s)!!.groupValues[1].toInt()
            val stream = s.substringAfter("stream\n").substringBefore("\nendstream")
            stream.length shouldBe len
        }

        "deterministic and free of info, id, dates and fonts" {
            val a = DrawingPdfWriter.write(drawing)
            a.toList() shouldBe DrawingPdfWriter.write(drawing).toList()
            val s = text(a)
            for (k in listOf("/Info", "/ID", "/CreationDate", "/Font")) s shouldNotContain k
        }

        "hidden lines are dashed and come first, coordinates mirror the SVG" {
            val s = text(DrawingPdfWriter.write(drawing))
            s shouldContain "[3 0.75] 0 d"
            (s.indexOf("[3 0.75] 0 d") < s.indexOf("0.5 w")) shouldBe true
            s shouldContain "10.000 20.000 m\n20.000 20.000 l\n20.000 14.500 l\nS"
            s shouldContain "12.000 19.000 m\n18.000 19.000 l\nS"
        }

        "no dash operator without hidden lines" {
            text(DrawingPdfWriter.write(drawingOf(visible))) shouldNotContain "[3 0.75]"
        }

        "oversize, bad limit and non-finite input are rejected" {
            shouldThrow<IllegalArgumentException> { DrawingPdfWriter.write(drawing, 50) }
            shouldThrow<IllegalArgumentException> { DrawingPdfWriter.write(drawing, 0) }
            shouldThrow<IllegalArgumentException> {
                DrawingPdfWriter.write(
                    drawingOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, Double.NaN, 1.0))),
                )
            }
            shouldThrow<IllegalArgumentException> {
                DrawingPdfWriter.write(
                    drawingOf(
                        ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, Double.POSITIVE_INFINITY, 1.0)),
                    ),
                )
            }
        }

        "PdfStrings escapes and refuses wide characters" {
            PdfStrings.escapeLiteral("a(b)c\\d\r\n") shouldBe "a\\(b\\)c\\\\d\\r\\n"
            PdfStrings.escapeLiteral("\u00FF") shouldBe "\u00FF"
            val ex = shouldThrow<IllegalArgumentException> { PdfStrings.escapeLiteral("x\u10E5") }
            ex.message!!.contains("\u10E5") shouldBe false
            shouldThrow<IllegalArgumentException> { PdfStrings.escapeLiteral("\uD83D\uDE00") }
        }

        "DrawingFormat resolves by the final extension, case-insensitively" {
            DrawingFormat.fromFileName("a.pdf") shouldBe DrawingFormat.PDF
            DrawingFormat.fromFileName("a.PDF") shouldBe DrawingFormat.PDF
            DrawingFormat.fromFileName("a.Pdf") shouldBe DrawingFormat.PDF
            DrawingFormat.fromFileName("a.svg") shouldBe DrawingFormat.SVG
            DrawingFormat.fromFileName("a.txt") shouldBe null
            DrawingFormat.fromFileName("a.pdf.exe") shouldBe null
            DrawingFormat.fromFileName("pdf") shouldBe null
        }
    })
