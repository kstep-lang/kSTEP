package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingErrorKind
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0172 (wave 7f): overall dimensions end to end, from a script through OCCT hidden-line removal to SVG and PDF.
 * Needs the native bridge (the class name carries `Occt` for the CI skip gate).
 */
class OcctDrawingDimensionsTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds

        val script =
            requireNotNull(OcctDrawingDimensionsTest::class.java.getResourceAsStream("/drawing-blind-hole.kstep.kts"))
                .use { String(it.readBytes(), Charsets.UTF_8) }

        fun render(
            code: String = script,
            dimensions: DrawingDimensions? = null,
            format: DrawingFormat = DrawingFormat.SVG,
            sheet: DrawingSheet? = DrawingSheet(SheetSize.A3),
        ): DrawingOutcome.Rendered =
            DrawingRenderer
                .render(
                    DrawingRequest(
                        PreviewSource.InlineScript(code, "t.kstep.kts"),
                        format = format,
                        sheet = sheet,
                        dimensions = dimensions,
                    ),
                ).shouldBeInstanceOf<DrawingOutcome.Rendered>()

        "request dimensions draw the true model size of a 10 x 20 x 30 block in SVG".config(
            enabled = available,
            timeout = timeout,
        ) {
            val svg = String(render(dimensions = DrawingDimensions.OVERALL).document, Charsets.UTF_8)
            svg shouldContain "<g id=\"dimensions\""
            // front view: 10 wide, 30 high; top: 10 x 20; side: 20 x 30; isometric adds its own extents
            svg shouldContain ">10</text>"
            svg shouldContain ">30</text>"
            svg shouldContain ">20</text>"
            svg shouldContain "rotate(-90 "
        }

        "a script dimensions block applies, the request value wins over null, and off is byte-identical".config(
            enabled = available,
            timeout = timeout,
        ) {
            val withBlock = script.replace("isometric()", "isometric()\n        dimensions { overall() }")
            val fromScript = render(withBlock).document
            val fromRequest = render(dimensions = DrawingDimensions.OVERALL).document
            fromScript.contentEquals(fromRequest) shouldBe true
            val off1 = render().document
            val off2 = render(dimensions = null).document
            off1.contentEquals(off2) shouldBe true
            String(off1, Charsets.UTF_8) shouldNotContain "dimensions"
        }

        "PDF with dimensions has the font object and fill operators".config(enabled = available, timeout = timeout) {
            val pdf =
                String(
                    render(dimensions = DrawingDimensions.OVERALL, format = DrawingFormat.PDF).document,
                    Charsets.ISO_8859_1,
                )
            pdf shouldContain "/Font << /F1 5 0 R >>"
            pdf shouldContain " h f\n"
            pdf shouldContain "xref\n0 6\n"
        }

        "dimensions without a sheet are drawn and enlarge the sheet".config(enabled = available, timeout = timeout) {
            val plain = String(render(sheet = null).document, Charsets.UTF_8)
            val dim = String(render(sheet = null, dimensions = DrawingDimensions.OVERALL).document, Charsets.UTF_8)
            dim shouldContain "<g id=\"dimensions\""
            plain shouldNotContain "dimensions"

            fun widthOf(s: String) = Regex("width=\"([0-9.]+)mm\"").find(s)!!.groupValues[1].toDouble()
            (widthOf(dim) > widthOf(plain)) shouldBe true
        }

        "a drawing with dimensions fails predictably when the native bridge is unavailable".config(
            enabled = !available,
        ) {
            val outcome =
                DrawingRenderer.render(
                    DrawingRequest(
                        PreviewSource.InlineScript(script, "t.kstep.kts"),
                        dimensions = DrawingDimensions.OVERALL,
                    ),
                )
            (outcome is DrawingOutcome.Failed || outcome is DrawingOutcome.ScriptFailed) shouldBe true
            if (outcome is DrawingOutcome.Failed) outcome.kind shouldBe DrawingErrorKind.GEOMETRY_UNAVAILABLE
        }
    })
