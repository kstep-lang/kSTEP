package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingScale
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
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.dxf.DrawingDxfWriter
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** ADR-0176: layout and writers of a full section, from hand-built input (no OCCT). */
class DrawingLayoutSectionTest :
    StringSpec({
        fun box(
            d: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            d,
            listOf(
                ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0)),
                ProjectedPolyline(LineKind.HIDDEN, doubleArrayOf(w / 3, h / 3, 2 * w / 3, h / 3)),
            ),
        )

        val views =
            mapOf(
                DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 20.0),
                DrawingView.TOP to box(ViewDirection.TOP, 60.0, 40.0),
            )
        val sectionDef = DrawingSection("A", SectionAxis.Y, 20.0)

        fun sectionInput(scaleUp: Double = 1.0): SectionInput {
            val w = 60.0 * scaleUp
            val outer = doubleArrayOf(0.0, 0.0, w, 0.0, w, 20.0, 0.0, 20.0)
            val hole = doubleArrayOf(25.0, 5.0, 25.0, 15.0, 35.0, 15.0, 35.0, 5.0)
            return SectionInput(
                sectionDef,
                box(ViewDirection.FRONT, w, 20.0),
                listOf(SectionFace(listOf(outer, hole))),
                DrawingView.TOP,
                sectionDef.traceIn(ViewDirection.TOP, ProjectionMethod.FIRST_ANGLE),
            )
        }

        fun layout(
            sheet: DrawingSheet? = DrawingSheet(SheetSize.A3),
            scale: ScaleChoice? = ScaleChoice.parse("1:1"),
            input: SectionInput? = sectionInput(),
            dims: DrawingDimensions? = null,
            tb: TitleBlock? = null,
        ) = DrawingLayout.arrange(views, ProjectionMethod.FIRST_ANGLE, sheet, scale, tb, dims, input)

        "without a section the 7-argument overload equals the 6-argument one" {
            val a = layout(input = null)
            val b =
                DrawingLayout.arrange(
                    views,
                    ProjectionMethod.FIRST_ANGLE,
                    DrawingSheet(SheetSize.A3),
                    ScaleChoice.parse("1:1"),
                    null,
                    null,
                )
            a.sections shouldBe emptyList()
            a.cuttingPlanes shouldBe emptyList()
            DrawingSvgWriter.write(a) shouldBe DrawingSvgWriter.write(b)
        }

        "the section view sits in its own row below all views, left-aligned, with the label above" {
            val d = layout()
            val s = d.sections.single()
            val f = s.scale
            val top = s.offsetY - f * s.projected.maxY
            val lowestView = d.views.maxOf { it.offsetY - it.scale * it.projected.minY }
            (top >= lowestView + CuttingPlaneMarks.LETTER_H) shouldBe true
            val left = s.offsetX + f * s.projected.minX
            val leftmost = d.views.minOf { it.offsetX + it.scale * it.projected.minX }
            left shouldBe (leftmost plusOrMinus 1e-6)
            s.label.text shouldBe "A-A"
            val w = TitleBlockText.widthMm("A-A", CuttingPlaneMarks.LETTER_H)
            val centre = s.label.x + w / 2
            centre shouldBe (s.offsetX + f * (s.projected.minX + s.projected.maxX) / 2 plusOrMinus 1e-6)
            (s.label.y < top) shouldBe true
        }

        "the hatch lies inside the section view bounding box and avoids the hole" {
            val d = layout()
            val s = d.sections.single()
            s.hatch.isNotEmpty() shouldBe true
            val x0 = s.offsetX + s.scale * s.projected.minX
            val x1 = s.offsetX + s.scale * s.projected.maxX
            val y0 = s.offsetY - s.scale * s.projected.maxY
            val y1 = s.offsetY - s.scale * s.projected.minY
            for (h in s.hatch) {
                for (k in listOf(0, 2)) {
                    (h[k] >= x0 - 1e-6 && h[k] <= x1 + 1e-6) shouldBe true
                    (h[k + 1] >= y0 - 1e-6 && h[k + 1] <= y1 + 1e-6) shouldBe true
                }
                val mx = (h[0] + h[2]) / 2 - s.offsetX
                val my = s.offsetY - (h[1] + h[3]) / 2
                (mx > 25.0 && mx < 35.0 && my > 5.0 && my < 15.0) shouldBe false
            }
        }

        "nothing overlaps: section view, views and the title block" {
            val d = layout(tb = TitleBlock(title = "Bracket"), dims = DrawingDimensions.OVERALL)
            val s = d.sections.single()
            val secTop = s.offsetY - s.scale * s.projected.maxY
            val secBottom = s.offsetY - s.scale * s.projected.minY
            for (v in d.views) {
                val vBottom = v.offsetY - v.scale * v.projected.minY
                (vBottom <= secTop) shouldBe true
            }
            val tbTop = d.titleBlock!!.rect.y
            (secBottom <= tbTop) shouldBe true
            for (dim in d.dimensions) {
                (dim.dimensionLine[1] <= secTop || dim.dimensionLine[1] >= secBottom) shouldBe true
            }
        }

        "a section makes the automatic scale smaller when it needs the room" {
            val big =
                mapOf(
                    DrawingView.FRONT to box(ViewDirection.FRONT, 250.0, 180.0),
                    DrawingView.TOP to box(ViewDirection.TOP, 250.0, 150.0),
                )
            val outer = doubleArrayOf(0.0, 0.0, 250.0, 0.0, 250.0, 180.0, 0.0, 180.0)
            val input =
                SectionInput(
                    sectionDef,
                    box(ViewDirection.FRONT, 250.0, 180.0),
                    listOf(SectionFace(listOf(outer))),
                    DrawingView.TOP,
                    sectionDef.traceIn(ViewDirection.TOP, ProjectionMethod.FIRST_ANGLE),
                )
            val sheet = DrawingSheet(SheetSize.A3)
            val without = DrawingLayout.arrange(big, ProjectionMethod.FIRST_ANGLE, sheet, ScaleChoice.Auto, null, null)
            val with =
                DrawingLayout.arrange(
                    big,
                    ProjectionMethod.FIRST_ANGLE,
                    sheet,
                    ScaleChoice.Auto,
                    null,
                    null,
                    input,
                )
            (with.scale.factor < without.scale.factor) shouldBe true
        }

        "a fixed scale with a section that no longer fits is an error, never clipped" {
            val big =
                mapOf(
                    DrawingView.FRONT to box(ViewDirection.FRONT, 250.0, 120.0),
                    DrawingView.TOP to box(ViewDirection.TOP, 250.0, 60.0),
                )
            val outer = doubleArrayOf(0.0, 0.0, 250.0, 0.0, 250.0, 120.0, 0.0, 180.0)
            val input =
                SectionInput(
                    sectionDef,
                    box(ViewDirection.FRONT, 250.0, 120.0),
                    listOf(SectionFace(listOf(outer))),
                    DrawingView.TOP,
                    sectionDef.traceIn(ViewDirection.TOP, ProjectionMethod.FIRST_ANGLE),
                )
            val sheet = DrawingSheet(SheetSize.A3)
            // fits without the section at 1:1 ...
            DrawingLayout
                .arrange(
                    big,
                    ProjectionMethod.FIRST_ANGLE,
                    sheet,
                    ScaleChoice.parse("1:1"),
                    null,
                    null,
                ).scale shouldBe
                DrawingScale.ONE
            // ... but not with it
            shouldThrow<DrawingDoesNotFitException> {
                DrawingLayout.arrange(
                    big,
                    ProjectionMethod.FIRST_ANGLE,
                    sheet,
                    ScaleChoice.parse("1:1"),
                    null,
                    null,
                    input,
                )
            }
        }

        "a section whose parent view is not part of the drawing is rejected" {
            val input = sectionInput()
            val bad = SectionInput(input.section, input.projected, input.faces, DrawingView.SIDE, input.trace)
            shouldThrow<IllegalArgumentException> { layout(input = bad) }
        }

        "SVG carries the cutting plane, the hatch and the section view" {
            val svg = DrawingSvgWriter.write(layout())
            svg shouldContain "<g id=\"cutting-plane-A\">"
            svg shouldContain "<g id=\"section-A\">"
            svg shouldContain "<g id=\"section-A-hatch\" stroke-width=\"0.250\">"
            svg shouldContain "stroke-dasharray=\"6 0.75 0.125 0.75\""
            svg shouldContain ">A-A</text>"
            svg shouldContain "stroke-width=\"0.700\""
        }

        "PDF has the font object, the chain dash pattern and resets the dash" {
            val pdf = String(DrawingPdfWriter.write(layout()), Charsets.ISO_8859_1)
            pdf shouldContain "/Font << /F1 5 0 R >>"
            pdf shouldContain "[6 0.75 0.125 0.75] 0 d"
            pdf shouldContain "(A-A) Tj"
            pdf shouldContain "xref\n0 6\n"
        }

        "DXF has three line types, seven layers and the hatch and section layers" {
            val dxf = String(DrawingDxfWriter.write(layout()), Charsets.US_ASCII)
            dxf shouldContain "2\nLTYPE\n70\n3\n"
            dxf shouldContain "2\nLAYER\n70\n7\n"
            dxf shouldContain "2\nHATCH\n"
            dxf shouldContain "2\nSECTION\n70\n0\n"
            dxf shouldContain "2\nDASHDOT\n"
            dxf shouldContain "8\nHATCH\n"
            dxf shouldContain "8\nSECTION\n6\nCONTINUOUS\n"
        }

        "without a section the DXF has no HATCH, SECTION or DASHDOT and keeps 2 line types and 5 layers" {
            val dxf = String(DrawingDxfWriter.write(layout(input = null)), Charsets.US_ASCII)
            dxf shouldNotContain "HATCH"
            dxf shouldNotContain "DASHDOT"
            dxf shouldNotContain "\nSECTION\n70"
            dxf shouldContain "2\nLTYPE\n70\n2\n"
            dxf shouldContain "2\nLAYER\n70\n5\n"
        }

        "section output is byte-identical to the golden files" {
            val d = layout()
            val svg = DrawingSvgWriter.write(d).toByteArray(Charsets.US_ASCII)
            val pdf = DrawingPdfWriter.write(d)
            val dxf = DrawingDxfWriter.write(d)
            val writeDir = System.getenv("KSTEP_GOLDEN_WRITE")
            if (writeDir != null) {
                java.nio.file.Files
                    .write(
                        java.nio.file.Path
                            .of(writeDir, "section-first.svg"),
                        svg,
                    )
                java.nio.file.Files
                    .write(
                        java.nio.file.Path
                            .of(writeDir, "section-first.pdf"),
                        pdf,
                    )
                java.nio.file.Files
                    .write(
                        java.nio.file.Path
                            .of(writeDir, "section-first.dxf"),
                        dxf,
                    )
            } else {
                fun golden(name: String) =
                    DrawingLayoutSectionTest::class.java
                        .getResourceAsStream(
                            "/drawing-golden/$name",
                        )!!
                        .use { it.readBytes() }
                svg shouldBe golden("section-first.svg")
                pdf shouldBe golden("section-first.pdf")
                dxf shouldBe golden("section-first.dxf")
            }
        }
    })
