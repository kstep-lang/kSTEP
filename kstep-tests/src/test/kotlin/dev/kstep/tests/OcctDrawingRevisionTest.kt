package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private const val NO_SUBJECT = "kstep drawing: no single subject for REV.; set it in titleBlock { } or with --revision"

// raw(number, revision) is a definition of its own product with a declared formation
private val HELPERS =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }
        .getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }
        .getOrThrow()
    fun formationOf(p: dev.kstep.generated.ap242v1.Product, revision: String, id: String): ProductDefinition {
        val f = productDefinitionFormation(revision) { ofProduct = p }.getOrThrow()
        return productDefinition(id) { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    fun item(number: String) = product(number) { name = number; frameOfReference = setOf(prodCtx) }.getOrThrow()
    fun raw(number: String, revision: String) = formationOf(item(number), revision, number + "-D")
    fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
        nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = parent
            relatedProductDefinition = child }.getOrThrow()
    val box = OcctKernel.makeBox(10.0, 10.0, 10.0)
    val small = OcctKernel.makeBox(5.0, 5.0, 5.0)

    """.trimIndent()

private const val DRAWING = "drawing {\n sheet(SheetSize.A4)\n titleBlock { title = \"t\" }\n }"

private fun script(
    body: String,
    drawing: String = DRAWING,
) = HELPERS + "\nstepFile(fileName = \"r.step\") {\n" + body + "\n" + drawing + "\n}\n"

/** ADR-0234: which revision the title block of a drawing shows. Needs the native bridge. */
class OcctDrawingRevisionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 120.seconds

        fun render(
            code: String,
            titleBlock: TitleBlock? = null,
            sheet: DrawingSheet? = null,
        ): DrawingOutcome.Rendered =
            DrawingRenderer
                .render(
                    DrawingRequest(
                        PreviewSource.InlineScript(code, "r.kstep.kts"),
                        titleBlock = titleBlock,
                        sheet = sheet,
                    ),
                ).shouldBeInstanceOf<DrawingOutcome.Rendered>()

        fun svg(outcome: DrawingOutcome.Rendered) = String(outcome.document, Charsets.UTF_8)

        "a single part shows its revision".config(enabled = available, timeout = limit) {
            val outcome =
                render(
                    script("part(\"A\", \"a\") { revision(\"REVQ\"); result(box) }"),
                )
            svg(outcome) shouldContain ">REVQ</text>"
        }

        "a raw single shape shows its declared revision, an undeclared formation id does not"
            .config(enabled = available, timeout = limit) {
                val body = "val a = raw(\"A\", \"REVQ\")\nroot(a)\nshape(a, box)"
                svg(render(script("$body\nrevision(a)"))) shouldContain ">REVQ</text>"
                val none = render(script(body))
                svg(none) shouldNotContain ">REVQ</text>"
                none.warnings.none { "REV." in it } shouldBe true
            }

        "an assembly drawing shows the revision of its top assembly".config(enabled = available, timeout = limit) {
            val body =
                "val top = raw(\"T\", \"REVT\")\nval a = raw(\"A\", \"REVA\")\nroot(usage(\"u\", top, a))\n" +
                    "shape(a, box)\nrevision(top)\nrevision(a)"
            val drawn = svg(render(script(body)))
            drawn shouldContain ">REVT</text>"
            drawn shouldNotContain ">REVA</text>"
        }

        "drawing(of = A) shows A, not the other formation of the same product"
            .config(enabled = available, timeout = limit) {
                val body =
                    "val p = item(\"A\")\nval a = formationOf(p, \"REVA\", \"A-D\")\n" +
                        "val b = formationOf(p, \"REVB\", \"B-D\")\nroot(a)\nroot(b)\nshape(a, box)\n" +
                        "shape(b, small)\nrevision(b)\nrevision(a)"
                val of = DRAWING.replace("drawing {", "drawing(of = a) {")
                val outcome = render(script(body, of))
                svg(outcome) shouldContain ">REVA</text>"
                svg(outcome) shouldNotContain ">REVB</text>"
            }

        "two top assemblies have no single subject".config(enabled = available, timeout = limit) {
            val body =
                "val t = raw(\"T\", \"REVT\")\nval s = raw(\"S\", \"REVS\")\nval a = raw(\"A\", \"A-F\")\n" +
                    "val b = raw(\"B\", \"B-F\")\nroot(usage(\"u\", t, a))\nroot(usage(\"v\", s, b))\n" +
                    "shape(a, box)\nshape(b, small)\nrevision(t)\nrevision(s)"
            val outcome = render(script(body))
            svg(outcome) shouldNotContain ">REVT</text>"
            svg(outcome) shouldNotContain ">REVS</text>"
            outcome.warnings shouldBe outcome.warnings.filter { it != NO_SUBJECT } + NO_SUBJECT
        }

        "a given revision wins, a command line block without one is completed from the model"
            .config(enabled = available, timeout = limit) {
                val code = script("part(\"A\", \"a\") { revision(\"REVQ\"); result(box) }")
                val given = svg(render(code, titleBlock = TitleBlock(revision = "CMD")))
                given shouldContain ">CMD</text>"
                given shouldNotContain ">REVQ</text>"
                svg(render(code, titleBlock = TitleBlock(title = "x"))) shouldContain ">REVQ</text>"
            }

        "without a sheet there is no title block and no warning".config(enabled = available, timeout = limit) {
            val code =
                HELPERS + "\nstepFile(fileName = \"r.step\") {\n" +
                    "val s = raw(\"A\", \"a  b\")\nroot(s)\nshape(s, box)\nrevision(s)\n" +
                    "drawing { titleBlock { title = \"t\" } }\n}\n"
            render(code).warnings.none { "REV." in it } shouldBe true
        }
    })
