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
import io.kotest.matchers.string.shouldNotContain
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

// recognisably fictitious (ADR-0235)
private val erika =
    RevisionApprover(
        personId = "E-17",
        organization = "Example GmbH",
        role = "design release",
        lastName = "Mustermann",
        firstName = "Erika",
    )
private val january: LocalDate = LocalDate.of(2026, 1, 15)

private fun text(value: String) = Part21Value.Str(value)

private fun number(value: Int) = Part21Value.Num(value.toString())

private fun ref(id: Int) = Part21Value.Ref(id)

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

        "without approver and date the block is unchanged, and it is a prefix of the block with them"
            .config(timeout = limit) {
                val a = definition("A")
                val b = definition("B")
                val plain =
                    listOf(
                        RevisionStatusAssignment(a, RevisionStatus.APPROVED),
                        RevisionStatusAssignment(b, RevisionStatus.APPROVED),
                    )
                val detailed =
                    listOf(
                        RevisionStatusAssignment(a, RevisionStatus.APPROVED, erika, january),
                        RevisionStatusAssignment(b, RevisionStatus.APPROVED),
                    )
                val before = Ap242RevisionStatus.build(plain, 10) { 1 }
                before.map { it.entityName } shouldBe
                    listOf("APPROVAL_STATUS") +
                    List(2) { listOf("APPROVAL", "APPLIED_APPROVAL_ASSIGNMENT") }.flatten()
                Ap242RevisionStatus.build(detailed, 10) { 1 }.take(before.size) shouldBe before
            }

        "approver and date: entities and argument order, CALENDAR_DATE is year, day, month".config(timeout = limit) {
            val one = listOf(RevisionStatusAssignment(definition("A"), RevisionStatus.APPROVED, erika, january))
            val block = Ap242RevisionStatus.build(one, 10) { 1 }.drop(3)
            block.map { it.id } shouldBe (13..19).toList()
            block.map { it.entityName to it.args } shouldBe
                listOf(
                    "PERSON" to
                        listOf(
                            text("E-17"),
                            text("Mustermann"),
                            text("Erika"),
                            Part21Value.Unset,
                            Part21Value.Unset,
                            Part21Value.Unset,
                        ),
                    "ORGANIZATION" to listOf(Part21Value.Unset, text("Example GmbH"), Part21Value.Unset),
                    "PERSON_AND_ORGANIZATION" to listOf(ref(13), ref(14)),
                    "APPROVAL_ROLE" to listOf(text("design release")),
                    "APPROVAL_PERSON_ORGANIZATION" to listOf(ref(15), ref(11), ref(16)),
                    "CALENDAR_DATE" to listOf(number(2026), number(15), number(1)),
                    "APPROVAL_DATE_TIME" to listOf(ref(18), ref(11)),
                )
        }

        "only an approver, only a date, and a missing name is unset".config(timeout = limit) {
            val approverOnly =
                RevisionStatusAssignment(
                    definition("A"),
                    RevisionStatus.APPROVED,
                    erika.copy(firstName = null),
                )
            val dateOnly =
                RevisionStatusAssignment(definition("B"), RevisionStatus.APPROVED, approvalDate = january)
            val first = Ap242RevisionStatus.build(listOf(approverOnly), 1) { 1 }
            first.drop(3).map { it.entityName } shouldBe
                listOf(
                    "PERSON",
                    "ORGANIZATION",
                    "PERSON_AND_ORGANIZATION",
                    "APPROVAL_ROLE",
                    "APPROVAL_PERSON_ORGANIZATION",
                )
            first[3].args[2] shouldBe Part21Value.Unset
            Ap242RevisionStatus.build(listOf(dateOnly), 1) { 1 }.drop(3).map { it.entityName } shouldBe
                listOf("CALENDAR_DATE", "APPROVAL_DATE_TIME")
        }

        "equal values are written once, different ones separately".config(timeout = limit) {
            val assignments =
                listOf(
                    RevisionStatusAssignment(definition("A"), RevisionStatus.APPROVED, erika, january),
                    RevisionStatusAssignment(definition("B"), RevisionStatus.APPROVED, erika.copy(), january),
                    RevisionStatusAssignment(
                        definition("C"),
                        RevisionStatus.APPROVED,
                        erika.copy(role = "check"),
                        january.plusDays(1),
                    ),
                )
            val count = Ap242RevisionStatus.build(assignments, 1) { 1 }.groupingBy { it.entityName }.eachCount()
            count["PERSON"] shouldBe 1
            count["ORGANIZATION"] shouldBe 1
            count["PERSON_AND_ORGANIZATION"] shouldBe 1
            count["APPROVAL_ROLE"] shouldBe 2
            count["APPROVAL_PERSON_ORGANIZATION"] shouldBe 3
            count["CALENDAR_DATE"] shouldBe 2
            count["APPROVAL_DATE_TIME"] shouldBe 3
        }

        "an id overflow in the details is refused".config(timeout = limit) {
            val one = listOf(RevisionStatusAssignment(definition("A"), RevisionStatus.APPROVED, erika, january))
            Ap242RevisionStatus.build(one, Int.MAX_VALUE - 9) { 1 }.last().id shouldBe Int.MAX_VALUE
            shouldThrow<ShapeExportException> { Ap242RevisionStatus.build(one, Int.MAX_VALUE - 8) { 1 } }
        }

        "toString of the approver shows no value".config(timeout = limit) {
            val shown = "$erika"
            for (value in listOf("E-17", "Mustermann", "Erika", "Example", "release")) shown shouldNotContain value
        }
    })
