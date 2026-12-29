package dev.kstep.shape.importer

import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.validation.listOfRefs
import dev.kstep.shape.validation.ref
import dev.kstep.shape.validation.simple
import dev.kstep.shape.validation.str
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private val limit = 120.seconds

/** Product `base` (id `<name>-id`), formation `base + 1`. */
private fun part(
    base: Int,
    name: String,
    revision: String = "B",
    description: Part21Value = Part21Value.Unset,
    entity: String = "PRODUCT_DEFINITION_FORMATION",
): List<Part21EntityInstance> =
    listOf(
        simple(base, "PRODUCT", str("$name-id"), str(name), Part21Value.Unset, listOfRefs()),
        simple(base + 1, entity, str(revision), description, ref(base)),
    )

/** Status `base`, approval `base + 1`, assignment `base + 2`. */
private fun approval(
    base: Int,
    status: String,
    vararg items: Int,
    entity: String = "APPLIED_APPROVAL_ASSIGNMENT",
): List<Part21EntityInstance> =
    listOf(
        simple(base, "APPROVAL_STATUS", str(status)),
        simple(base + 1, "APPROVAL", ref(base), str("unspecified")),
        simple(base + 2, entity, ref(base + 1), listOfRefs(*items)),
    )

private fun read(vararg groups: List<Part21EntityInstance>) = RevisionReader.read(groups.toList().flatten())

private fun RevisionRead.of(name: String) = byProductName.getValue(name)

class RevisionReaderTest :
    StringSpec({
        "the block kSTEP writes, and CC_DESIGN_APPROVAL".config(timeout = limit) {
            for (entity in listOf("APPLIED_APPROVAL_ASSIGNMENT", "CC_DESIGN_APPROVAL")) {
                withClue(entity) {
                    val result =
                        read(part(1, "A", description = str("new hole")), approval(10, "approved", 2, entity = entity))
                    val revision = result.of("A")
                    revision.id shouldBe "B"
                    revision.description shouldBe "new hole"
                    revision.approvalState shouldBe ImportedApprovalState.READ
                    revision.status shouldBe RevisionStatus.APPROVED
                    revision.statusText shouldBe "approved"
                    revision.approvals shouldBe 1
                    result.summary.status shouldBe RevisionReadStatus.READ
                    result.summary.unrecognised shouldBe 0
                    result.summary.notEvaluated shouldBe 0
                    result.summary.unassigned shouldBe 0
                }
            }
        }

        "every status, in any case and with spaces or underscores".config(timeout = limit) {
            for (status in RevisionStatus.entries) {
                for (text in listOf(status.stepText, status.stepText.uppercase().replace('_', ' '))) {
                    withClue(text) { read(part(1, "A"), approval(10, text, 2)).of("A").status shouldBe status }
                }
            }
        }

        "a formation subtype counts, a formation relationship does not".config(timeout = limit) {
            val subtype = "PRODUCT_DEFINITION_FORMATION_WITH_SPECIFIED_SOURCE"
            read(part(1, "A", entity = subtype), approval(10, "approved", 2)).of("A").id shouldBe "B"

            val relationship =
                simple(20, "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP", str("r"), str("n"), ref(1), ref(2), ref(2))
            val result = read(part(1, "A"), listOf(relationship), approval(10, "approved", 20))
            result.of("A").approvalState shouldBe ImportedApprovalState.NONE
            result.summary.notEvaluated shouldBe 1
        }

        "the placeholder <productId>-F and an empty id state no revision".config(timeout = limit) {
            for (id in listOf("A-id-F", "")) {
                val result = read(part(1, "A", revision = id))
                result.byProductName.keys.shouldBeEmpty()
                result.summary.status shouldBe RevisionReadStatus.NONE
                // with an approval the status is reported, without a revision id
                val approved = read(part(1, "A", revision = id), approval(10, "approved", 2)).of("A")
                approved.id shouldBe null
                approved.status shouldBe RevisionStatus.APPROVED
            }
            read(part(1, "A", revision = "B-id-F")).of("A").id shouldBe "B-id-F"
        }

        "two formations of one product are not assigned".config(timeout = limit) {
            val second = simple(3, "PRODUCT_DEFINITION_FORMATION", str("C"), Part21Value.Unset, ref(1))
            val result = read(part(1, "A"), listOf(second), approval(10, "approved", 2))
            result.byProductName.keys.shouldBeEmpty()
            result.summary.unassigned shouldBe 2
            result.byFormation.getValue(2).status shouldBe RevisionStatus.APPROVED
        }

        "a product name used twice is not assigned".config(timeout = limit) {
            val result = read(part(1, "A"), part(3, "A"), approval(10, "approved", 2))
            result.byProductName.keys.shouldBeEmpty()
            result.summary.unassigned shouldBe 2
        }

        "an empty product name falls back to the product id".config(timeout = limit) {
            val product = simple(1, "PRODUCT", str("P1"), str(""), Part21Value.Unset, listOfRefs())
            val formation = simple(2, "PRODUCT_DEFINITION_FORMATION", str("B"), Part21Value.Unset, ref(1))
            read(listOf(product, formation)).of("P1").id shouldBe "B"
        }

        "equal approvals are read, different ones conflict, an unknown text stays unknown".config(timeout = limit) {
            val same = read(part(1, "A"), approval(10, "not_yet_approved", 2), approval(20, "Not Yet Approved", 2))
            same.of("A").status shouldBe RevisionStatus.NOT_YET_APPROVED
            same.of("A").approvals shouldBe 2

            val different = read(part(1, "A"), approval(10, "approved", 2), approval(20, "disapproved", 2)).of("A")
            different.approvalState shouldBe ImportedApprovalState.CONFLICTING
            different.status shouldBe null
            different.statusText shouldBe null

            val unknown = read(part(1, "A"), approval(10, "released", 2)).of("A")
            unknown.approvalState shouldBe ImportedApprovalState.UNKNOWN
            unknown.status shouldBe null
            unknown.statusText shouldBe "released"
        }

        "the same formation twice in one assignment counts once".config(timeout = limit) {
            read(part(1, "A"), approval(10, "approved", 2, 2)).of("A").approvals shouldBe 1
        }

        "an approval of something else is not evaluated".config(timeout = limit) {
            val definition = simple(3, "PRODUCT_DEFINITION", str("D"), Part21Value.Unset, ref(2), ref(99))
            val result = read(part(1, "A"), listOf(definition), approval(10, "approved", 3))
            result.of("A").approvalState shouldBe ImportedApprovalState.NONE
            result.summary.notEvaluated shouldBe 1
            result.summary.unrecognised shouldBe 0
        }

        "broken assignments are counted and never crash".config(timeout = limit) {
            val status = simple(10, "APPROVAL_STATUS", str("approved"))
            val good = simple(11, "APPROVAL", ref(10), str("unspecified"))

            fun assignment(vararg args: Part21Value) = simple(12, "APPLIED_APPROVAL_ASSIGNMENT", *args)
            val broken: Map<String, List<Part21EntityInstance>> =
                mapOf(
                    "no arguments" to listOf(assignment()),
                    "no items" to listOf(status, good, assignment(ref(11))),
                    "empty items" to listOf(status, good, assignment(ref(11), listOfRefs())),
                    "items not a list" to listOf(status, good, assignment(ref(11), ref(2))),
                    "item is a number" to
                        listOf(status, good, assignment(ref(11), Part21Value.ListValue(listOf(Part21Value.Num("2"))))),
                    "dangling item" to listOf(status, good, assignment(ref(11), listOfRefs(777))),
                    "dangling approval" to listOf(assignment(ref(777), listOfRefs(2))),
                    "approval is itself" to listOf(assignment(ref(12), listOfRefs(2))),
                    "approval of wrong type" to listOf(status, assignment(ref(10), listOfRefs(2))),
                    "approval without status" to
                        listOf(simple(11, "APPROVAL"), assignment(ref(11), listOfRefs(2))),
                    "status of wrong type" to
                        listOf(simple(11, "APPROVAL", ref(2), str("u")), assignment(ref(11), listOfRefs(2))),
                    "status is a number" to
                        listOf(
                            simple(10, "APPROVAL_STATUS", Part21Value.Num("1")),
                            good,
                            assignment(ref(11), listOfRefs(2)),
                        ),
                    "complex instance" to
                        listOf(
                            Part21ComplexInstance(
                                12,
                                listOf(Part21InstancePart("APPLIED_APPROVAL_ASSIGNMENT", emptyList())),
                            ),
                        ),
                )
            for ((name, instances) in broken) {
                withClue(name) {
                    val result = read(part(1, "A"), instances)
                    result.summary.unrecognised shouldBe 1
                    result.of("A").approvalState shouldBe ImportedApprovalState.NONE
                }
            }
        }

        "a formation whose product is missing or of the wrong type is not a revision".config(timeout = limit) {
            val formation = simple(2, "PRODUCT_DEFINITION_FORMATION", str("B"), Part21Value.Unset, ref(2))
            val result = read(listOf(formation), approval(10, "approved", 2))
            result.byFormation.keys.shouldBeEmpty()
            result.summary.unrecognised shouldBe 1
        }

        "the item limit itself is read, one more is not walked".config(timeout = limit) {
            val max = RevisionReader.MAX_ITEMS_PER_ASSIGNMENT
            val atLimit = read(part(1, "A"), approval(10, "approved", *IntArray(max) { 2 }))
            atLimit.of("A").status shouldBe RevisionStatus.APPROVED
            val over = read(part(1, "A"), approval(10, "approved", *IntArray(max + 1) { 2 }))
            over.of("A").approvalState shouldBe ImportedApprovalState.UNKNOWN
            over.summary.unrecognised shouldBe 1
            over.summary.truncated shouldBe true
        }

        "a skipped oversized assignment can contradict, so nothing is reported as read".config(timeout = limit) {
            val over = IntArray(RevisionReader.MAX_ITEMS_PER_ASSIGNMENT + 1) { 2 }
            val result = read(part(1, "A"), approval(10, "approved", 2), approval(20, "withdrawn", *over))
            result.summary.truncated shouldBe true
            result.of("A").approvalState shouldBe ImportedApprovalState.UNKNOWN
            result.of("A").status shouldBe null
            result.of("A").statusText shouldBe null
        }

        "beyond the assignment limit the result is truncated, no status is reported as read".config(timeout = limit) {
            val max = RevisionReader.MAX_ASSIGNMENTS

            fun many(count: Int): List<Part21EntityInstance> =
                listOf(simple(10, "APPROVAL_STATUS", str("approved")), simple(11, "APPROVAL", ref(10), str("u"))) +
                    List(count) { simple(100 + it, "APPLIED_APPROVAL_ASSIGNMENT", ref(11), listOfRefs(2)) }

            val atLimit = read(part(1, "A"), many(max))
            atLimit.summary.truncated shouldBe false
            atLimit.of("A").status shouldBe RevisionStatus.APPROVED
            atLimit.of("A").approvals shouldBe max

            val over = read(part(1, "A"), many(max + 1))
            over.summary.truncated shouldBe true
            over.of("A").approvalState shouldBe ImportedApprovalState.UNKNOWN
            over.of("A").status shouldBe null
            over.of("A").statusText shouldBe null

            // the only approval of B lies beyond the limit: not "none"
            val last =
                read(
                    part(1, "A"),
                    part(3, "B"),
                    many(max),
                    listOf(simple(99_999, "APPLIED_APPROVAL_ASSIGNMENT", ref(11), listOfRefs(4))),
                )
            last.summary.truncated shouldBe true
            last.of("B").approvalState shouldBe ImportedApprovalState.UNKNOWN
            last.of("B").approvals shouldBe 0
        }

        "long texts shared by very many instances are shortened and stay cheap".config(timeout = limit) {
            val long = "x".repeat(100_000)
            val product = simple(1, "PRODUCT", str(long), str(long), Part21Value.Unset, listOfRefs())
            val status = simple(10, "APPROVAL_STATUS", str("approved$long"))
            val approval = simple(11, "APPROVAL", ref(10), str("u"))
            val formations =
                List(5_000) {
                    simple(1000 + it, "PRODUCT_DEFINITION_FORMATION", str(long), str(long), ref(1))
                }
            val assignments =
                List(5_000) { simple(10_000 + it, "APPLIED_APPROVAL_ASSIGNMENT", ref(11), listOfRefs(1000 + it)) }
            val result = read(listOf(product, status, approval), formations, assignments)
            val revision = result.byFormation.getValue(1000)
            revision.id!!.length shouldBe RevisionReader.MAX_ID_CHARS
            revision.description!!.length shouldBe RevisionReader.MAX_DESCRIPTION_CHARS
            revision.statusText!!.length shouldBe RevisionReader.MAX_STATUS_CHARS
            revision.approvalState shouldBe ImportedApprovalState.UNKNOWN
            result.summary.unassigned shouldBe 5_000
        }

        "control, format and bidi characters never come out".config(timeout = limit) {
            val bad = "a\u001b[31m\u202eb\u2028c\u0007\ud800"
            val revision =
                read(part(1, "A", revision = bad, description = str(bad)), approval(10, bad, 2)).of("A")
            for (text in listOf(revision.id!!, revision.description!!, revision.statusText!!)) {
                text.none { it.isISOControl() || it == '\u202e' || it == '\u2028' } shouldBe true
                text.last().isHighSurrogate() shouldBe false
            }
        }

        "a file without any revision data states none".config(timeout = limit) {
            val result = read(part(1, "A", revision = ""))
            result.summary.status shouldBe RevisionReadStatus.NONE
            read().summary.status shouldBe RevisionReadStatus.NONE
        }

        "the deadline passes through, any other failure gives not read".config(timeout = limit) {
            val instances = part(1, "A")
            shouldThrow<StepImporter.LimitExceeded> {
                RevisionReader.read(instances) { throw StepImporter.LimitExceeded("late") }
            }
            val failing =
                object : AbstractList<Part21EntityInstance>() {
                    override val size = 1

                    override fun get(index: Int): Part21EntityInstance = error("boom")
                }
            val summary = RevisionReader.examine(failing, null).summary
            summary.status shouldBe RevisionReadStatus.NOT_READ
            summary.reason shouldBe "the revisions of the file could not be read"
        }
    })
