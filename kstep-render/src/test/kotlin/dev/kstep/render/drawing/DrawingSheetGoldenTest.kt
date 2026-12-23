package dev.kstep.render.drawing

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
import dev.kstep.render.dxf.DrawingDxfWriter
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path

/**
 * ADR-0172 guard: without dimensions the sheet and title block output stays byte-identical to the output before
 * wave 7f (golden files captured from the unchanged code). Set the env var `KSTEP_GOLDEN_WRITE=<dir>` to regenerate.
 */
class DrawingSheetGoldenTest :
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
                DrawingView.FRONT to box(ViewDirection.FRONT, 100.0, 60.0),
                DrawingView.TOP to box(ViewDirection.TOP, 100.0, 40.0),
                DrawingView.SIDE to box(ViewDirection.LEFT, 40.0, 60.0),
            )

        fun golden(name: String): ByteArray =
            DrawingSheetGoldenTest::class.java.getResourceAsStream("/drawing-golden/$name")!!.use { it.readBytes() }

        val writeDir = System.getenv("KSTEP_GOLDEN_WRITE")
        val tb = TitleBlock(title = "Bracket", drawingNumber = "B-100", owner = "Pepela", date = "2026-12-22")

        val cases =
            mapOf(
                "nosheet" to { DrawingLayout.arrange(views, ProjectionMethod.FIRST_ANGLE) },
                "sheet-tb" to
                    {
                        DrawingLayout.arrange(
                            views,
                            ProjectionMethod.FIRST_ANGLE,
                            DrawingSheet(SheetSize.A3),
                            ScaleChoice.parse("1:1"),
                            tb,
                        )
                    },
            )
        for ((tag, build) in cases) {
            "no dimensions: $tag SVG, PDF and DXF are byte-identical to the pre-7f golden files" {
                val d = build()
                val svg = DrawingSvgWriter.write(d).toByteArray(Charsets.US_ASCII)
                val pdf = DrawingPdfWriter.write(d)
                val dxf = DrawingDxfWriter.write(d)
                if (writeDir != null) {
                    Files.write(Path.of(writeDir, "sheet-$tag.dxf"), dxf)
                    Files.write(Path.of(writeDir, "sheet-$tag.svg"), svg)
                    Files.write(Path.of(writeDir, "sheet-$tag.pdf"), pdf)
                } else {
                    svg shouldBe golden("sheet-$tag.svg")
                    pdf shouldBe golden("sheet-$tag.pdf")
                    dxf shouldBe golden("sheet-$tag.dxf")
                }
            }
        }
    })
