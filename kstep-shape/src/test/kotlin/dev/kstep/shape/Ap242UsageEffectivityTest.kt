package dev.kstep.shape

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
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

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
    val current = productDefinitionFormation("B") { ofProduct = part }.getOrThrow()
    return productDefinition("$id-D") {
        formation = current
        frameOfReference = definitionCtx
    }.getOrThrow()
}

private fun usage(id: String): NextAssemblyUsageOccurrence {
    val definitions = listOf(definitionOf("$id-parent"), definitionOf("$id-child"))
    return nextAssemblyUsageOccurrence(id) {
        name = id
        relatingProductDefinition = definitions[0]
        relatedProductDefinition = definitions[1]
    }.getOrThrow()
}

class Ap242UsageEffectivityTest :
    StringSpec({
        "one instance per entry, id first and usage second, in the order of the list".config(timeout = limit) {
            val a = usage("A")
            val b = usage("B")
            val block =
                Ap242UsageEffectivity.build(
                    listOf(UsageEffectivity(a, "E-2"), UsageEffectivity(b, "E-1"), UsageEffectivity(a, "E-1")),
                    startId = 7,
                ) { if (it === a) 3 else 4 }
            block.map { it.id } shouldBe listOf(7, 8, 9)
            block.map { it.entityName }.distinct() shouldBe listOf("PRODUCT_DEFINITION_EFFECTIVITY")
            block.map { it.args } shouldBe
                listOf(
                    listOf(Part21Value.Str("E-2"), Part21Value.Ref(3)),
                    listOf(Part21Value.Str("E-1"), Part21Value.Ref(4)),
                    listOf(Part21Value.Str("E-1"), Part21Value.Ref(3)),
                )
        }

        "no effectivities give an empty block".config(timeout = limit) {
            Ap242UsageEffectivity.build(emptyList(), 1) { 1 }.shouldBeEmpty()
            Ap242UsageEffectivity.check(emptyList())
        }

        "the same id at two usages is allowed, twice at one usage is refused without the id".config(timeout = limit) {
            val a = usage("A")
            val b = usage("B")
            Ap242UsageEffectivity.check(listOf(UsageEffectivity(a, "Zq7"), UsageEffectivity(b, "Zq7")))
            val failure =
                shouldThrow<ShapeExportException> {
                    Ap242UsageEffectivity.check(listOf(UsageEffectivity(a, "Zq7"), UsageEffectivity(a, "Zq7")))
                }
            failure.message!! shouldNotContain "Zq7"
        }

        "64 ids per usage are accepted, 65 are refused".config(timeout = limit) {
            val a = usage("A")
            val ids = (1..65).map { UsageEffectivity(a, "Zq$it") }
            Ap242UsageEffectivity.check(ids.take(64))
            shouldThrow<ShapeExportException> { Ap242UsageEffectivity.check(ids) }.message!! shouldNotContain "Zq"
        }

        "the total limit holds".config(timeout = limit) {
            val usages = (1..469).map { usage("U$it") }
            val all = (0..UsageEffectivity.MAX_TOTAL).map { UsageEffectivity(usages[it / 64], "E${it % 64}") }
            Ap242UsageEffectivity.check(all.dropLast(1))
            shouldThrow<ShapeExportException> { Ap242UsageEffectivity.check(all) }
        }

        "an id that cannot be written is refused without the value".config(timeout = limit) {
            val a = usage("A")
            for (id in listOf("", "  ", "Zq7".repeat(30), "Zq7\u0007", "Zq7\u202e", "Zq7\ud800")) {
                val failure =
                    shouldThrow<ShapeExportException> { Ap242UsageEffectivity.check(listOf(UsageEffectivity(a, id))) }
                failure.message!! shouldNotContain "Zq7"
            }
        }

        "the instance id never overflows".config(timeout = limit) {
            val a = usage("A")
            val one = listOf(UsageEffectivity(a, "x"))
            Ap242UsageEffectivity.build(one, Int.MAX_VALUE) { 1 }.single().id shouldBe Int.MAX_VALUE
            shouldThrow<ShapeExportException> {
                Ap242UsageEffectivity.build(one + UsageEffectivity(a, "y"), Int.MAX_VALUE) { 1 }
            }
        }
    })
