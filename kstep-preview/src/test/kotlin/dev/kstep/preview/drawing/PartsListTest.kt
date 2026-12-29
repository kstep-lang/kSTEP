package dev.kstep.preview.drawing

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.PartsListRow
import dev.kstep.script.KStepModel
import dev.kstep.script.PartSummary
import dev.kstep.script.PurchaseInfo
import dev.kstep.script.stepFile
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

private val appContext by lazy { applicationContext { application = "configuration control" }.getOrThrow() }

private fun definition(
    id: String,
    name: String = "n",
    revision: String = "$id-F",
): ProductDefinition {
    val productContext =
        productContext {
            this.name = "engineering"
            frameOfReference = appContext
            disciplineType = "mechanical"
        }.getOrThrow()
    val definitionContext =
        productDefinitionContext {
            this.name = "engineering"
            frameOfReference = appContext
            lifeCycleStage = "design"
        }.getOrThrow()
    val product =
        product(id) {
            this.name = name
            frameOfReference = setOf(productContext)
        }.getOrThrow()
    val formation = productDefinitionFormation(revision) { ofProduct = product }.getOrThrow()
    return productDefinition("$id-D") {
        this.formation = formation
        frameOfReference = definitionContext
    }.getOrThrow()
}

/** A model of usages `parent to child`, one per piece; [bought] marks parts with a purchased designation. */
private fun model(
    links: List<Pair<ProductDefinition, ProductDefinition>>,
    bought: Map<ProductDefinition, String> = emptyMap(),
    unused: List<ProductDefinition> = emptyList(),
): KStepModel {
    val usages =
        links.mapIndexed { i, (parent, child) ->
            nextAssemblyUsageOccurrence("u$i") {
                name = "u"
                relatingProductDefinition = parent
                relatedProductDefinition = child
            }.getOrThrow()
        }
    val built =
        stepFile(fileName = "x.step") {
            usages.forEach { root(it) }
            unused.forEach { root(it) }
        }
    return built.copy(
        parts =
            bought.map { (definition, designation) ->
                val number = definition.formation.ofProduct.id
                PartSummary(number, "n", emptyList(), purchased = PurchaseInfo(designation))
            },
    )
}

private fun flat(vararg parts: ProductDefinition) = definition("TOP").let { top -> parts.map { top to it } }

/** ADR-0215: what goes into a parts list, and what is refused. No geometry. All names and numbers are invented. */
class PartsListTest :
    StringSpec({
        val a3 = DrawingSheet(SheetSize.A3)

        fun list(
            model: KStepModel,
            format: DrawingFormat = DrawingFormat.SVG,
            sheet: DrawingSheet? = a3,
            ofPart: Boolean = false,
            drawn: Set<String>? = null,
        ): PartsListResult {
            val all =
                drawn
                    ?: setOf("A", "S", "SCREW", "SUB", "P1", "P2")
            return buildPartsList(model, sheet, ofPart, all, format)
        }

        fun ok(result: PartsListResult) = result.shouldBeInstanceOf<PartsListResult.Ok>()

        fun failed(result: PartsListResult) = result.shouldBeInstanceOf<PartsListResult.Failed>()

        fun PartsListRow.total() = Triple(position, partTotal, totalSeePosition)

        "a part on two levels shows its sum once, a sub-assembly counts its pieces" {
            val top = definition("TOP")
            val screw = definition("SCREW")
            val sub = definition("SUB")
            val links = listOf(top to screw) + List(2) { top to screw } + List(2) { top to sub } + (sub to screw)
            val result = ok(list(model(links)))
            val rows = result.input.rows
            rows.map { it.position } shouldBe listOf("1", "2", "2.1")
            rows.map { it.quantity } shouldBe listOf(3L, 2L, 1L)
            // 3 at the top and 1 in each of two sub-assemblies
            rows.map { it.total() } shouldBe
                listOf(Triple("1", 5L, null), Triple("2", null, null), Triple("2.1", null, "1"))
            rows.map { it.assembly } shouldBe listOf(false, true, false)
            result.warnings.single() shouldContain "more than one position"
        }

        "a row without a number has no total, unused parts and undrawn parts are reported" {
            val blank = definition(" ")
            val part = definition("P1")
            val result =
                ok(list(model(flat(blank, part), unused = listOf(definition("OTHER"))), drawn = emptySet()))
            result.input.rows
                .first()
                .let { (it.partNumber to it.partTotal) shouldBe (null to null) }
            result.warnings shouldBe
                listOf(
                    "parts list: not drawn (no shape): position(s) 2",
                    "parts list: no total per part (no part number): position(s) 1",
                    "parts list: 1 registered part(s) are used by no assembly and are not listed",
                )
        }

        "no sheet, drawing(of), no assembly, two assemblies and too many rows are refused" {
            val good = model(flat(definition("A")))
            failed(list(good, sheet = null)).message shouldContain "needs a sheet"
            failed(list(good, ofPart = true)).message shouldContain "remove drawing(of = ...)"
            val none = failed(list(stepFile(fileName = "x.step") {}))
            none.kind shouldBe DrawingErrorKind.INVALID_REQUEST
            none.message shouldContain "parts list: KSTEP-B-001:"
            val two = model(listOf(definition("T1") to definition("A"), definition("T2") to definition("S")))
            failed(list(two)).message shouldContain "exactly one top assembly, the script has 2"
            val top = definition("TOP")
            val many = failed(list(model((1..201).map { top to definition("N$it") })))
            many.kind shouldBe DrawingErrorKind.LIMIT_EXCEEDED
            many.message shouldContain "201 rows"
        }

        "a declared revision is not a column of the list, and a warning says so (ADR-0234)" {
            val top = definition("TOP")
            val part = definition("A", revision = "B")
            val built = model(listOf(top to part))
            val revised =
                stepFile(fileName = "x.step") {
                    built.roots.forEach { root(it) }
                    revision(part)
                }
            val result = ok(list(revised))
            result.warnings shouldBe listOf("parts list: revisions are not shown in this list; use kstep bom.")
            ok(list(built)).warnings shouldBe emptyList()
        }

        "a part number with invisible characters or repeated spaces is refused in every format" {
            for (number in listOf("A\u202EB", "A\u200BB", "A  B", " A", "A\uFFFE")) {
                for (format in DrawingFormat.entries) {
                    val result = failed(list(model(flat(definition(number))), format))
                    result.kind shouldBe DrawingErrorKind.INVALID_REQUEST
                    result.message shouldContain "position 1 cannot be shown exactly: it has invisible"
                }
            }
        }

        "a part number outside a format's characters is refused there only" {
            val umlaut = model(flat(definition("GEH-\u00DC1")))
            ok(list(umlaut, DrawingFormat.SVG))
            ok(list(umlaut, DrawingFormat.PDF))
            failed(list(umlaut, DrawingFormat.DXF)).message shouldContain "use PDF or SVG output"
            val cyrillic = model(flat(definition("\u0416-1")))
            ok(list(cyrillic, DrawingFormat.SVG))
            failed(list(cyrillic, DrawingFormat.PDF)).message shouldContain "in PDF (WinAnsi only)"
            failed(list(cyrillic, DrawingFormat.DXF)).message shouldContain "use SVG output"
            for (number in listOf("A%%1", "A\\U+1")) {
                failed(list(model(flat(definition(number))), DrawingFormat.DXF)).message shouldContain "ASCII only"
            }
        }

        "purchased designations that would look the same are refused" {
            val first = definition("P1")
            val second = definition("P2")

            fun pair(
                a: String,
                b: String,
            ) = model(flat(first, second), mapOf(first to a, second to b))
            val umlauts = pair("Demo \u00C4", "Demo \u00D6")
            ok(list(umlauts, DrawingFormat.SVG))
            ok(list(umlauts, DrawingFormat.PDF))
            failed(list(umlauts, DrawingFormat.DXF)).message shouldContain
                "positions 1 and 2 would look the same in DXF"
            val invisible = failed(list(pair("Demo\u200BG", "Demo\u200CG"), DrawingFormat.SVG))
            invisible.message shouldContain "remove the invisible characters"
            failed(list(pair("Demo G", "Demo  G"))).message shouldContain "repeated spaces"
            failed(list(pair("Demo %", "Demo %%"), DrawingFormat.DXF))
            // the same designation twice is no collision
            ok(list(pair("Demo G", "Demo G"), DrawingFormat.DXF))
        }

        "invisible characters in free text become U+FFFD with one warning, and no text is echoed" {
            val part = definition("P1", "Se\u200Bal")
            val result = ok(list(model(flat(part), mapOf(part to "Demo\u202EG"))))
            val row = result.input.rows.single()
            row.name shouldBe "Se\uFFFDal"
            row.purchased shouldBe "Demo\uFFFDG"
            result.warnings shouldBe listOf("parts list: invisible character(s) replaced by U+FFFD (positions 1)")
        }

        "warnings list at most ten positions" {
            val top = definition("TOP")
            val result = ok(list(model((1..15).map { top to definition("N$it") }), drawn = emptySet()))
            result.warnings shouldBe
                listOf(
                    "parts list: not drawn (no shape): position(s) 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, and 5 more",
                )
        }
    })
