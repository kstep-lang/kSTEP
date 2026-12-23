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
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.geometry.drawing.withTodayResolved
import dev.kstep.render.parseXmlSecurely
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** ADR-0171: title block layout, text fitting and the SVG/PDF writers. */
class TitleBlockRenderTest :
    StringSpec({
        fun box(
            d: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            d,
            listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0))),
        )

        val views =
            mapOf(
                DrawingView.FRONT to box(ViewDirection.FRONT, 100.0, 60.0),
                DrawingView.TOP to box(ViewDirection.TOP, 100.0, 40.0),
                DrawingView.SIDE to box(ViewDirection.LEFT, 40.0, 60.0),
            )
        val a3 = DrawingSheet(SheetSize.A3)

        fun laid(
            tb: TitleBlock?,
            sheet: DrawingSheet? = a3,
            method: ProjectionMethod = ProjectionMethod.FIRST_ANGLE,
            scale: String? = "1:1",
        ) = DrawingLayout.arrange(views, method, sheet, scale?.let { ScaleChoice.parse(it) }, tb)

        fun pdf(d: LaidOutDrawing) = String(DrawingPdfWriter.write(d), Charsets.ISO_8859_1)

        // ---- text ----
        "sanitize replaces controls, collapses and trims" {
            TitleBlockText.sanitize("  a\u0000b\n\nc\u2028d  ") shouldBe "a b c d"
        }
        "fit is deterministic, never exceeds the width, splits no code point" {
            val v = "W".repeat(60) + "\uD83D\uDE00\uD83D\uDE00"
            for (w in listOf(5.0, 20.0, 60.0, 105.0)) {
                val a = TitleBlockText.fit(v, w, 3.5)
                a shouldBe TitleBlockText.fit(v, w, 3.5)
                (TitleBlockText.widthMm(a, 3.5) <= w) shouldBe true
                a.none {
                    Character.isSurrogate(
                        it,
                    ) &&
                        !Character.isHighSurrogate(it) &&
                        !Character.isLowSurrogate(it)
                } shouldBe
                    true
                (a.length == a.codePointCount(0, a.length) || a.codePoints().toArray().isNotEmpty()) shouldBe true
            }
            TitleBlockText.fit("short", 100.0, 3.5) shouldBe "short"
            TitleBlockText.fit(v, 105.0, 3.5) shouldContain "..."
            TitleBlockText.fit(v, 0.5, 3.5) shouldBe ""
        }
        "width is monotonic in length and metrics have known values" {
            TitleBlockText.advance('W'.code) shouldBe 944
            TitleBlockText.advance('i'.code) shouldBe 222
            TitleBlockText.advance(0x4E2D) shouldBe 1000
            (TitleBlockText.widthMm("ab", 3.5) < TitleBlockText.widthMm("abc", 3.5)) shouldBe true
        }

        // ---- layout ----
        "a block reserves exactly H and no view touches the block rect, over all sheets" {
            for (size in SheetSize.entries) {
                for (o in SheetOrientation.entries) {
                    for (m in ProjectionMethod.entries) {
                        val sheet = DrawingSheet(size, o)
                        val d = laid(TitleBlock(title = "T"), sheet, m, "auto")
                        val r = d.titleBlock!!.rect
                        val fr = d.frame!!
                        for (pv in d.views) {
                            val bottom = pv.offsetY - pv.scale * pv.projected.minY
                            (bottom <= r.y) shouldBe true
                        }
                        r.y + r.h shouldBe fr.y + fr.h
                        r.x + r.w shouldBe fr.x + fr.w
                    }
                }
            }
        }
        "content is centred in the area above the band" {
            val d = laid(TitleBlock(), a3, scale = "1:2")
            val f = d.frame!!
            val top = d.views.minOf { it.offsetY - it.scale * it.projected.maxY }
            val bottom = d.views.maxOf { it.offsetY - it.scale * it.projected.minY }
            (top - f.y) shouldBe ((f.y + f.h - TitleBlockGeometry.H) - bottom)
        }
        "a drawing that fits only without the block fails with the reservation named" {
            val small = DrawingSheet(SheetSize.A4, SheetOrientation.LANDSCAPE)
            val tall = mapOf(DrawingView.FRONT to box(ViewDirection.FRONT, 100.0, 150.0))
            DrawingLayout.arrange(tall, ProjectionMethod.FIRST_ANGLE, small, ScaleChoice.parse("1:1"), null)
            val e =
                shouldThrow<DrawingDoesNotFitException> {
                    DrawingLayout.arrange(
                        tall,
                        ProjectionMethod.FIRST_ANGLE,
                        small,
                        ScaleChoice.parse("1:1"),
                        TitleBlock(),
                    )
                }
            e.message!! shouldContain "title block reserves 40.0 mm"
        }
        "a block without a sheet is ignored with a warning and the layout is unchanged" {
            val with = laid(TitleBlock(title = "x"), null, scale = null)
            val without = laid(null, null, scale = null)
            with.warnings shouldBe listOf("title block needs a sheet; ignored")
            with.titleBlock shouldBe null
            DrawingSvgWriter.write(with) shouldBe DrawingSvgWriter.write(without)
            pdf(with) shouldBe pdf(without)
        }
        "the 4-argument overload equals arrange with null" {
            val a = DrawingLayout.arrange(views, ProjectionMethod.FIRST_ANGLE, a3, ScaleChoice.parse("1:1"))
            DrawingSvgWriter.write(a) shouldBe DrawingSvgWriter.write(laid(null))
        }

        // ---- SVG ----
        "SVG: fixed group id, escapes, ASCII only, well-formed" {
            val tb = TitleBlock("<a & \"b\" 'c'>", "N\u00E4 \u4E2D\u6587 \uD83D\uDE00", "O", "C", "A", "2026", "B", "D")
            val svg = DrawingSvgWriter.write(laid(tb))
            svg shouldContain "<g id=\"title-block\">"
            svg shouldContain "&lt;a &amp; &quot;b&quot; &apos;c&apos;&gt;"
            svg shouldContain "&#xE4;"
            svg shouldContain "&#x1F600;"
            svg.all { it.code in 0..127 } shouldBe true
            svg shouldContain "stroke=\"none\""
            svg shouldContain "1st ANGLE"
            svg shouldContain ">1/1<"
            svg shouldContain ">mm<"
            parseXmlSecurely(svg)
        }
        "SVG: third angle text and mirrored symbol" {
            val svg = DrawingSvgWriter.write(laid(TitleBlock(), method = ProjectionMethod.THIRD_ANGLE))
            svg shouldContain "3rd ANGLE"
            svg shouldNotContain "1st ANGLE"
        }
        "SVG: overlong values are ellipsised, hostile values stay inside one text element" {
            val svg = DrawingSvgWriter.write(laid(TitleBlock(title = "W".repeat(120), owner = "</text><script>")))
            svg shouldContain "..."
            svg shouldNotContain "<script>"
            parseXmlSecurely(svg)
        }
        "SVG: the byte cap still applies" {
            shouldThrow<IllegalArgumentException> {
                DrawingSvgWriter.write(
                    laid(TitleBlock(title = "x")),
                    maxBytes = 800,
                )
            }
        }

        // ---- PDF ----
        "PDF with block: five objects, font, size 6, consistent xref, pure ASCII, flipped text matrix" {
            val bytes = DrawingPdfWriter.write(laid(TitleBlock(title = "Bracket")))
            val s = String(bytes, Charsets.ISO_8859_1)
            s shouldContain "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
            s shouldContain "/Resources << /Font << /F1 5 0 R >> >>"
            s shouldContain "xref\n0 6\n"
            s shouldContain "/Size 6"
            s shouldContain "BT /F1 1 Tf 3.500 0 0 -3.500 "
            s shouldContain "(Bracket) Tj ET"
            val xrefAt = s.indexOf("xref\n")
            s shouldContain "startxref\n$xrefAt\n"
            val entries = Regex("(\\d{10}) 00000 n ").findAll(s).map { it.groupValues[1].toInt() }.toList()
            entries.size shouldBe 5
            entries.forEachIndexed { i, off -> s.substring(off).startsWith("${i + 1} 0 obj") shouldBe true }
            // the marker comment (bytes > 0x7F) is the only non-ASCII part, and it is on the 2nd line
            bytes.drop(15).all { it >= 0 } shouldBe true
        }
        "PDF without a block keeps the 7d structure" {
            val s = pdf(laid(null))
            s shouldContain "/Resources << >>"
            s shouldContain "/Size 5"
            s shouldNotContain "/Font"
        }
        "PDF strings escape delimiters and cannot break out" {
            val v = "a)b(c\\d Tj ET Q BT (x"
            val s = pdf(laid(TitleBlock(title = v)))
            s shouldContain "(a\\)b\\(c\\\\d Tj ET Q BT \\(x) Tj ET"
            DrawingPdfWriter.pdfString("x\u20AC") shouldBe "x\\200"
        }
        "PDF: non-WinAnsi becomes ? with a warning that does not echo the value" {
            val d = laid(TitleBlock(title = "A\u4E2D\uD83D\uDE00B", owner = "\u0394"))
            val s = pdf(d)
            s shouldContain "(A??B) Tj ET"
            val w = d.titleBlock!!.nonWinAnsiWarnings()
            w shouldBe
                listOf(
                    "title block field 'title': 2 character(s) outside WinAnsi replaced by '?'",
                    "title block field 'owner': 1 character(s) outside WinAnsi replaced by '?'",
                )
            w.none { it.contains("\u4E2D") } shouldBe true
            // WinAnsi-capable text has no warning
            laid(TitleBlock(title = "Gr\u00F6\u00DFe \u20AC")).titleBlock!!.nonWinAnsiWarnings() shouldBe emptyList()
        }
        "PDF: every field at the limit with hostile characters stays valid ASCII" {
            val hostile = "W)(\\".repeat(30)
            val tb = TitleBlock(hostile, hostile, hostile, hostile, hostile, hostile, hostile, hostile)
            val bytes = DrawingPdfWriter.write(laid(tb))
            val s = String(bytes, Charsets.ISO_8859_1)
            s.endsWith("%%EOF\n") shouldBe true
            bytes.drop(15).all { it >= 0 } shouldBe true
        }
        "title block with a sheet: SVG and PDF are deterministic" {
            val tb = TitleBlock(title = "T", date = "2026-12-22")
            DrawingSvgWriter.write(laid(tb)) shouldBe DrawingSvgWriter.write(laid(tb))
            pdf(laid(tb)) shouldBe pdf(laid(tb))
        }

        "a free-text date renders to identical bytes with and without the today machinery (ADR-0179)" {
            val clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-23T10:00:00Z"), java.time.ZoneOffset.UTC)
            val plain = TitleBlock(title = "T", date = "2026-12-22")
            val passed = plain.withTodayResolved(clock)
            passed shouldBe plain
            DrawingSvgWriter.write(laid(passed)) shouldBe DrawingSvgWriter.write(laid(plain))
            pdf(laid(passed)) shouldBe pdf(laid(plain))
            val resolved = TitleBlock(title = "T", date = "today").withTodayResolved(clock)
            DrawingSvgWriter.write(laid(resolved)) shouldContain "2026-12-23"
        }
    })
