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
import java.time.LocalDate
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

private fun optional(value: String?) = value?.let { str(it) } ?: Part21Value.Unset

private fun num(lexeme: String) = Part21Value.Num(lexeme)

/** Person `base`, organization `base + 1`, both `base + 2`, role `base + 3`, record `base + 4` (ADR-0235). */
private fun approver(
    base: Int,
    approval: Int,
    id: String = "E-17",
    last: String? = "Mustermann",
    first: String? = "Erika",
    organization: String = "Example GmbH",
    role: String = "design release",
): List<Part21EntityInstance> =
    listOf(
        simple(base, "PERSON", str(id), optional(last), optional(first)),
        simple(base + 1, "ORGANIZATION", Part21Value.Unset, str(organization), Part21Value.Unset),
        simple(base + 2, "PERSON_AND_ORGANIZATION", ref(base), ref(base + 1)),
        simple(base + 3, "APPROVAL_ROLE", str(role)),
        simple(base + 4, "APPROVAL_PERSON_ORGANIZATION", ref(base + 2), ref(approval), ref(base + 3)),
    )

/** Calendar date `base` (year, day, month), record `base + 1`. */
private fun date(
    base: Int,
    approval: Int,
    year: String = "2026",
    day: String = "15",
    month: String = "1",
    entity: String = "CALENDAR_DATE",
): List<Part21EntityInstance> =
    listOf(
        simple(base, entity, num(year), num(day), num(month)),
        simple(base + 1, "APPROVAL_DATE_TIME", ref(base), ref(approval)),
    )

/** Part A with one approval (id 11) and the given records. */
private fun detailed(vararg groups: List<Part21EntityInstance>): RevisionRead =
    RevisionReader.read(part(1, "A") + approval(10, "approved", 2) + groups.toList().flatten())

private fun read(vararg groups: List<Part21EntityInstance>) = RevisionReader.read(groups.toList().flatten())

private fun RevisionRead.of(name: String) = byProductName.getValue(name)

private fun formation(
    id: Int,
    revision: String,
    product: Int = 1,
): Part21EntityInstance = simple(id, "PRODUCT_DEFINITION_FORMATION", str(revision), Part21Value.Unset, ref(product))

private fun definition(
    id: Int,
    formation: Int,
    entity: String = "PRODUCT_DEFINITION",
): Part21EntityInstance = simple(id, entity, str("d"), Part21Value.Unset, ref(formation), ref(99))

private fun sequence(
    id: Int,
    earlier: Int,
    later: Int,
    name: Part21Value = str("sequence"),
): Part21EntityInstance =
    simple(id, "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP", str("$id"), name, str(""), ref(earlier), ref(later))

/** Product 1 with current formation 2 ("A", defined by 5), before it 3 ("Z") and before that 4 ("M"). */
private fun history(): List<Part21EntityInstance> =
    part(1, "A", revision = "A") +
        listOf(definition(5, 2), formation(3, "Z"), formation(4, "M"), sequence(10, 3, 2), sequence(11, 4, 3))

private fun RevisionRead.sequence(name: String = "A") = of(name).sequence

private fun RevisionRead.earlierIds(name: String = "A") = sequence(name).earlier.map { it.id }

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

        "approver and date of an approval are read, the date is year, day, month".config(timeout = limit) {
            val result = detailed(approver(20, 11), date(30, 11))
            val revision = result.of("A")
            revision.approverState shouldBe ImportedApprovalDetailState.READ
            val read = revision.approver!!
            listOf(read.personId, read.lastName, read.firstName, read.organization, read.role) shouldBe
                listOf("E-17", "Mustermann", "Erika", "Example GmbH", "design release")
            revision.approvalDateState shouldBe ImportedApprovalDetailState.READ
            revision.approvalDate shouldBe LocalDate.of(2026, 1, 15)
            result.summary.unrecognised shouldBe 0
            result.summary.detailsTruncated shouldBe false
            "$read".contains("Mustermann") shouldBe false

            val none = detailed().of("A")
            none.approverState shouldBe ImportedApprovalDetailState.NONE
            none.approvalDateState shouldBe ImportedApprovalDetailState.NONE
            none.approver shouldBe null
            none.approvalDate shouldBe null
        }

        "a person alone and an organization alone are read".config(timeout = limit) {
            val role = simple(30, "APPROVAL_ROLE", str("check"))
            val person = simple(31, "PERSON", str("E-17"), str("Mustermann"), Part21Value.Unset)
            val organization = simple(32, "ORGANIZATION", Part21Value.Unset, str("Example GmbH"), Part21Value.Unset)

            fun record(of: Int) = simple(33, "APPROVAL_PERSON_ORGANIZATION", ref(of), ref(11), ref(30))
            val alone = detailed(listOf(role, person, record(31))).of("A").approver!!
            listOf(alone.personId, alone.lastName, alone.firstName, alone.organization, alone.role) shouldBe
                listOf("E-17", "Mustermann", null, null, "check")
            val company = detailed(listOf(role, organization, record(32))).of("A").approver!!
            listOf(company.personId, company.lastName, company.organization) shouldBe
                listOf(null, null, "Example GmbH")
        }

        "equal statements stay read, different ones and several approvals are ambiguous".config(timeout = limit) {
            val same = detailed(approver(20, 11), approver(40, 11), date(30, 11), date(50, 11)).of("A")
            same.approverState shouldBe ImportedApprovalDetailState.READ
            same.approvalDateState shouldBe ImportedApprovalDetailState.READ

            val other = detailed(approver(20, 11), approver(40, 11, last = "Muster"), date(30, 11)).of("A")
            other.approverState shouldBe ImportedApprovalDetailState.AMBIGUOUS
            other.approver shouldBe null
            other.approvalDateState shouldBe ImportedApprovalDetailState.READ
            val dates = detailed(date(30, 11), date(50, 11, day = "16"), date(60, 11)).of("A")
            dates.approvalDateState shouldBe ImportedApprovalDetailState.AMBIGUOUS
            dates.approvalDate shouldBe null

            // two approvals of one formation: even one statement cannot be attributed
            val two =
                detailed(approval(50, "approved", 2), approver(20, 11), date(30, 51)).of("A")
            two.approvalState shouldBe ImportedApprovalState.READ
            two.approverState shouldBe ImportedApprovalDetailState.AMBIGUOUS
            two.approvalDateState shouldBe ImportedApprovalDetailState.AMBIGUOUS

            // the same approval over two assignments is one approval
            val again = simple(60, "APPLIED_APPROVAL_ASSIGNMENT", ref(11), listOfRefs(2))
            val once = detailed(listOf(again), approver(20, 11)).of("A")
            once.approvals shouldBe 2
            once.approverState shouldBe ImportedApprovalDetailState.READ
        }

        "records of an approval of something else are ignored".config(timeout = limit) {
            val result = detailed(approval(50, "approved", 999), approver(20, 51), date(30, 51))
            result.of("A").approverState shouldBe ImportedApprovalDetailState.NONE
            result.of("A").approvalDateState shouldBe ImportedApprovalDetailState.NONE
        }

        "broken approver records are unreadable and never crash".config(timeout = limit) {
            val good = approver(20, 11)

            fun replaced(
                id: Int,
                entity: String,
                vararg args: Part21Value,
            ) = good.map { if (it.id == id) simple(id, entity, *args) else it }
            val text = str("x")
            val broken: Map<String, List<Part21EntityInstance>> =
                mapOf(
                    "dangling person" to good.filter { it.id != 20 },
                    "dangling organization" to good.filter { it.id != 21 },
                    "dangling both" to good.filter { it.id != 22 },
                    "dangling role" to good.filter { it.id != 23 },
                    "role of wrong type" to replaced(23, "OBJECT_ROLE", text),
                    "role name is a number" to replaced(23, "APPROVAL_ROLE", num("1")),
                    "self reference" to replaced(24, "APPROVAL_PERSON_ORGANIZATION", ref(24), ref(11), ref(23)),
                    "both refers to itself" to replaced(22, "PERSON_AND_ORGANIZATION", ref(22), ref(22)),
                    "person of wrong type" to replaced(20, "PRODUCT", text, text, text),
                    "person id is a number" to replaced(20, "PERSON", num("17"), text, text),
                    "person id unset" to replaced(20, "PERSON", Part21Value.Unset, text, text),
                    "last name is a number" to replaced(20, "PERSON", text, num("1"), text),
                    "person too short" to replaced(20, "PERSON", text),
                    "organization name unset" to
                        replaced(21, "ORGANIZATION", Part21Value.Unset, Part21Value.Unset, Part21Value.Unset),
                    "no arguments" to replaced(24, "APPROVAL_PERSON_ORGANIZATION", ref(22), ref(11)),
                )
            for ((name, instances) in broken) {
                withClue(name) {
                    val result = detailed(instances, date(30, 11))
                    val revision = result.of("A")
                    revision.approverState shouldBe ImportedApprovalDetailState.UNREADABLE
                    revision.approver shouldBe null
                    revision.approvalState shouldBe ImportedApprovalState.READ
                    revision.approvalDateState shouldBe ImportedApprovalDetailState.READ
                    result.summary.unrecognised shouldBe 0
                }
            }
            // a broken statement beside a good one is not hidden by it
            val beside =
                good.map {
                    if (it.id ==
                        24
                    ) {
                        simple(44, "APPROVAL_PERSON_ORGANIZATION", ref(22), ref(11))
                    } else {
                        it
                    }
                }
            detailed(good, listOf(beside.last())).of("A").approverState shouldBe
                ImportedApprovalDetailState.UNREADABLE
        }

        "a record without a resolvable approval, or a complex one, is counted".config(timeout = limit) {
            val records =
                mapOf<String, Part21EntityInstance>(
                    "dangling approval" to simple(40, "APPROVAL_DATE_TIME", ref(30), ref(777)),
                    "approval of wrong type" to simple(40, "APPROVAL_DATE_TIME", ref(30), ref(10)),
                    "no arguments" to simple(40, "APPROVAL_PERSON_ORGANIZATION"),
                    "complex" to
                        Part21ComplexInstance(40, listOf(Part21InstancePart("APPROVAL_DATE_TIME", emptyList()))),
                )
            for ((name, record) in records) {
                withClue(name) {
                    val result = detailed(listOf(record))
                    result.summary.unrecognised shouldBe 1
                    result.of("A").approvalDateState shouldBe ImportedApprovalDetailState.NONE
                }
            }
        }

        "a year before 1582 is unreadable, 1582 is read".config(timeout = limit) {
            val old = detailed(date(30, 11, year = "1581", day = "31", month = "12")).of("A")
            old.approvalDateState shouldBe ImportedApprovalDetailState.UNREADABLE
            old.approvalDate shouldBe null
            val first = detailed(date(30, 11, year = "1582", day = "1")).of("A")
            first.approvalDateState shouldBe ImportedApprovalDetailState.READ
            first.approvalDate shouldBe LocalDate.of(1582, 1, 1)
        }

        "a date that is none is unreadable, never guessed".config(timeout = limit) {
            val bad =
                mapOf(
                    "30 February" to date(30, 11, day = "30", month = "2"),
                    "month 13" to date(30, 11, month = "13"),
                    "day 0" to date(30, 11, day = "0"),
                    "month 0" to date(30, 11, month = "0"),
                    "negative" to date(30, 11, day = "-1"),
                    "real" to date(30, 11, year = "2026."),
                    "exponent" to date(30, 11, year = "1E3"),
                    "long lexeme" to date(30, 11, year = "0".repeat(100_000) + "2026"),
                    "int overflow" to date(30, 11, year = "9999999999"),
                    "two digit year" to date(30, 11, year = "26"),
                    "five digit year" to date(30, 11, year = "10000"),
                    "date and time" to date(30, 11, entity = "DATE_AND_TIME"),
                    "local time" to date(30, 11, entity = "LOCAL_TIME"),
                    "plain date" to date(30, 11, entity = "DATE"),
                    "dangling" to date(30, 11).drop(1),
                    "a string" to
                        listOf(
                            simple(30, "CALENDAR_DATE", str("2026"), num("15"), num("1")),
                            date(30, 11).last(),
                        ),
                    "too few arguments" to
                        listOf(simple(30, "CALENDAR_DATE", num("2026")), date(30, 11).last()),
                )
            for ((name, instances) in bad) {
                withClue(name) {
                    val revision = detailed(instances).of("A")
                    revision.approvalDateState shouldBe ImportedApprovalDetailState.UNREADABLE
                    revision.approvalDate shouldBe null
                    revision.status shouldBe RevisionStatus.APPROVED
                }
            }
        }

        "the record limit itself is read, one more makes every detail unreadable, not the status"
            .config(timeout = limit) {
                val max = RevisionReader.MAX_APPROVAL_DETAILS
                val calendar = simple(30, "CALENDAR_DATE", num("2026"), num("15"), num("1"))

                fun records(count: Int): List<Part21EntityInstance> =
                    List(count) { simple(1000 + it, "APPROVAL_DATE_TIME", ref(30), ref(11)) }

                val atLimit = detailed(listOf(calendar), records(max))
                atLimit.summary.detailsTruncated shouldBe false
                atLimit.of("A").approvalDateState shouldBe ImportedApprovalDetailState.READ

                val over =
                    RevisionReader.read(
                        part(1, "A") + part(3, "B") + approval(10, "approved", 2) +
                            approval(50, "approved", 4) + calendar + records(max + 1),
                    )
                over.summary.detailsTruncated shouldBe true
                over.summary.truncated shouldBe false
                for (name in listOf("A", "B")) {
                    withClue(name) {
                        val revision = over.of(name)
                        revision.status shouldBe RevisionStatus.APPROVED
                        revision.approverState shouldBe ImportedApprovalDetailState.UNREADABLE
                        revision.approvalDateState shouldBe ImportedApprovalDetailState.UNREADABLE
                        revision.approvalDate shouldBe null
                    }
                }
            }

        "a truncated assignment list makes the details unreadable".config(timeout = limit) {
            val over = IntArray(RevisionReader.MAX_ITEMS_PER_ASSIGNMENT + 1) { 2 }
            val revision =
                detailed(approval(50, "approved", *over), approver(20, 11), date(30, 11)).of("A")
            revision.approverState shouldBe ImportedApprovalDetailState.UNREADABLE
            revision.approvalDateState shouldBe ImportedApprovalDetailState.UNREADABLE
        }

        "a truncated assignment list hides only details for which records exist".config(timeout = limit) {
            val over = IntArray(RevisionReader.MAX_ITEMS_PER_ASSIGNMENT + 1) { 2 }
            // with and without a readable assignment besides the skipped one
            for (approved in listOf(true, false)) {
                fun cut(vararg records: List<Part21EntityInstance>): RevisionRead {
                    val readable = if (approved) approval(10, "approved", 2) else emptyList()
                    return RevisionReader.read(
                        part(1, "A") + readable + approval(50, "approved", *over) + records.toList().flatten(),
                    )
                }
                // the records name an approval that exists in the file
                val target = if (approved) 11 else 51
                withClue("approved=$approved") {
                    val none = cut()
                    none.summary.truncated shouldBe true
                    none.of("A").approverState shouldBe ImportedApprovalDetailState.NONE
                    none.of("A").approvalDateState shouldBe ImportedApprovalDetailState.NONE

                    val whoOnly = cut(approver(20, target)).of("A")
                    whoOnly.approverState shouldBe ImportedApprovalDetailState.UNREADABLE
                    whoOnly.approvalDateState shouldBe ImportedApprovalDetailState.NONE

                    val whenOnly = cut(date(30, target)).of("A")
                    whenOnly.approverState shouldBe ImportedApprovalDetailState.NONE
                    whenOnly.approvalDateState shouldBe ImportedApprovalDetailState.UNREADABLE
                }
            }
        }

        "long shared approver texts are shortened and stay cheap, empty ones become null".config(timeout = limit) {
            val long = "x".repeat(100_000)
            val shared = approver(20, 11, id = long, last = long, first = long, organization = long, role = long)
            val records =
                List(5_000) { simple(1000 + it, "APPROVAL_PERSON_ORGANIZATION", ref(22), ref(11), ref(23)) }
            val read = detailed(shared, records).of("A").approver!!
            read.personId!!.length shouldBe RevisionReader.MAX_PERSON_ID_CHARS
            read.lastName!!.length shouldBe RevisionReader.MAX_NAME_CHARS
            read.firstName!!.length shouldBe RevisionReader.MAX_NAME_CHARS
            read.organization!!.length shouldBe RevisionReader.MAX_NAME_CHARS
            read.role!!.length shouldBe RevisionReader.MAX_ROLE_CHARS

            val empty = detailed(approver(20, 11, id = "", last = "", role = "")).of("A").approver!!
            empty.personId shouldBe null
            empty.lastName shouldBe null
            empty.role shouldBe null
            detailed(approver(20, 11, id = "", last = "", first = "", organization = ""))
                .of("A")
                .approverState shouldBe ImportedApprovalDetailState.UNREADABLE
        }

        "control, format, bidi and surrogate characters never come out of an approver".config(timeout = limit) {
            val bad = "a\u001b[31m\u202eb\u2028c\u0007\ud800"
            val read =
                detailed(approver(20, 11, id = bad, last = bad, first = bad, organization = bad, role = bad))
                    .of("A")
                    .approver!!
            for (text in listOf(read.personId!!, read.lastName!!, read.firstName!!, read.organization!!, read.role!!)) {
                text.none { it.isISOControl() || it == '\u202e' || it == '\u2028' } shouldBe true
                text.last().isHighSurrogate() shouldBe false
            }
        }

        "the deadline is checked while the records are read".config(timeout = limit) {
            val records = List(1_000) { simple(1000 + it, "APPROVAL_DATE_TIME", ref(1), ref(2)) }
            var checks = 0
            shouldThrow<StepImporter.LimitExceeded> {
                RevisionReader.read(records) {
                    if (++checks > 5) throw StepImporter.LimitExceeded("late")
                }
            }
        }

        "a sequence is read newest first whatever the order of the instances and of the ids"
            .config(timeout = limit) {
                val instances = history()
                for (order in listOf(instances, instances.reversed(), instances.shuffled(java.util.Random(7)))) {
                    val result = read(order)
                    result.sequence().state shouldBe ImportedSequenceState.READ
                    result.earlierIds() shouldBe listOf("Z", "M")
                    result.sequence().laterStated shouldBe false
                    result.of("A").id shouldBe "A"
                    result.sequence().earlier.all { it.sequence.state == ImportedSequenceState.NONE } shouldBe true
                    result.summary.unassigned shouldBe 0
                    result.summary.status shouldBe RevisionReadStatus.READ
                    result.summary.relationshipsUnrecognised shouldBe 0
                    result.summary.relationshipsNotEvaluated shouldBe 0
                }
            }

        "of several formations only the one a definition points to is current".config(timeout = limit) {
            val two = part(1, "A") + formation(3, "C")
            val one =
                read(two, listOf(definition(5, 2), definition(6, 2, "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS")))
            one.of("A").id shouldBe "B"
            one.summary.unassigned shouldBe 1
            read(two).byProductName.keys.shouldBeEmpty()
            read(two, listOf(definition(5, 2), definition(6, 3))).byProductName.keys.shouldBeEmpty()
            val complex =
                Part21ComplexInstance(
                    6,
                    listOf(
                        Part21InstancePart("CHARACTERIZED_OBJECT", emptyList()),
                        Part21InstancePart(
                            "PRODUCT_DEFINITION",
                            listOf(str("d"), Part21Value.Unset, ref(3), ref(99)),
                        ),
                    ),
                )
            read(two, listOf(definition(5, 2), complex)).byProductName.keys.shouldBeEmpty()
        }

        "a chain without a current formation is neither assigned nor ordered".config(timeout = limit) {
            val result = read(history().filter { it.id != 5 })
            result.byProductName.keys.shouldBeEmpty()
            result.byFormation.values.all { it.sequence.state == ImportedSequenceState.NONE } shouldBe true
            result.summary.unassigned shouldBe 3
        }

        "cycles and broken predecessors are invalid".config(timeout = limit) {
            val base = part(1, "A") + definition(5, 2) + formation(3, "Z") + formation(4, "M")
            val other = listOf(simple(20, "PRODUCT", str("o"), str("O")), formation(21, "Q", product = 20))
            val complex =
                Part21ComplexInstance(
                    10,
                    listOf(
                        Part21InstancePart(
                            "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP",
                            listOf(str("1"), str("sequence"), str(""), ref(3), ref(2)),
                        ),
                        Part21InstancePart("OTHER", emptyList()),
                    ),
                )
            val cases =
                mapOf<String, Pair<List<Part21EntityInstance>, Int>>(
                    "self" to (listOf(sequence(10, 2, 2)) to 1),
                    "two cycle" to (listOf(sequence(10, 3, 2), sequence(11, 2, 3)) to 0),
                    "three cycle" to (listOf(sequence(10, 3, 2), sequence(11, 4, 3), sequence(12, 2, 4)) to 0),
                    "foreign formation" to (other + sequence(10, 21, 2) to 1),
                    "dangling" to (listOf(sequence(10, 777, 2)) to 1),
                    "wrong type" to (listOf(sequence(10, 1, 2)) to 1),
                    "complex" to (listOf(complex) to 1),
                    "name is no text" to (listOf(sequence(10, 3, 2, name = num("1"))) to 1),
                    "broken stays broken" to (listOf(sequence(10, 777, 2), sequence(11, 3, 2)) to 1),
                )
            for ((name, case) in cases) {
                withClue(name) {
                    val result = read(base, case.first)
                    result.sequence().state shouldBe ImportedSequenceState.INVALID
                    result.sequence().earlier.shouldBeEmpty()
                    result.summary.relationshipsUnrecognised shouldBe case.second
                }
            }
        }

        "a relationship that cannot be followed to a formation states nothing".config(timeout = limit) {
            val base = part(1, "A") + definition(5, 2) + formation(3, "Z")
            val short = simple(10, "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP", str("1"), str("sequence"))
            val result = read(base, listOf(short))
            result.summary.relationshipsUnrecognised shouldBe 1
            result.sequence().state shouldBe ImportedSequenceState.NONE
            val named = read(base, listOf(sequence(10, 3, 2, name = str("derived from"))))
            named.summary.relationshipsNotEvaluated shouldBe 1
            named.summary.relationshipsUnrecognised shouldBe 0
            named.sequence().state shouldBe ImportedSequenceState.NONE
            named.summary.unassigned shouldBe 1
            // trimmed and in any case, but a long text is not copied and is not the name
            read(base, listOf(sequence(10, 3, 2, name = str(" Sequence ")))).earlierIds() shouldBe listOf("Z")
            val long = str("sequence" + " ".repeat(100_000))
            read(base, listOf(sequence(10, 3, 2, name = long))).summary.relationshipsNotEvaluated shouldBe 1
        }

        "a repeated relationship is harmless, two different predecessors are ambiguous".config(timeout = limit) {
            val base = part(1, "A") + definition(5, 2) + formation(3, "Z") + formation(4, "M")
            read(base, listOf(sequence(10, 3, 2), sequence(11, 3, 2))).earlierIds() shouldBe listOf("Z")
            val two = read(base, listOf(sequence(10, 3, 2), sequence(11, 4, 2), sequence(12, 3, 2)))
            two.sequence().state shouldBe ImportedSequenceState.AMBIGUOUS
            two.sequence().earlier.shouldBeEmpty()
            two.summary.unassigned shouldBe 2
        }

        "a later revision is told".config(timeout = limit) {
            val result = read(history().map { if (it.id == 5) definition(5, 3) else it })
            result.of("A").id shouldBe "Z"
            result.earlierIds() shouldBe listOf("M")
            result.sequence().laterStated shouldBe true
            result.summary.unassigned shouldBe 1
        }

        "an approval of an earlier revision does not touch the current one".config(timeout = limit) {
            val result = read(history(), approval(30, "approved", 3))
            result.of("A").approvalState shouldBe ImportedApprovalState.NONE
            result
                .sequence()
                .earlier
                .first()
                .status shouldBe RevisionStatus.APPROVED
        }

        "a chain of 256 earlier revisions is read, one more is unreadable".config(timeout = limit) {
            fun chain(length: Int): List<Part21EntityInstance> =
                part(1, "A") + definition(5, 2) +
                    List(length) { formation(1000 + it, "r$it") } +
                    List(length) { sequence(5000 + it, 1000 + it, if (it == 0) 2 else 999 + it) }
            val max = RevisionReader.MAX_SEQUENCE
            read(chain(max)).sequence().earlier.size shouldBe max
            val over = read(chain(max + 1))
            over.sequence().state shouldBe ImportedSequenceState.UNREADABLE
            over.sequence().earlier.shouldBeEmpty()
        }

        "beyond the relationship limit every sequence is unreadable".config(timeout = limit) {
            val max = RevisionReader.MAX_RELATIONSHIPS
            val base = part(1, "A") + definition(5, 2) + formation(3, "Z")

            fun many(count: Int) = List(count) { sequence(1000 + it, 3, 2) }
            val atLimit = read(base, many(max))
            atLimit.summary.sequenceTruncated shouldBe false
            atLimit.earlierIds() shouldBe listOf("Z")
            val over = read(base, many(max + 1))
            over.summary.sequenceTruncated shouldBe true
            over.sequence().state shouldBe ImportedSequenceState.UNREADABLE
            over.sequence().earlier.shouldBeEmpty()
            // a revision whose relationship was never read is not "none" either
            read(base, part(10, "B"), many(max + 1)).sequence("B").state shouldBe ImportedSequenceState.UNREADABLE
        }

        "long texts shared by many earlier revisions are shortened".config(timeout = limit) {
            val long = str("x".repeat(100_000))
            val length = RevisionReader.MAX_SEQUENCE
            val chain =
                part(1, "A") + definition(5, 2) +
                    List(length) { simple(1000 + it, "PRODUCT_DEFINITION_FORMATION", long, long, ref(1)) } +
                    List(length) { sequence(5000 + it, 1000 + it, if (it == 0) 2 else 999 + it) }
            val earlier = read(chain).sequence().earlier
            earlier.size shouldBe length
            earlier.all { it.id!!.length == RevisionReader.MAX_ID_CHARS } shouldBe true
            earlier.all { it.description!!.length == RevisionReader.MAX_DESCRIPTION_CHARS } shouldBe true
        }

        "the deadline is checked while relationships are read".config(timeout = limit) {
            val records = List(1_000) { sequence(1000 + it, 1, 2) }
            var checks = 0
            shouldThrow<StepImporter.LimitExceeded> {
                RevisionReader.read(records) {
                    if (++checks > 5) throw StepImporter.LimitExceeded("late")
                }
            }
        }
    })
