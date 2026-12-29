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
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun definition(id: String): ProductDefinition {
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
    val revision = productDefinitionFormation("A") { ofProduct = part }.getOrThrow()
    return productDefinition("$id-D") {
        formation = revision
        frameOfReference = definitionCtx
    }.getOrThrow()
}

class Ap242RevisionStatusTest :
    StringSpec({
        "statuses are shared, every part gets its approval and assignment on the formation".config(timeout = limit) {
            val a = definition("A")
            val b = definition("B")
            val c = definition("C")
            val assignments =
                listOf(
                    RevisionStatusAssignment(a, RevisionStatus.APPROVED),
                    RevisionStatusAssignment(b, RevisionStatus.WITHDRAWN),
                    RevisionStatusAssignment(c, RevisionStatus.APPROVED),
                )
            val formations = mapOf(a.formation to 101, b.formation to 102)
            val block =
                Ap242RevisionStatus.build(assignments, 10) { f ->
                    formations.entries.firstOrNull { it.key === f }?.value ?: 103
                }

            block.map { it.id } shouldBe (10..17).toList()
            block.map { it.entityName } shouldBe
                listOf("APPROVAL_STATUS", "APPROVAL_STATUS") +
                List(3) { listOf("APPROVAL", "APPLIED_APPROVAL_ASSIGNMENT") }.flatten()
            block[0].args shouldBe listOf(Part21Value.Str("approved"))
            block[1].args shouldBe listOf(Part21Value.Str("withdrawn"))
            block[2].args shouldBe listOf(Part21Value.Ref(10), Part21Value.Str("unspecified"))
            block[3].args shouldBe listOf(Part21Value.Ref(12), Part21Value.ListValue(listOf(Part21Value.Ref(101))))
            block[4].args[0] shouldBe Part21Value.Ref(11)
            block[6].args[0] shouldBe Part21Value.Ref(10)
        }

        "no entries, no block".config(timeout = limit) {
            Ap242RevisionStatus.build(emptyList(), 1) { error("not called") }.shouldBeEmpty()
            Ap242RevisionStatus.check(emptyList())
        }

        "two entries for one formation are refused".config(timeout = limit) {
            val a = definition("A")
            val failure =
                shouldThrow<ShapeExportException> {
                    Ap242RevisionStatus.check(
                        listOf(
                            RevisionStatusAssignment(a, RevisionStatus.APPROVED),
                            RevisionStatusAssignment(a, RevisionStatus.DISAPPROVED),
                        ),
                    )
                }
            failure.message!! shouldContain "more than one revision status"
            // equal but distinct objects are two revisions
            Ap242RevisionStatus.check(
                listOf(
                    RevisionStatusAssignment(definition("B"), RevisionStatus.APPROVED),
                    RevisionStatusAssignment(definition("B"), RevisionStatus.APPROVED),
                ),
            )
        }

        "an id overflow is refused, the last id itself is usable".config(timeout = limit) {
            val one = listOf(RevisionStatusAssignment(definition("A"), RevisionStatus.APPROVED))
            Ap242RevisionStatus.build(one, Int.MAX_VALUE - 2) { 1 }.map { it.id } shouldBe
                listOf(Int.MAX_VALUE - 2, Int.MAX_VALUE - 1, Int.MAX_VALUE)
            shouldThrow<ShapeExportException> { Ap242RevisionStatus.build(one, Int.MAX_VALUE - 1) { 1 } }
        }
    })
