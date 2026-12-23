package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.Placement
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingErrorKind
import dev.kstep.preview.drawing.DrawingInstance
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0181 (wave 7m): PNG output of drawings end to end, from real shapes (hatching and centre lines in the pixels).
 * Needs the native bridge for the geometry tests (the class name carries `Occt` for the CI skip gate); the request
 * validation tests run everywhere.
 */
class OcctDrawingPngTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds

        fun decode(doc: ByteArray): BufferedImage = ImageIO.read(ByteArrayInputStream(doc))

        fun dark(
            img: BufferedImage,
            x: Int,
            y: Int,
        ) = img.raster.getSample(x, y, 0) < 128

        fun render(
            shape: dev.kstep.geometry.OcctShape,
            pngWidth: Int? = null,
            centerlines: Boolean = false,
            sections: List<DrawingSection> = emptyList(),
        ) = DrawingRenderer.renderInstances(
            listOf(DrawingInstance(shape, Placement.IDENTITY, "part")),
            ProjectionMethod.FIRST_ANGLE,
            listOf(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE),
            emptyList(),
            DrawingFormat.PNG,
            sections = sections,
            centerlines = centerlines,
            pngWidth = pngWidth,
        )

        "a PNG width is rejected before anything is built unless the format is PNG and the width is in range" {
            for ((format, width) in listOf(
                DrawingFormat.SVG to 1200,
                DrawingFormat.PDF to 1200,
                DrawingFormat.DXF to 1200,
                DrawingFormat.PNG to 799,
                DrawingFormat.PNG to 8001,
            )) {
                val outcome =
                    DrawingRenderer.renderInstances(
                        emptyList(),
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT),
                        emptyList(),
                        format,
                        pngWidth = width,
                    )
                outcome.shouldBeInstanceOf<DrawingOutcome.Failed>().kind shouldBe DrawingErrorKind.INVALID_REQUEST
            }
        }

        "a cylinder with a cross hole renders a PNG of the requested width with hatching and centre lines".config(
            enabled = available,
            timeout = timeout,
        ) {
            val body = OcctKernel.makeCylinder(15.0, 60.0)
            val hole = OcctKernel.makeCylinder(4.0, 40.0, -20.0, 0.0, 30.0, 1.0, 0.0, 0.0)
            val part = OcctKernel.cut(body, hole)
            val sections = listOf(DrawingSection("A", SectionAxis.Y, 0.0))
            val plain = render(part, 1200, sections = sections).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val withCenter =
                render(part, 1200, centerlines = true, sections = sections)
                    .shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val a = decode(plain.document)
            val b = decode(withCenter.document)
            a.width shouldBe 1200
            b.width shouldBe 1200

            fun darkCount(img: BufferedImage): Int {
                var n = 0
                for (y in 0 until img.height) for (x in 0 until img.width) if (dark(img, x, y)) n++
                return n
            }
            val total = a.width.toLong() * a.height
            val plainDark = darkCount(a)
            // not blank, and not filled (hatching is lines, not a solid)
            plainDark shouldBeGreaterThan 2000
            (plainDark.toDouble() / total) shouldBeLessThan 0.5
            // centre lines add ink
            darkCount(b) shouldBeGreaterThan plainDark
            plain.format shouldBe DrawingFormat.PNG
            plain.sections.single().hatchLines shouldBeGreaterThan 0
        }

        "the same drawing at two widths gives two sizes, the same aspect ratio" {
            if (available) {
                val shape = OcctKernel.makeBox(40.0, 30.0, 20.0)
                val small = decode(render(shape, 1200).shouldBeInstanceOf<DrawingOutcome.Rendered>().document)
                val large = decode(render(shape, 2400).shouldBeInstanceOf<DrawingOutcome.Rendered>().document)
                small.width shouldBe 1200
                large.width shouldBe 2400
                (Math.abs(large.height - 2 * small.height) <= 2) shouldBe true
                val default = decode(render(shape).shouldBeInstanceOf<DrawingOutcome.Rendered>().document)
                default.width shouldBe 3600
            }
        }

        "a script file renders to a PNG through the request path".config(enabled = available, timeout = timeout) {
            val script =
                OcctDrawingPngTest::class.java.getResourceAsStream("/examples/muffler.kstep.kts")!!.use {
                    String(it.readBytes(), Charsets.UTF_8)
                }
            val outcome =
                DrawingRenderer.render(
                    DrawingRequest(
                        PreviewSource.InlineScript(script, "muffler.kstep.kts"),
                        format = DrawingFormat.PNG,
                        pngWidth = 1600,
                        centerlines = true,
                    ),
                )
            val rendered = outcome.shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val img = decode(rendered.document)
            img.width shouldBe 1600
            (img.height > 100) shouldBe true
        }

        "a PNG drawing fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = timeout,
        ) {
            // without the native bridge even building the box throws, so everything runs inside shouldThrow
            shouldThrow<OcctUnavailableException> { render(OcctKernel.makeBox(1.0, 1.0, 1.0), 1200) }
        }
    })
