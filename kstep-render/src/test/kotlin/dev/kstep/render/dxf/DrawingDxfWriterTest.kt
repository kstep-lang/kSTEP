package dev.kstep.render.dxf

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.drawing.DimensionTextItem
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.FrameRect
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.PlacedDimension
import dev.kstep.render.drawing.PlacedView
import dev.kstep.render.drawing.TitleBlockLayout
import dev.kstep.render.drawing.TitleBlockTextItem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.util.Locale

class DrawingDxfWriterTest :
    StringSpec({
        fun view(vararg lines: ProjectedPolyline) =
            PlacedView(DrawingView.FRONT, ProjectedView(ViewDirection.FRONT, lines.toList()), 10.0, 20.0)

        fun drawingOf(
            vararg lines: ProjectedPolyline,
            h: Double = 100.0,
            w: Double = 200.0,
        ) = LaidOutDrawing(listOf(view(*lines)), w, h)

        val visible = ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 5.5))
        val hidden = ProjectedPolyline(LineKind.HIDDEN, doubleArrayOf(2.0, 1.0, 8.0, 1.0))

        fun text(b: ByteArray) = String(b, Charsets.US_ASCII)

        /** The (code, value) pairs of a document. */
        fun pairs(b: ByteArray): List<Pair<Int, String>> {
            val lines = text(b).removeSuffix("\n").split("\n")
            (lines.size % 2) shouldBe 0
            return lines.chunked(2).map { it[0].trim().toInt() to it[1] }
        }

        /** The entities of the ENTITIES section as lists of pairs. */
        fun entities(b: ByteArray): List<List<Pair<Int, String>>> {
            val all = pairs(b)
            val start = all.indexOfFirst { it == 2 to "ENTITIES" }
            val body = all.drop(start + 1).takeWhile { it != 0 to "ENDSEC" }
            val result = mutableListOf<MutableList<Pair<Int, String>>>()
            for (p in body) if (p.first == 0) result += mutableListOf(p) else result.last() += p
            return result
        }

        fun value(
            e: List<Pair<Int, String>>,
            code: Int,
        ) = e.first { it.first == code }.second

        "sections come in a fixed order and the file ends with EOF and a single LF" {
            val s = text(DrawingDxfWriter.write(drawingOf(visible)))
            val order = listOf("HEADER", "TABLES", "BLOCKS", "ENTITIES").map { s.indexOf("0\nSECTION\n2\n$it\n") }
            order.all { it >= 0 } shouldBe true
            order shouldBe order.sorted()
            s.startsWith("0\nSECTION\n2\nHEADER\n") shouldBe true
            s.endsWith("0\nENDSEC\n0\nEOF\n") shouldBe true
            s shouldNotContain "\r"
        }

        "group code pairs are well formed" {
            val p = pairs(DrawingDxfWriter.write(drawingOf(visible, hidden)))
            p.last() shouldBe (0 to "EOF")
            val known = setOf("SECTION", "ENDSEC", "TABLE", "ENDTAB", "LTYPE", "LAYER", "STYLE", "LINE", "TEXT", "EOF")
            p.filter { it.first == 0 }.all { it.second in known } shouldBe true
        }

        "version, extents and no INSUNITS" {
            val s = text(DrawingDxfWriter.write(drawingOf(visible)))
            s shouldContain "9\n\$ACADVER\n1\nAC1009\n"
            s shouldContain "9\n\$EXTMAX\n10\n200\n20\n100\n30\n0\n"
            s shouldNotContain "INSUNITS"
        }

        "y is flipped, x is not, the view scale is applied before the flip" {
            val d =
                LaidOutDrawing(
                    listOf(
                        PlacedView(
                            DrawingView.FRONT,
                            ProjectedView(
                                ViewDirection.FRONT,
                                listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, 10.0, 5.0))),
                            ),
                            10.0,
                            30.0,
                            2.0,
                        ),
                    ),
                    200.0,
                    100.0,
                )
            val line = entities(DrawingDxfWriter.write(d)).single { it[0].second == "LINE" }
            // sheet y = 30 - 2*0 = 30 and 30 - 2*5 = 20; DXF y = 100 - y
            value(line, 10) shouldBe "10"
            value(line, 20) shouldBe "70"
            value(line, 11) shouldBe "30"
            value(line, 21) shouldBe "80"
        }

        "frame, title block and dimensions are flipped and on their layers" {
            val tb =
                TitleBlockLayout(
                    FrameRect(100.0, 60.0, 50.0, 20.0),
                    listOf(doubleArrayOf(100.0, 70.0, 150.0, 70.0)),
                    listOf(TitleBlockTextItem("title", 101.0, 75.0, 3.5, "Part", true)),
                    listOf(doubleArrayOf(0.0, 0.0, 4.0, 0.0, 4.0, 4.0)),
                    listOf(true),
                    ProjectionMethod.FIRST_ANGLE,
                )
            val dim =
                PlacedDimension(
                    "front",
                    false,
                    12.0,
                    listOf(doubleArrayOf(5.0, 10.0, 5.0, 12.0)),
                    doubleArrayOf(5.0, 11.0, 5.0, 40.0),
                    listOf(doubleArrayOf(5.0, 11.0, 6.0, 15.0, 4.0, 15.0)),
                    DimensionTextItem(3.0, 25.0, 3.5, "12", -90.0),
                )
            val d =
                LaidOutDrawing(
                    listOf(view(visible)),
                    200.0,
                    100.0,
                    frame = FrameRect(5.0, 5.0, 190.0, 90.0),
                    titleBlock = tb,
                    dimensions = listOf(dim),
                )
            val ents = entities(DrawingDxfWriter.write(d))
            val frame = ents.filter { it.any { p -> p == 8 to "FRAME" } }
            frame.size shouldBe 4
            value(frame[0], 20) shouldBe "95" // y = 5 -> 95
            ents.count { it.any { p -> p == 8 to "TITLE" } } shouldBe 4 + 1 + 3 + 1
            val t = ents.single { it[0].second == "TEXT" && it.any { p -> p == 8 to "TITLE" } }
            value(t, 20) shouldBe "25"
            value(t, 1) shouldBe "Part"
            t.none { it.first == 50 } shouldBe true
            val dimText = ents.single { it[0].second == "TEXT" && it.any { p -> p == 8 to "DIM" } }
            value(dimText, 20) shouldBe "75"
            value(dimText, 50) shouldBe "90"
            value(dimText, 40) shouldBe "3.5"
            ents.count { it.any { p -> p == 8 to "DIM" } && it[0].second == "LINE" } shouldBe 2 + 3
            val ext = ents.first { it.any { p -> p == 8 to "DIM" } }
            value(ext, 20) shouldBe "90"
            value(ext, 21) shouldBe "88"
        }

        "layers, linetypes and the table counts" {
            val s = text(DrawingDxfWriter.write(drawingOf(visible, hidden)))
            s shouldContain "0\nTABLE\n2\nLTYPE\n70\n2\n"
            s shouldContain "0\nTABLE\n2\nLAYER\n70\n5\n"
            s shouldContain "49\n3\n49\n-0.75\n"
            for (l in listOf("VISIBLE", "HIDDEN", "FRAME", "TITLE", "DIM")) s shouldContain "0\nLAYER\n2\n$l\n"
            s shouldContain "0\nLAYER\n2\nHIDDEN\n70\n0\n62\n7\n6\nDASHED\n"
            s shouldContain "0\nLAYER\n2\nVISIBLE\n70\n0\n62\n7\n6\nCONTINUOUS\n"
            val layers = entities(DrawingDxfWriter.write(drawingOf(visible, hidden))).map { value(it, 8) }.toSet()
            layers shouldBe setOf("VISIBLE", "HIDDEN")
        }

        "hidden lines come before visible ones and N points give N-1 lines" {
            val ents = entities(DrawingDxfWriter.write(drawingOf(visible, hidden)))
            ents.map { value(it, 8) } shouldBe listOf("HIDDEN", "VISIBLE", "VISIBLE")
        }

        "number formatting" {
            DrawingDxfWriter.fmt(1.0 / 3.0) shouldBe "0.333333"
            DrawingDxfWriter.fmt(1.0) shouldBe "1"
            DrawingDxfWriter.fmt(-0.0) shouldBe "0"
            DrawingDxfWriter.fmt(-1e-9) shouldBe "0"
            DrawingDxfWriter.fmt(1e7) shouldBe "10000000"
            DrawingDxfWriter.fmt(1234567.1234567) shouldBe "1234567.123457"
            DrawingDxfWriter.fmt(-2.5) shouldBe "-2.5"
            shouldThrow<IllegalArgumentException> { DrawingDxfWriter.fmt(Double.NaN) }
            shouldThrow<IllegalArgumentException> { DrawingDxfWriter.fmt(Double.POSITIVE_INFINITY) }
        }

        "output does not depend on the default locale" {
            val d = drawingOf(visible, hidden)
            val expected = DrawingDxfWriter.write(d)
            val old = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                DrawingDxfWriter.write(d).toList() shouldBe expected.toList()
            } finally {
                Locale.setDefault(old)
            }
        }

        "hostile text cannot break the pair framing" {
            DrawingDxfWriter.dxfText("a\rb\nc\u0000d\u001Be") shouldBe "a?b?c?d?e"
            DrawingDxfWriter.dxfText("\u00E4\u20AC\uD83D\uDE00x") shouldBe "???x"
            DrawingDxfWriter.dxfText("100%%d") shouldBe "100%%%d"
            DrawingDxfWriter.dxfText("x".repeat(400)).length shouldBe 255
            val tb =
                TitleBlockLayout(
                    FrameRect(0.0, 0.0, 10.0, 10.0),
                    emptyList(),
                    listOf(TitleBlockTextItem("title", 1.0, 1.0, 3.5, "a\n0\nEOF\n\u00E4", true)),
                    emptyList(),
                    emptyList(),
                    ProjectionMethod.FIRST_ANGLE,
                )
            val b = DrawingDxfWriter.write(LaidOutDrawing(listOf(view(visible)), 200.0, 100.0, titleBlock = tb))
            pairs(b).last() shouldBe (0 to "EOF")
            pairs(b).count { it == 0 to "EOF" } shouldBe 1
            b.all { it in 0x0A.toByte()..0x7E.toByte() } shouldBe true
        }

        "invalid input is rejected" {
            for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
                shouldThrow<IllegalArgumentException> { DrawingDxfWriter.write(drawingOf(visible, w = bad)) }
                shouldThrow<IllegalArgumentException> { DrawingDxfWriter.write(drawingOf(visible, h = bad)) }
            }
            shouldThrow<IllegalArgumentException> { DrawingDxfWriter.write(drawingOf(visible), 0) }
            shouldThrow<IllegalArgumentException> { DrawingDxfWriter.write(drawingOf(visible), 500) }
                .message!! shouldContain "exceeds"
        }

        "a drawing without frame, title block, dimensions or lines is valid" {
            val b = DrawingDxfWriter.write(LaidOutDrawing(emptyList(), 50.0, 50.0))
            entities(b).size shouldBe 0
            pairs(b).last() shouldBe (0 to "EOF")
        }

        "output is deterministic" {
            DrawingDxfWriter.write(drawingOf(visible, hidden)).toList() shouldBe
                DrawingDxfWriter.write(drawingOf(visible, hidden)).toList()
        }

        "non-ASCII warnings count only user fields and never echo the text" {
            val tb =
                TitleBlockLayout(
                    FrameRect(0.0, 0.0, 10.0, 10.0),
                    emptyList(),
                    listOf(
                        TitleBlockTextItem("title", 1.0, 1.0, 3.5, "Gr\u00FC\u00DFe", true),
                        TitleBlockTextItem("scale", 1.0, 1.0, 3.5, "\u00E4", false),
                        TitleBlockTextItem("owner", 1.0, 1.0, 3.5, "plain", true),
                    ),
                    emptyList(),
                    emptyList(),
                    ProjectionMethod.FIRST_ANGLE,
                )
            val w = tb.nonAsciiWarnings()
            w shouldBe listOf("title block field 'title': 2 character(s) outside ASCII replaced by '?'")
            w.single() shouldNotContain "Gr"
        }

        "DrawingFormat selects DXF by extension" {
            DrawingFormat.fromFileName("a.dxf") shouldBe DrawingFormat.DXF
            DrawingFormat.fromFileName("A.DXF") shouldBe DrawingFormat.DXF
            DrawingFormat.fromFileName("x.pdf.dxf") shouldBe DrawingFormat.DXF
            DrawingFormat.fromFileName("a.dxfx") shouldBe null
        }
    })
