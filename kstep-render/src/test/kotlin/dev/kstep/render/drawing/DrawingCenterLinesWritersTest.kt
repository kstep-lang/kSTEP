package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.SectionFace
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.ViewCenterItem
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.dxf.DrawingDxfWriter
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path

/** ADR-0180: the three writers and the layout wiring of the centre lines, from hand-built input (no OCCT). */
class DrawingCenterLinesWritersTest :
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
                DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 40.0),
                DrawingView.TOP to box(ViewDirection.TOP, 60.0, 30.0),
            )
        val frontItems = listOf<ViewCenterItem>(ViewCenterItem.Line(30.0, 0.0, 30.0, 40.0))
        val topItems =
            listOf<ViewCenterItem>(ViewCenterItem.Cross(30.0, 15.0, 8.0), ViewCenterItem.Cross(10.0, 15.0, 2.0))
        val input = CenterlineInput(mapOf(DrawingView.FRONT to frontItems, DrawingView.TOP to topItems))

        fun sectionInput(
            name: String,
            axis: SectionAxis,
            offset: Double,
        ): SectionInput {
            val def = DrawingSection(name, axis, offset)
            val outer = doubleArrayOf(0.0, 0.0, 60.0, 0.0, 60.0, 40.0, 0.0, 40.0)
            return SectionInput(
                def,
                box(ViewDirection.FRONT, 60.0, 40.0),
                listOf(SectionFace(listOf(outer))),
                DrawingView.TOP,
                def.traceIn(ViewDirection.TOP, ProjectionMethod.FIRST_ANGLE),
            )
        }

        fun layout(
            sections: List<SectionInput> = emptyList(),
            centerlines: CenterlineInput? = input,
        ) = DrawingLayout.arrange(
            views,
            ProjectionMethod.FIRST_ANGLE,
            DrawingSheet(SheetSize.A3),
            ScaleChoice.parse("1:1"),
            null,
            null,
            sections,
            centerlines,
        )

        "the layout holds one entry per view with items" {
            val d = layout()
            d.centerlines.size shouldBe 2
            d.centerlines[0].segments.size shouldBe 1
            d.centerlines[1].segments.size shouldBe 4
            d.centerlines[1].solidSegments.size shouldBe 4
        }

        "SVG writes the dashed group, the solid group and a title" {
            val svg = DrawingSvgWriter.write(layout())
            svg shouldContain
                "<g id=\"centerlines\" stroke-width=\"0.250\" stroke-dasharray=\"6 0.75 0.125 0.75\">\n<title>Centre lines</title>"
            svg shouldContain "<g id=\"centerlines-solid\" stroke-width=\"0.250\">"
            svg.all { it.code < 128 } shouldBe true
        }

        "without the option nothing is written in any writer, even with an empty input" {
            val plain = layout(centerlines = null)
            val empty = layout(centerlines = CenterlineInput(emptyMap()))
            val svgPlain = DrawingSvgWriter.write(plain)
            svgPlain shouldNotContain "centerlines"
            DrawingSvgWriter.write(empty) shouldBe svgPlain
            DrawingPdfWriter.write(empty).toList() shouldBe DrawingPdfWriter.write(plain).toList()
            DrawingDxfWriter.write(empty).toList() shouldBe DrawingDxfWriter.write(plain).toList()
            String(DrawingDxfWriter.write(plain), Charsets.US_ASCII).let {
                it shouldNotContain "CENTER"
            }
        }

        "PDF draws each segment as its own subpath with the chain dash" {
            val pdf = String(DrawingPdfWriter.write(layout()), Charsets.ISO_8859_1)
            pdf shouldContain "0.250 w [6 0.75 0.125 0.75] 0 d\n"
            Regex("""\d+\.\d{3} \d+\.\d{3} m \d+\.\d{3} \d+\.\d{3} l S\n""").containsMatchIn(pdf) shouldBe true
            pdf shouldContain "0.250 w [] 0 d\n"
        }

        fun tableCount(
            dxf: String,
            table: String,
        ): Int {
            val lines = dxf.split("\n")
            val idx = lines.indices.first { lines[it] == table && lines[it - 1] == "2" && lines[it - 2] == "TABLE" }
            return lines[idx + 2].toInt()
        }

        "DXF table counts for no/sections times no/centre lines are 2, 3, 3 and 4 (linetypes)" {
            val sec = sectionInput("A", SectionAxis.Y, 20.0)
            val none = String(DrawingDxfWriter.write(layout(centerlines = null)), Charsets.US_ASCII)
            val onlyCenter = String(DrawingDxfWriter.write(layout()), Charsets.US_ASCII)
            val onlySection = String(DrawingDxfWriter.write(layout(listOf(sec), null)), Charsets.US_ASCII)
            val both = String(DrawingDxfWriter.write(layout(listOf(sec))), Charsets.US_ASCII)
            tableCount(none, "LTYPE") shouldBe 2
            tableCount(onlyCenter, "LTYPE") shouldBe 3
            tableCount(onlySection, "LTYPE") shouldBe 3
            tableCount(both, "LTYPE") shouldBe 4
            tableCount(none, "LAYER") shouldBe 5
            tableCount(onlyCenter, "LAYER") shouldBe 6
            tableCount(onlySection, "LAYER") shouldBe 7
            tableCount(both, "LAYER") shouldBe 8
            onlyCenter shouldContain "CENTERLINES"
            onlyCenter shouldContain "Long dash dot (centre line)"
        }

        "DXF centre-line entities are plain lines on the CENTERLINES layer" {
            val dxf = String(DrawingDxfWriter.write(layout()), Charsets.US_ASCII)
            val entities = dxf.substringAfter("ENTITIES")
            Regex("""0\nLINE\n8\nCENTERLINES\n""").findAll(entities).count() shouldBe 5 + 4
            entities shouldContain "8\nCENTERLINES\n6\nCONTINUOUS\n"
        }

        "a section view gets its own centre lines by name and they are drawn after the section" {
            val sec = sectionInput("A", SectionAxis.Y, 20.0)
            val withSection =
                CenterlineInput(
                    mapOf(DrawingView.FRONT to frontItems),
                    mapOf("A" to listOf(ViewCenterItem.Line(0.0, 20.0, 60.0, 20.0))),
                )
            val d = layout(listOf(sec), withSection)
            d.centerlines.size shouldBe 2
            val svg = DrawingSvgWriter.write(d)
            svg.indexOf("id=\"centerlines\"") shouldBe svg.lastIndexOf("id=\"centerlines\"")
            (svg.indexOf("id=\"centerlines\"") > svg.indexOf("id=\"section-A\"")) shouldBe true
        }

        "a centre line along the cutting-plane chain is suppressed in the parent view" {
            val sec = sectionInput("A", SectionAxis.Y, 20.0)
            // trace in TOP for plane y = 20 is a horizontal line at view y = 20 (horizontal chain)
            val onChain = CenterlineInput(mapOf(DrawingView.TOP to listOf(ViewCenterItem.Line(0.0, 20.0, 60.0, 20.0))))
            layout(listOf(sec), onChain).centerlines.size shouldBe 0
            val offChain = CenterlineInput(mapOf(DrawingView.TOP to listOf(ViewCenterItem.Line(0.0, 10.0, 60.0, 10.0))))
            layout(listOf(sec), offChain).centerlines.size shouldBe 1
        }

        "golden: the cylinder with a cross hole renders byte-identical" {
            val front =
                listOf<ViewCenterItem>(
                    ViewCenterItem.Line(30.0, 0.0, 30.0, 40.0),
                    ViewCenterItem.Line(0.0, 20.0, 60.0, 20.0),
                )
            val top =
                listOf<ViewCenterItem>(ViewCenterItem.Cross(30.0, 15.0, 8.0), ViewCenterItem.Cross(10.0, 15.0, 2.0))
            val d = layout(centerlines = CenterlineInput(mapOf(DrawingView.FRONT to front, DrawingView.TOP to top)))
            val svg = DrawingSvgWriter.write(d).toByteArray(Charsets.US_ASCII)
            val writeDir = System.getenv("KSTEP_GOLDEN_WRITE")
            if (writeDir != null) {
                Files.write(Path.of(writeDir, "cylinder-cross-hole-centerlines.svg"), svg)
            } else {
                val golden =
                    DrawingCenterLinesWritersTest::class.java
                        .getResourceAsStream("/drawing-golden/cylinder-cross-hole-centerlines.svg")!!
                        .use { it.readBytes() }
                svg shouldBe golden
            }
        }
    })
