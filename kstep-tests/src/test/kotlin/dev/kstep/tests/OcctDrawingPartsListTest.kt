package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingErrorKind
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0215: the parts list of a drawing end to end, from the demo vice script. Needs the native bridge (the class name
 * carries `Occt` for the CI skip gate).
 */
class OcctDrawingPartsListTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 120.seconds

        val fixture =
            checkNotNull(OcctDrawingPartsListTest::class.java.getResource("/parts-list-vise.kstep.kts"))
                .readText()

        fun render(
            script: String = fixture,
            format: DrawingFormat = DrawingFormat.SVG,
            partsList: Boolean = true,
            sheet: DrawingSheet? = DrawingSheet(SheetSize.A3),
        ) = DrawingRenderer.render(
            DrawingRequest(
                source = PreviewSource.InlineScript(script, "vise.kstep.kts"),
                format = format,
                sheet = sheet,
                titleBlock = TitleBlock(title = "Machine vice"),
                partsList = partsList,
            ),
        )

        fun rendered(outcome: DrawingOutcome) = outcome.shouldBeInstanceOf<DrawingOutcome.Rendered>()

        fun text(outcome: DrawingOutcome) = String(rendered(outcome).document, Charsets.ISO_8859_1)

        "SVG: every part is listed with quantities and sums, the grease is reported as not drawn"
            .config(enabled = available, timeout = limit) {
                val outcome = rendered(render())
                val svg = String(outcome.document, Charsets.UTF_8)
                svg shouldContain "<g id=\"parts-list\">"
                svg shouldContain ">VIS-800</text>"
                svg shouldContain ">see 4</text>"
                svg shouldContain ">(assembly)</text>"
                outcome.warnings shouldContain "parts list: not drawn (no shape): position(s) 6"
            }

        "PDF, DXF and PNG carry the list".config(enabled = available, timeout = limit) {
            val pdf = text(render(format = DrawingFormat.PDF))
            pdf shouldContain "(PART NO.) Tj"
            pdf shouldContain "(VIS-900) Tj"
            val dxf = render(format = DrawingFormat.DXF)
            text(dxf) shouldContain "\nVIS-900\n"
            rendered(dxf).warnings.any { it.startsWith("parts list:") && it.contains("outside ASCII") } shouldBe true
            val without = rendered(render(format = DrawingFormat.PNG, partsList = false))
            val with = rendered(render(format = DrawingFormat.PNG))
            with.document.contentEquals(without.document) shouldBe false
        }

        "partsList() in the script and the request flag give the same drawing, without both there is none"
            .config(enabled = available, timeout = limit) {
                val plain = text(render(partsList = false))
                plain shouldNotContain "parts-list"
                // inside the fixture's stepFile block
                val inside = fixture.trimEnd().removeSuffix("}") + "    drawing { partsList() }\n}\n"
                text(render(inside, partsList = false)) shouldBe text(render())
            }

        "drawing(of = ...) and a drawing without a sheet are refused".config(enabled = available, timeout = limit) {
            val of =
                fixture.trimEnd().removeSuffix("}") + "    drawing(of = body.productDefinition) { }\n}\n"
            val refused = render(of).shouldBeInstanceOf<DrawingOutcome.Failed>()
            refused.kind shouldBe DrawingErrorKind.INVALID_REQUEST
            refused.message shouldContain "remove drawing(of = ...)"
            val noSheet = render(sheet = null).shouldBeInstanceOf<DrawingOutcome.Failed>()
            noSheet.message shouldContain "needs a sheet"
        }
    })
