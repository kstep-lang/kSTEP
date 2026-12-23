package dev.kstep.render.drawing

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
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.dxf.DrawingDxfWriter
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** ADR-0178: several sections on one drawing, from hand-built input (no OCCT). */
class DrawingLayoutMultiSectionTest :
    StringSpec({
        fun box(
            d: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            d,
            listOf(
                ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0)),
            ),
        )

        val views =
            mapOf(
                DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 20.0),
                DrawingView.TOP to box(ViewDirection.TOP, 60.0, 40.0),
            )

        fun input(
            name: String,
            axis: SectionAxis,
            offset: Double,
            parent: DrawingView,
            w: Double = 60.0,
            h: Double = 20.0,
        ): SectionInput {
            val def = DrawingSection(name, axis, offset)
            val outer = doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h)
            val hole = doubleArrayOf(w * 0.4, h * 0.25, w * 0.4, h * 0.75, w * 0.6, h * 0.75, w * 0.6, h * 0.25)
            return SectionInput(
                def,
                box(ViewDirection.FRONT, w, h),
                listOf(SectionFace(listOf(outer, hole))),
                parent,
                def.traceIn(
                    if (parent ==
                        DrawingView.TOP
                    ) {
                        ViewDirection.TOP
                    } else {
                        ViewDirection.FRONT
                    },
                    ProjectionMethod.FIRST_ANGLE,
                ),
            )
        }

        val a = input("A", SectionAxis.Y, 20.0, DrawingView.TOP)
        val b = input("B", SectionAxis.X, 30.0, DrawingView.TOP, 40.0, 20.0)

        fun layout(
            sections: List<SectionInput> = listOf(a, b),
            sheet: DrawingSheet? = DrawingSheet(SheetSize.A3),
            scale: ScaleChoice? = ScaleChoice.parse("1:1"),
        ) = DrawingLayout.arrange(views, ProjectionMethod.FIRST_ANGLE, sheet, scale, null, null, sections)

        "two sections sit side by side in one row, pairwise disjoint and inside the frame" {
            val d = layout()
            d.sections.map { it.name } shouldBe listOf("A", "B")
            val rects =
                d.sections.map {
                    val w = TitleBlockText.widthMm(it.label.text, CuttingPlaneMarks.LETTER_H)
                    val x0 = minOf(it.offsetX + it.scale * it.projected.minX, it.label.x)
                    val x1 = maxOf(it.offsetX + it.scale * it.projected.maxX, it.label.x + w)
                    doubleArrayOf(x0, x1)
                }
            (rects[0][1] < rects[1][0]) shouldBe true
            val frame = d.frame!!
            for (r in rects) {
                (r[0] >= frame.x && r[1] <= frame.x + frame.w) shouldBe true
            }
            val top0 = d.sections[0].offsetY - d.sections[0].scale * d.sections[0].projected.maxY
            val top1 = d.sections[1].offsetY - d.sections[1].scale * d.sections[1].projected.maxY
            top0 shouldBe top1
            val lowestView = d.views.maxOf { it.offsetY - it.scale * it.projected.minY }
            (top0 >= lowestView + CuttingPlaneMarks.LETTER_H) shouldBe true
        }

        "each section has its own cutting plane with its name and letters" {
            val d = layout()
            d.cuttingPlanes.size shouldBe 2
            val svg = DrawingSvgWriter.write(d)
            for (n in listOf("A", "B")) {
                svg shouldContain "<g id=\"cutting-plane-$n\">"
                svg shouldContain "<g id=\"section-$n\">"
                svg shouldContain "<g id=\"section-$n-hatch\""
                svg shouldContain ">$n-$n</text>"
            }
            d.sections.all { it.hatch.isNotEmpty() } shouldBe true
        }

        "two sections on one parent reserve the per-side maximum, not the sum" {
            val one = layout(listOf(a), sheet = null, scale = null)
            val two = layout(listOf(a, b), sheet = null, scale = null)
            // the TOP view is placed identically with one or two sections when both marks extend the same way
            val topOne = one.views.first { it.view == DrawingView.TOP }
            val topTwo = two.views.first { it.view == DrawingView.TOP }
            (topTwo.offsetX >= topOne.offsetX) shouldBe true
            (topTwo.offsetX - topOne.offsetX < 2 * CuttingPlaneMarks.LETTER_H + 20) shouldBe true
        }

        "too many sections for a small sheet at a fixed scale do not fit" {
            val many = listOf(a, b, input("C", SectionAxis.X, 5.0, DrawingView.TOP, 200.0, 20.0))
            shouldThrow<DrawingDoesNotFitException> {
                layout(many, DrawingSheet(SheetSize.A4), ScaleChoice.parse("1:1"))
            }
        }

        "auto scale shrinks to fit several wide sections" {
            val wide =
                listOf(
                    input("A", SectionAxis.Y, 20.0, DrawingView.TOP, 150.0, 20.0),
                    input("B", SectionAxis.X, 30.0, DrawingView.TOP, 150.0, 20.0),
                )
            val sheet = DrawingSheet(SheetSize.A4)
            val d = layout(wide, sheet, ScaleChoice.Auto)
            (d.scale.factor < DrawingScale.ONE.factor) shouldBe true
        }

        "five sections are rejected" {
            val five =
                listOf("A", "B", "C", "D", "E").mapIndexed {
                    i,
                    n,
                    ->
                    input(n, SectionAxis.X, i.toDouble(), DrawingView.TOP)
                }
            shouldThrow<IllegalArgumentException> { layout(five) }
        }

        "a repeated name is rejected" {
            shouldThrow<IllegalArgumentException> { layout(listOf(a, input("A", SectionAxis.X, 1.0, DrawingView.TOP))) }
        }

        "PDF and DXF of two sections write fonts and tables once" {
            val d = layout()
            val pdf = String(DrawingPdfWriter.write(d), Charsets.ISO_8859_1)
            pdf shouldContain "(A-A) Tj"
            pdf shouldContain "(B-B) Tj"
            Regex("/Type /Font").findAll(pdf).count() shouldBe 1
            val dxf = String(DrawingDxfWriter.write(d), Charsets.US_ASCII)
            dxf shouldContain "2\nLTYPE\n70\n3\n"
            dxf shouldContain "2\nLAYER\n70\n7\n"
            Regex("2\nLTYPE\n").findAll(dxf).count() shouldBe 1
            Regex("2\nLAYER\n").findAll(dxf).count() shouldBe 1
        }

        "two-section output is byte-identical to the golden SVG" {
            val svg = DrawingSvgWriter.write(layout()).toByteArray(Charsets.US_ASCII)
            val writeDir = System.getenv("KSTEP_GOLDEN_WRITE")
            if (writeDir != null) {
                java.nio.file.Files.write(
                    java.nio.file.Path
                        .of(writeDir, "section-two.svg"),
                    svg,
                )
            } else {
                val golden =
                    DrawingLayoutMultiSectionTest::class.java
                        .getResourceAsStream("/drawing-golden/section-two.svg")!!
                        .use { it.readBytes() }
                svg shouldBe golden
            }
        }
    })
