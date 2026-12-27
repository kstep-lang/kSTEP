package dev.kstep.tests

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.script.BillOfMaterials
import dev.kstep.script.BomAssembly
import dev.kstep.script.BomException
import dev.kstep.script.BomKind
import dev.kstep.script.BomLine
import dev.kstep.script.BomMass
import dev.kstep.script.KStepBomCodes
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.MassReason
import dev.kstep.script.Material
import dev.kstep.script.PartMass
import dev.kstep.script.PartSummary
import dev.kstep.script.PurchaseInfo
import dev.kstep.script.billOfMaterials
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.UsagePlacement
import dev.kstep.step21.Part21Header
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.time.Duration.Companion.seconds

private val header =
    Part21Header(
        fileName = "x.step",
        timestamp = "",
        schemaIdentifiers = listOf("x"),
        description = emptyList(),
        author = emptyList(),
        organization = emptyList(),
    )

private fun model(
    roots: List<Any>,
    parts: List<PartSummary> = emptyList(),
) = KStepModel(header = header, roots = roots, violations = emptyList(), parts = parts)

private fun part(
    number: String,
    kg: Double? = null,
    reason: MassReason = MassReason.NO_MATERIAL,
    material: String? = null,
    purchased: PurchaseInfo? = null,
) = PartSummary(
    id = number,
    name = number,
    features = emptyList(),
    material = material?.let { Material(it, 1000.0) },
    mass = if (kg == null) PartMass.NotSpecified(reason) else PartMass.Computed(kg, 1.0),
    purchased = purchased,
)

/** A test structure: [use] adds `count` usages of one component. */
private class Structure {
    val entities = AssemblyTestModel()
    val roots = ArrayList<Any>()
    private val definitions = HashMap<String, ProductDefinition>()
    private var usages = 0

    fun pd(id: String): ProductDefinition = definitions.getOrPut(id) { entities.pd(id) }

    fun use(
        parent: String,
        child: String,
        count: Int = 1,
    ): NextAssemblyUsageOccurrence {
        var last: NextAssemblyUsageOccurrence? = null
        repeat(count) {
            last = entities.usage("u${++usages}", pd(parent), pd(child)).also { roots += it }
        }
        return last!!
    }

    fun bom(vararg parts: PartSummary): BillOfMaterials = billOfMaterials(model(roots, parts.toList()))

    fun single(vararg parts: PartSummary): BomAssembly = bom(*parts).assemblies.single()
}

private fun structure(block: Structure.() -> Unit) = Structure().apply(block)

private fun failure(structure: Structure): String = shouldThrow<BomException> { structure.bom() }.code

private val limit = 60.seconds

private fun BomLine.short() = "$position ${partNumber ?: "-"} $quantity/$totalQuantity"

/** The bill of materials (ADR-0212) without OCCT: raw products and part summaries. */
class BillOfMaterialsTest :
    StringSpec({
        "equal parts are one line with a quantity" {
            val bom = structure { use("A", "screw", 4) }.single()
            bom.items.map { it.short() } shouldBe listOf("1 prod-screw 4/4")
            bom.root.kind shouldBe BomKind.ASSEMBLY
            bom.items.single().kind shouldBe BomKind.PART
        }

        "quantities multiply down the levels" {
            val bom =
                structure {
                    use("A", "B", 2)
                    use("B", "C", 3)
                }.single()
            bom.items.map { it.short() } shouldBe listOf("1 prod-B 2/2", "1.1 prod-C 3/6")
            bom.items.map { it.level } shouldBe listOf(1, 2)
            bom.totals.map { it.partNumber to it.totalQuantity } shouldBe listOf("prod-C" to 6L)
        }

        "one part on two levels has two lines and one total" {
            val bom =
                structure {
                    use("A", "screw", 2)
                    use("A", "B", 2)
                    use("B", "screw", 3)
                }.single()
            bom.items.map { it.short() } shouldBe
                listOf("1 prod-screw 2/2", "2 prod-B 2/2", "2.1 prod-screw 3/6")
            bom.totals.map { it.partNumber to it.totalQuantity } shouldBe listOf("prod-screw" to 8L)
        }

        "several top assemblies, unused parts and a stable order" {
            val s =
                structure {
                    use("A", "x")
                    use("Z", "x")
                }
            val roots = s.roots + s.pd("loose")
            val first = billOfMaterials(model(roots))
            first.assemblies.map { it.root.partNumber } shouldBe listOf("prod-A", "prod-Z")
            first.assemblies.map { it.items.single().position } shouldBe listOf("1", "1")
            first.unusedParts.map { it.partNumber } shouldBe listOf("prod-loose")
            billOfMaterials(model(roots)) shouldBe first
        }

        "one usage registered twice counts once, two equal usages count twice" {
            val e = AssemblyTestModel()
            val a = e.pd("A")
            val b = e.pd("B")
            val usage = e.usage("u", a, b)
            billOfMaterials(model(listOf(usage, usage)))
                .assemblies
                .single()
                .items
                .single()
                .quantity shouldBe 1
            val copy = e.usage("u", a, b)
            billOfMaterials(model(listOf(usage, copy)))
                .assemblies
                .single()
                .items
                .single()
                .quantity shouldBe 2
        }

        "a complete mass is summed and rounded at the end" {
            val bom =
                structure { use("A", "x", 3) }.single(part("prod-x", 0.1, material = "Steel"))
            bom.items.single().mass shouldBe BomMass.Known(0.1, 0.3)
            bom.items.single().material shouldBe "Steel"
            bom.root.mass shouldBe BomMass.Known(0.3, 0.3)
            bom.totals.single().mass shouldBe BomMass.Known(0.1, 0.3)
            bom.partsWithoutMass shouldBe 0
        }

        "rounding to six digits happens after the multiplication" {
            val bom = structure { use("A", "x", 3) }.single(part("prod-x", 0.1234564))
            bom.items.single().mass shouldBe BomMass.Known(0.123456, 0.370369)
        }

        "a part without mass makes the assembly incomplete with the known sum" {
            val bom =
                structure {
                    use("A", "x", 2)
                    use("A", "y")
                }.single(part("prod-x", 1.5), part("prod-y"))
            bom.root.mass shouldBe BomMass.Incomplete(3.0)
            bom.items[1].mass shouldBe BomMass.Missing("no_material")
            bom.partsWithoutMass shouldBe 1
        }

        "every mass reason is kept, a part without a part block is no_part_block" {
            for (reason in MassReason.entries) {
                withClue(reason) {
                    structure { use("A", "x") }
                        .single(part("prod-x", reason = reason))
                        .items
                        .single()
                        .mass shouldBe BomMass.Missing(reason.id)
                }
            }
            structure { use("A", "x") }
                .single()
                .items
                .single()
                .mass shouldBe BomMass.Missing("no_part_block")
        }

        "when nothing is known the sum is null, not zero" {
            structure { use("A", "x", 2) }.single().root.mass shouldBe BomMass.Incomplete(null)
        }

        "an assembly with its own body counts it" {
            val s = structure { use("A", "x", 2) }
            val withMass = s.single(part("prod-A", 10.0), part("prod-x", 1.0))
            withMass.root.includesOwnBody shouldBe true
            withMass.root.mass shouldBe BomMass.Known(12.0, 12.0)

            val without = s.single(part("prod-A"), part("prod-x", 1.0))
            without.root.includesOwnBody shouldBe true
            without.root.mass shouldBe BomMass.Incomplete(2.0)
            without.partsWithoutMass shouldBe 1

            val bare = s.single(part("prod-x", 1.0))
            bare.root.includesOwnBody shouldBe false
            bare.root.mass shouldBe BomMass.Known(2.0, 2.0)
        }

        "a huge mass is out of range" {
            val bom = structure { use("A", "x", 2) }.single(part("prod-x", Double.MAX_VALUE))
            bom.root.mass shouldBe BomMass.Missing("out_of_range")
        }

        "an occurrence with a definition counts as its definition" {
            val s = structure { use("A", "x") }
            val e = s.entities
            s.roots += e.usage("o", s.pd("A"), e.pdo("occ", e.pdo("inner", s.pd("x"))))
            s
                .single()
                .items
                .single()
                .quantity shouldBe 2
        }

        "an occurrence without a definition or as parent is refused" {
            val e = AssemblyTestModel()
            val a = e.pd("A")
            val dangling = e.usage("d", a, e.pdo("occ"))
            shouldThrow<BomException> { billOfMaterials(model(listOf(dangling))) }.code shouldBe
                KStepBomCodes.UNUSABLE_USAGE
            val parent = e.usage("p", e.pdo("occ", a), e.pd("B"))
            shouldThrow<BomException> { billOfMaterials(model(listOf(parent))) }.code shouldBe
                KStepBomCodes.UNUSABLE_USAGE
        }

        "a placement of an unregistered usage is refused" {
            val e = AssemblyTestModel()
            val usage = e.usage("u", e.pd("A"), e.pd("B"))
            val other = e.usage("v", e.pd("C"), e.pd("D"))
            val placed = model(listOf(usage)).copy(placements = listOf(UsagePlacement(other, RigidPlacement.IDENTITY)))
            shouldThrow<BomException> { billOfMaterials(placed) }.code shouldBe KStepBomCodes.UNUSABLE_USAGE
        }

        "no usage at all is refused" {
            val e = AssemblyTestModel()
            shouldThrow<BomException> { billOfMaterials(model(listOf(e.pd("A")))) }.code shouldBe
                KStepBomCodes.NO_ASSEMBLY
        }

        "two product definitions with one part number are refused" {
            val e = AssemblyTestModel()
            val usage = e.usage("u", e.pd("A"), e.pd("B"))
            shouldThrow<BomException> { billOfMaterials(model(listOf(usage, e.pd("B")))) }.code shouldBe
                KStepBomCodes.DUPLICATE_NUMBER
        }

        "a cycle is refused, also without any top assembly" {
            failure(
                structure {
                    use("A", "B")
                    use("B", "A")
                },
            ) shouldBe KStepBomCodes.CYCLE
            failure(
                structure {
                    use("top", "A")
                    use("A", "B")
                    use("B", "A")
                },
            ) shouldBe KStepBomCodes.CYCLE
        }

        "64 levels are listed, 65 are not".config(timeout = limit) {
            fun chain(levels: Int) = structure { for (i in 0 until levels) use("n$i", "n${i + 1}") }
            chain(64).single().items.size shouldBe 64
            failure(chain(65)) shouldBe KStepBomCodes.LIMIT
        }

        "a doubling structure stops at the line limit quickly".config(timeout = limit) {
            val s =
                structure {
                    use("top", "a0")
                    use("top", "b0")
                    for (i in 0 until 40) {
                        for (parent in listOf("a$i", "b$i")) {
                            use(parent, "a${i + 1}")
                            use(parent, "b${i + 1}")
                        }
                    }
                }
            failure(s) shouldBe KStepBomCodes.LIMIT
        }

        "a quantity above a billion is refused".config(timeout = limit) {
            val s = structure { for (i in 0 until 31) use("n$i", "n${i + 1}", 2) }
            failure(s) shouldBe KStepBomCodes.LIMIT
        }

        "too many usages are refused".config(timeout = limit) {
            failure(structure { use("A", "x", 16385) }) shouldBe KStepBomCodes.LIMIT
        }

        "purchase data of a bought part is on every line and in the total" {
            val bought = PurchaseInfo("Demo screw X-1", "Demo Supplier", "DEMO-0001")
            val bom =
                structure {
                    use("A", "screw", 2)
                    use("A", "B")
                    use("B", "screw", 3)
                    use("B", "made")
                }.single(part("prod-screw", 0.5, purchased = bought), part("prod-made", 1.0))
            bom.items.map { it.partNumber to it.purchased } shouldBe
                listOf("prod-screw" to bought, "prod-B" to null, "prod-screw" to bought, "prod-made" to null)
            bom.totals.map { it.partNumber to it.purchased } shouldBe
                listOf("prod-screw" to bought, "prod-made" to null)
            bom.root.purchased shouldBe null
            // Purchase data changes no mass.
            bom.root.mass shouldBe BomMass.Known(3.5, 3.5)
        }

        "a designation alone leaves supplier and order number null" {
            val line =
                structure { use("A", "x") }
                    .single(part("prod-x", purchased = PurchaseInfo("Demo pin Y-2")))
                    .items
                    .single()
            line.purchased shouldBe PurchaseInfo("Demo pin Y-2", null, null)
        }

        "a component in a purchased part is refused" {
            val e = structure { use("A", "B") }
            e.use("B", "C")
            val failure =
                shouldThrow<BomException> { e.bom(part("prod-B", purchased = PurchaseInfo("Demo bearing Z-3"))) }
            failure.code shouldBe KStepBomCodes.UNUSABLE_USAGE
            failure.message!! shouldContain "into a purchased part"
        }

        "the example assembly of the CLI".config(timeout = 180.seconds) {
            val script = File(javaClass.getResource("/hello-assembly.kstep.kts")!!.toURI())
            val loaded = KStepScriptHost.eval(script).shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            val bom = billOfMaterials(loaded)
            val assembly = bom.assemblies.single()
            assembly.root.name shouldBe "Housing"
            assembly.items.map { it.partNumber to it.name } shouldBe
                listOf("BRK-001" to "Bracket", "SCR-001" to "Screw")
            assembly.root.mass shouldBe BomMass.Incomplete(null)
            bom.unusedParts.shouldBeEmpty()
        }
    })
