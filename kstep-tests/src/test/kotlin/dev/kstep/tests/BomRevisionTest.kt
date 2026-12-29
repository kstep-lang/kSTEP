package dev.kstep.tests

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.script.BomException
import dev.kstep.script.KStepBomCodes
import dev.kstep.script.billOfMaterials
import dev.kstep.script.stepFile
import dev.kstep.script.topAssemblyDefinitions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.time.Duration.Companion.seconds

private val application = applicationContext { application = "configuration control" }.getOrThrow()
private val productCtx =
    productContext {
        name = "engineering"
        frameOfReference = application
        disciplineType = "mechanical"
    }.getOrThrow()
private val definitionCtx =
    productDefinitionContext {
        name = "engineering"
        frameOfReference = application
        lifeCycleStage = "design"
    }.getOrThrow()

private fun definition(
    number: String,
    revision: String = "$number-F",
): ProductDefinition {
    val part =
        product(number) {
            name = number
            frameOfReference = setOf(productCtx)
        }.getOrThrow()
    val formation = productDefinitionFormation(revision) { ofProduct = part }.getOrThrow()
    return productDefinition("$number-D") {
        this.formation = formation
        frameOfReference = definitionCtx
    }.getOrThrow()
}

private fun usage(
    id: String,
    parent: ProductDefinition,
    child: ProductDefinition,
): NextAssemblyUsageOccurrence =
    nextAssemblyUsageOccurrence(id) {
        name = id
        relatingProductDefinition = parent
        relatedProductDefinition = child
    }.getOrThrow()

private fun model(
    vararg usages: NextAssemblyUsageOccurrence,
    revised: List<ProductDefinition> = emptyList(),
) = stepFile(fileName = "x.step") {
    usages.forEach { root(it) }
    revised.forEach { revision(it) }
}

/** Revisions in the parts list and the top assemblies of a model (ADR-0234). No OCCT. */
class BomRevisionTest :
    StringSpec({
        val limit = 60.seconds

        "lines and totals carry the declared revision, never the formation id alone".config(timeout = limit) {
            val top = definition("T", "A")
            val part = definition("P", "B")
            val other = definition("Q")
            val bom = billOfMaterials(model(usage("U", top, part), usage("V", top, other), revised = listOf(part)))
            val assembly = bom.assemblies.single()
            assembly.root.revision shouldBe null
            assembly.items.map { it.revision } shouldBe listOf("B", null)
            assembly.totals.map { it.revision } shouldBe listOf("B", null)
        }

        "the top definitions are the instances themselves".config(timeout = limit) {
            val top = definition("T")
            val sub = definition("S")
            val part = definition("P")
            val tops = topAssemblyDefinitions(model(usage("U", top, sub), usage("V", sub, part)))
            tops.single() shouldBeSameInstanceAs top
        }

        "a cycle and a doubled number fail like the parts list".config(timeout = limit) {
            val a = definition("A")
            val b = definition("B")
            val cycle = model(usage("U", a, b), usage("V", b, a))
            shouldThrow<BomException> { topAssemblyDefinitions(cycle) }.code shouldBe KStepBomCodes.CYCLE
            val doubled = model(usage("U", a, b), usage("V", a, definition("B")))
            shouldThrow<BomException> { topAssemblyDefinitions(doubled) }.code shouldBe
                KStepBomCodes.DUPLICATE_NUMBER
        }
    })
