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
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun text(value: String) = Part21Value.Str(value)

private fun ref(id: Int) = Part21Value.Ref(id)

private fun definition(
    id: String,
    revision: String = "C",
): ProductDefinition {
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
    val current = productDefinitionFormation(revision) { ofProduct = part }.getOrThrow()
    return productDefinition("$id-D") {
        formation = current
        frameOfReference = definitionCtx
    }.getOrThrow()
}

class Ap242RevisionSequenceTest :
    StringSpec({
        "formations newest first, then one relationship per pair, earlier as relating".config(timeout = limit) {
            val a = definition("A")
            val b = definition("B")
            val block =
                Ap242RevisionSequence.build(
                    listOf(
                        RevisionSequence(a, listOf(EarlierRevision("B", "thicker"), EarlierRevision("A"))),
                        RevisionSequence(b, listOf(EarlierRevision("A"))),
                    ),
                    startId = 10,
                    formationId = { if (it === a.formation) 2 else 4 },
                    productId = { if (it === a.formation.ofProduct) 1 else 3 },
                )
            block.map { it.id } shouldBe (10..15).toList()
            block.map { it.entityName } shouldBe
                listOf(
                    "PRODUCT_DEFINITION_FORMATION",
                    "PRODUCT_DEFINITION_FORMATION",
                    "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP",
                    "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP",
                    "PRODUCT_DEFINITION_FORMATION",
                    "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP",
                )
            block[0].args shouldBe listOf(text("B"), text("thicker"), ref(1))
            block[1].args shouldBe listOf(text("A"), Part21Value.Unset, ref(1))
            block[2].args shouldBe listOf(text("1"), text("sequence"), text(""), ref(10), ref(2))
            block[3].args shouldBe listOf(text("2"), text("sequence"), text(""), ref(11), ref(10))
            block[4].args shouldBe listOf(text("A"), Part21Value.Unset, ref(3))
            block[5].args shouldBe listOf(text("3"), text("sequence"), text(""), ref(14), ref(4))
        }

        "no sequence, no block".config(timeout = limit) {
            Ap242RevisionSequence.build(emptyList(), 1, { 1 }, { 1 }).shouldBeEmpty()
            Ap242RevisionSequence.check(emptyList())
        }

        "what cannot be written is refused without its values".config(timeout = limit) {
            val a = definition("A")

            fun many(count: Int) = List(count) { EarlierRevision("r$it") }

            fun refused(vararg sequences: RevisionSequence) {
                val failure = shouldThrow<ShapeExportException> { Ap242RevisionSequence.check(sequences.toList()) }
                failure.message!! shouldNotContain "Secret"
            }
            Ap242RevisionSequence.check(listOf(RevisionSequence(a, many(Ap242RevisionSequence.MAX_EARLIER))))
            refused(RevisionSequence(a, many(Ap242RevisionSequence.MAX_EARLIER + 1)))
            refused(RevisionSequence(a, emptyList()))
            refused(RevisionSequence(a, listOf(EarlierRevision("Secret"), EarlierRevision("Secret"))))
            refused(RevisionSequence(a, listOf(EarlierRevision("C"))))
            refused(
                RevisionSequence(a, listOf(EarlierRevision("B"))),
                RevisionSequence(a, listOf(EarlierRevision("A"))),
            )
        }

        "an id beyond the 32-bit range is refused".config(timeout = limit) {
            val sequences = listOf(RevisionSequence(definition("A"), listOf(EarlierRevision("B"))))
            shouldThrow<ShapeExportException> {
                Ap242RevisionSequence.build(sequences, Int.MAX_VALUE, { 1 }, { 2 })
            }
            Ap242RevisionSequence.build(sequences, Int.MAX_VALUE - 1, { 1 }, { 2 }).last().id shouldBe Int.MAX_VALUE
        }
    })
