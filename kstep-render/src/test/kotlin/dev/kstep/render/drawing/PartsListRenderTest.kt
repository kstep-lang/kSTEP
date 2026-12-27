package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingDimensions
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
import dev.kstep.render.dxf.DrawingDxfWriter
import dev.kstep.render.parseXmlSecurely
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.png.DrawingPngWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

private val columnEdges = listOf(14.0, 26.0, 40.0, 77.0, 112.0, 140.0, 170.0)

/** ADR-0215: parts list layout and the four writers, without geometry. All texts are invented. */
class PartsListRenderTest :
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
                DrawingView.FRONT to box(ViewDirection.FRONT, 200.0, 120.0),
                DrawingView.TOP to box(ViewDirection.TOP, 200.0, 80.0),
                DrawingView.SIDE to box(ViewDirection.LEFT, 80.0, 120.0),
            )
        val a3 = DrawingSheet(SheetSize.A3)

        fun row(
            position: String,
            name: String? = "Plate",
            number: String? = "P-$position",
            purchased: String? = null,
        ) = PartsListRow(position, 2, 4, null, number, name, "Steel", purchased, false)

        fun input(rows: Int) = PartsListInput((1..rows).map { row(it.toString()) })

        fun laid(
            list: PartsListInput?,
            sheet: DrawingSheet? = a3,
            titleBlock: TitleBlock? = TitleBlock(title = "Demo"),
            scale: ScaleChoice? = ScaleChoice.Auto,
        ) = DrawingLayout.arrange(
            views,
            ProjectionMethod.FIRST_ANGLE,
            sheet,
            scale,
            titleBlock,
            DrawingDimensions.OVERALL,
            emptyList(),
            null,
            list,
        )

        "columns add up to 170 mm, rows have their heights and the grid has rows + 6 lines" {
            val rows = listOf(row("1"), row("2", name = "word ".repeat(30)), row("3"))
            val d = laid(PartsListInput(rows))
            val list = d.partsList!!
            list.rect.w shouldBe 170.0
            list.rect.h shouldBe 7.0 + 5.0 + (5.0 + 2 * 3.2) + 5.0
            list.lines.size shouldBe rows.size + 6
            list.lines.filter { it[0] == it[2] }.map { it[0] - list.rect.x } shouldBe columnEdges.dropLast(1)
            list.lines.filter { it[0] == it[2] }.all { abs(it[3] - it[1] - list.rect.h) < 1e-9 } shouldBe true
        }

        "the list sits on the title block, or on the frame without one" {
            val with = laid(input(3))
            val frame = with.frame!!
            with.partsList!!.rect.x + 170.0 shouldBe frame.x + frame.w
            with.partsList!!.rect.y + with.partsList!!.rect.h shouldBe with.titleBlock!!.rect.y
            val without = laid(input(3), titleBlock = null)
            without.partsList!!.rect.y + without.partsList!!.rect.h shouldBe frame.y + frame.h
        }

        "views and dimensions stay above the list and the automatic scale gets smaller" {
            val plain = laid(null)
            val listed = laid(input(25))
            (listed.scale.factor < plain.scale.factor) shouldBe true
            val top = listed.partsList!!.rect.y
            for (v in listed.views) ((v.offsetY - v.scale * v.projected.minY) <= top) shouldBe true
            for (dim in listed.dimensions) {
                for (l in dim.extensionLines + listOf(dim.dimensionLine)) (maxOf(l[1], l[3]) <= top) shouldBe true
            }
        }

        "a list that is too tall or a sheet without room is refused" {
            val e = shouldThrow<DrawingDoesNotFitException> { laid(input(60)) }
            e.message!! shouldContain "parts list (60 rows, 307.0 mm) does not fit sheet"
            e.message!! shouldContain "use a larger sheet"
            val a4 = DrawingSheet(SheetSize.A4, SheetOrientation.LANDSCAPE)
            shouldThrow<DrawingDoesNotFitException> { laid(input(30), a4) }
            shouldThrow<IllegalArgumentException> { laid(input(1), sheet = null) }
        }

        "a fixed scale failure names the reservation of the list" {
            val e = shouldThrow<DrawingDoesNotFitException> { laid(input(10), scale = ScaleChoice.parse("1:1")) }
            e.message!! shouldContain "title block reserves 40.0 mm; parts list reserves 57.0 mm"
        }

        "SVG: group, stroke widths, escaping, textLength only for measured text" {
            val rows = listOf(row("1", name = "<a & b>"), row("2", name = "\u0416\u0443\u043A"))
            val svg = DrawingSvgWriter.write(laid(PartsListInput(rows)))
            parseXmlSecurely(svg)
            val group = svg.substringAfter("<g id=\"parts-list\">").substringBefore("</g>")
            group shouldContain "stroke-width=\"0.7\""
            group shouldContain "stroke-width=\"0.35\""
            group shouldContain "&lt;a &amp; b&gt;</text>"
            group shouldContain ">PER PART</text>"
            val cyrillic = group.lines().single { it.contains("&#x416;") }
            cyrillic shouldNotContain "textLength"
            group.lines().single { it.contains("&lt;a") } shouldContain "lengthAdjust=\"spacingAndGlyphs\""
        }

        "PDF: the font is there without a title block and the texts are written" {
            val pdf = String(DrawingPdfWriter.write(laid(input(2), titleBlock = null)), Charsets.ISO_8859_1)
            pdf shouldContain "/BaseFont /Helvetica"
            pdf shouldContain "(PART NO.) Tj"
            pdf shouldContain "(P-2) Tj"
            pdf shouldContain "0.7 w [] 0 d"
        }

        "DXF: text height as laid out and a width factor that keeps the text in its column" {
            val rows = listOf(row("1", name = "W".repeat(60), number = "8".repeat(30)))
            val d = laid(PartsListInput(rows))
            val dxf = String(DrawingDxfWriter.write(d), Charsets.US_ASCII).split('\n')
            val factors = HashMap<String, Pair<Double, Double>>()
            var i = 0
            while (i + 1 < dxf.size) {
                if (dxf[i] == "1" && i + 3 < dxf.size && dxf[i + 2] == "41") {
                    factors[dxf[i + 1]] = dxf[i - 1].toDouble() to dxf[i + 3].toDouble()
                }
                i += 2
            }
            for (t in d.partsList!!.texts) {
                val (height, factor) = factors.getValue(t.text)
                height shouldBe t.fontSizeMm
                (1.4 * PartsListText.widthMm(t.text, height) * factor <= t.maxWidthMm + 1e-4) shouldBe true
            }
        }

        "every line fits its column with one millimetre of padding" {
            val rows = listOf(row("1", name = "Lorem ipsum ".repeat(20), purchased = "Demo seal ".repeat(8)))
            val list = laid(PartsListInput(rows)).partsList!!
            for (t in list.texts) {
                (PartsListText.widthMm(t.text, t.fontSizeMm) <= t.maxWidthMm) shouldBe true
                val right = columnEdges.first { it > t.x - list.rect.x }
                (t.x - list.rect.x + t.maxWidthMm <= right - 1.0 + 1e-9) shouldBe true
            }
        }

        "PNG: full lines never reach into the padding before a column line".config(timeout = 60.seconds) {
            val rows =
                listOf(
                    PartsListRow(
                        "1.1.1.1.1.1.1.1",
                        999_999,
                        99_999_999,
                        null,
                        "W".repeat(60),
                        "8".repeat(60),
                        "W".repeat(60),
                        "8".repeat(60),
                        false,
                    ),
                )
            val d = laid(PartsListInput(rows))
            val list = d.partsList!!
            val img = ImageIO.read(ByteArrayInputStream(DrawingPngWriter.write(d, 8000).bytes))
            val px = 8000 / d.widthMm
            var checked = 0
            for (edge in columnEdges) {
                for (step in 0..4) {
                    val x = ((list.rect.x + edge - 0.8 + step * 0.1) * px).toInt()
                    val from = ((list.rect.y + 7.6) * px).toInt()
                    for (y in from until ((list.rect.y + list.rect.h - 0.6) * px).toInt()) {
                        img.raster.getSample(x, y, 0) shouldBe 255
                        checked++
                    }
                }
            }
            (checked > 0) shouldBe true
        }

        "replaced characters give one warning for 200 rows, with at most ten positions" {
            val rows = (1..200).map { row(it.toString(), name = "\u0416\u0443\u043A") }
            val list =
                PartsListGeometry.build(
                    PartsListGeometry.measure(PartsListInput(rows)),
                    FrameRect(0.0, 0.0, 400.0, 1200.0),
                    1200.0,
                )
            list.nonWinAnsiWarnings() shouldBe
                listOf(
                    "parts list: 200 text(s) with characters outside WinAnsi replaced by '?' " +
                        "(positions 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, and 190 more)",
                )
            list.nonAsciiWarnings().size shouldBe 1
            PartsListLayout.positionList(listOf("2", "2", "3")) shouldBe "2, 3"
        }
    })
