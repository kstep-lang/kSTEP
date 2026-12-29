package dev.kstep.shape

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

private val limit = 120.seconds

private fun definitionOf(id: String): ProductDefinition {
    val application = applicationContext { application = "configuration control" }.getOrThrow()
    val productCtx =
        productContext {
            name = "engineering"
            frameOfReference = application
            disciplineType = "mechanical"
        }.getOrThrow()
    val definitionCtx =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = application
            lifeCycleStage = "design"
        }.getOrThrow()
    val part =
        product(id) {
            name = id
            frameOfReference = setOf(productCtx)
        }.getOrThrow()
    val formation = productDefinitionFormation("B") { ofProduct = part }.getOrThrow()
    return productDefinition("$id-D") {
        this.formation = formation
        frameOfReference = definitionCtx
    }.getOrThrow()
}

private val concept = ProductConcept("PC-1", "Pump family", "industrial")

private fun item(
    designs: List<ProductDefinition>,
    id: String = "CI-1",
    name: String = "Variant A",
    concept: ProductConcept = dev.kstep.shape.concept,
    description: String? = null,
    purpose: String? = null,
) = ConfigurationItem(concept, id, name, designs, description, purpose)

private fun str(text: String) = Part21Value.Str(text)

private fun ref(id: Int) = Part21Value.Ref(id)

private fun refused(vararg items: ConfigurationItem): String =
    shouldThrow<ShapeExportException> { Ap242ProductConfiguration.check(items.toList()) }.message!!

class Ap242ProductConfigurationTest :
    StringSpec({
        "exact arguments and order, unset for absent texts".config(timeout = limit) {
            val a = definitionOf("A")
            val b = definitionOf("B")
            val other = ProductConcept("PC-2", "Other", "home", "described")
            val block =
                Ap242ProductConfiguration.build(
                    listOf(
                        item(listOf(a, b)),
                        item(listOf(b), "CI-2", "Variant B", other, "d", "p"),
                        item(listOf(a), "CI-3", "Variant C"),
                    ),
                    startId = 100,
                    contextId = { if (it === a) 1 else 2 },
                    formationId = { if (it === a.formation) 11 else 12 },
                )
            block.map { it.id } shouldBe (100..110).toList()
            block.map { it.entityName to it.args } shouldBe
                listOf(
                    "PRODUCT_CONCEPT_CONTEXT" to listOf(str("unspecified"), ref(1), str("industrial")),
                    "PRODUCT_CONCEPT" to listOf(str("PC-1"), str("Pump family"), Part21Value.Unset, ref(100)),
                    "PRODUCT_CONCEPT_CONTEXT" to listOf(str("unspecified"), ref(2), str("home")),
                    "PRODUCT_CONCEPT" to listOf(str("PC-2"), str("Other"), str("described"), ref(102)),
                    "CONFIGURATION_ITEM" to
                        listOf(str("CI-1"), str("Variant A"), Part21Value.Unset, ref(101), Part21Value.Unset),
                    "CONFIGURATION_DESIGN" to listOf(ref(104), ref(11)),
                    "CONFIGURATION_DESIGN" to listOf(ref(104), ref(12)),
                    "CONFIGURATION_ITEM" to listOf(str("CI-2"), str("Variant B"), str("d"), ref(103), str("p")),
                    "CONFIGURATION_DESIGN" to listOf(ref(107), ref(12)),
                    "CONFIGURATION_ITEM" to
                        listOf(str("CI-3"), str("Variant C"), Part21Value.Unset, ref(101), Part21Value.Unset),
                    "CONFIGURATION_DESIGN" to listOf(ref(109), ref(11)),
                )
        }

        "no items give an empty block".config(timeout = limit) {
            Ap242ProductConfiguration.build(emptyList(), 1, { 1 }, { 1 }).shouldBeEmpty()
            Ap242ProductConfiguration.check(emptyList())
        }

        "every text limit holds at N and N+1".config(timeout = limit) {
            val a = definitionOf("A")

            fun conceptWith(
                id: String = "c",
                name: String = "n",
                segment: String = "s",
                description: String? = null,
            ) = item(listOf(a), concept = ProductConcept(id, name, segment, description))
            val cases: List<Pair<Int, (String) -> ConfigurationItem>> =
                listOf(
                    64 to { t -> conceptWith(id = t) },
                    256 to { t -> conceptWith(name = t) },
                    64 to { t -> conceptWith(segment = t) },
                    256 to { t -> conceptWith(description = t) },
                    64 to { t -> item(listOf(a), id = t) },
                    256 to { t -> item(listOf(a), name = t) },
                    256 to { t -> item(listOf(a), description = t) },
                    256 to { t -> item(listOf(a), purpose = t) },
                )
            for ((index, case) in cases.withIndex()) {
                val (max, make) = case
                withClue("case $index") {
                    Ap242ProductConfiguration.check(listOf(make("x".repeat(max))))
                    refused(make("x".repeat(max + 1)))
                }
            }
        }

        "a text that cannot be written is refused without the value".config(timeout = limit) {
            val a = definitionOf("A")
            val bad = listOf("", "  ", "Zq7\u0007", "Zq7\u202e", "Zq7\u2028", "Zq7\u2029", "Zq7\ud800")
            for (text in bad) {
                refused(item(listOf(a), name = text)) shouldNotContain "Zq7"
                refused(item(listOf(a), purpose = text)) shouldNotContain "Zq7"
                refused(item(listOf(a), concept = ProductConcept("c", "n", text))) shouldNotContain "Zq7"
            }
        }

        "duplicate ids, empty and doubled designs are refused without values".config(timeout = limit) {
            val a = definitionOf("A")
            refused(item(listOf(a), "Zq7"), item(listOf(a), "Zq7")) shouldNotContain "Zq7"
            refused(
                item(listOf(a), "1", concept = ProductConcept("Zq7", "n", "s")),
                item(listOf(a), "2", concept = ProductConcept("Zq7", "n", "s")),
            ) shouldNotContain "Zq7"
            refused(item(emptyList()))
            refused(item(listOf(a, a)))
            // the same concept object for two items is fine
            Ap242ProductConfiguration.check(listOf(item(listOf(a), "1"), item(listOf(a), "2")))
        }

        "item and design limits hold".config(timeout = limit) {
            val definitions = (0..ConfigurationItem.MAX_DESIGNS_PER_ITEM).map { definitionOf("P$it") }
            Ap242ProductConfiguration.check(listOf(item(definitions.dropLast(1))))
            refused(item(definitions))

            val items = (0..ConfigurationItem.MAX_ITEMS).map { item(listOf(definitions[0]), "I$it") }
            Ap242ProductConfiguration.check(items.dropLast(1))
            shouldThrow<ShapeExportException> { Ap242ProductConfiguration.check(items) }

            val thirty = (0 until 30).map { item(definitions.dropLast(1), "T$it") }
            Ap242ProductConfiguration.check(thirty)
            shouldThrow<ShapeExportException> {
                Ap242ProductConfiguration.check(thirty + item(listOf(definitions[0]), "over"))
            }
        }

        "the instance id never overflows".config(timeout = limit) {
            val a = definitionOf("A")
            val one = listOf(item(listOf(a)))
            Ap242ProductConfiguration.build(one, Int.MAX_VALUE - 3, { 1 }, { 2 }).last().id shouldBe Int.MAX_VALUE
            shouldThrow<ShapeExportException> {
                Ap242ProductConfiguration.build(one, Int.MAX_VALUE - 2, { 1 }, { 2 })
            }
        }
    })
