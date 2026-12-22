package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path

/**
 * ADR-0170: without a sheet and with scale 1:1 the drawing output is byte-identical to the pre-7d output. The golden
 * files were captured from the code before the sheet/scale change. Set the env var `KSTEP_GOLDEN_WRITE=<dir>` to regenerate.
 */
class DrawingLegacyParityTest :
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
                DrawingView.ISOMETRIC to box(ViewDirection.ISOMETRIC, 80.7, 80.3),
            )

        fun golden(name: String): ByteArray =
            DrawingLegacyParityTest::class.java.getResourceAsStream("/drawing-golden/$name")!!.use { it.readBytes() }

        val writeDir = System.getenv("KSTEP_GOLDEN_WRITE")

        for ((tag, method) in listOf(
            "first" to ProjectionMethod.FIRST_ANGLE,
            "third" to ProjectionMethod.THIRD_ANGLE,
        )) {
            "legacy SVG and PDF are byte-identical ($tag angle)" {
                val twoArg = DrawingLayout.arrange(views, method)
                val nulls = twoArg
                val svg = DrawingSvgWriter.write(twoArg).toByteArray(Charsets.UTF_8)
                val pdf = DrawingPdfWriter.write(twoArg)
                if (writeDir != null) {
                    Files.write(Path.of(writeDir, "legacy-$tag.svg"), svg)
                    Files.write(Path.of(writeDir, "legacy-$tag.pdf"), pdf)
                }
                if (writeDir == null) {
                    svg.toList() shouldBe golden("legacy-$tag.svg").toList()
                    pdf.toList() shouldBe golden("legacy-$tag.pdf").toList()
                    DrawingSvgWriter.write(nulls).toByteArray(Charsets.UTF_8).toList() shouldBe svg.toList()
                    DrawingPdfWriter.write(nulls).toList() shouldBe pdf.toList()
                }
            }
        }
    })
