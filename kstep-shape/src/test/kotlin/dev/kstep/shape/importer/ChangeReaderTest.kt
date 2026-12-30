package dev.kstep.shape.importer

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
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

private val limit = 120.seconds

private val unset = Part21Value.Unset

private fun product(
    id: Int,
    productId: String = "P$id",
) = simple(id, "PRODUCT", str(productId), str("n"), unset, unset)

private fun formation(
    id: Int,
    product: Int,
    revision: String = "B",
) = simple(id, "PRODUCT_DEFINITION_FORMATION", str(revision), unset, ref(product))

private fun request(
    id: Int,
    requestId: String = "CR-1",
    version: Part21Value = str(""),
    purpose: Part21Value = str("unspecified"),
    description: Part21Value = str("d"),
) = simple(id, "VERSIONED_ACTION_REQUEST", str(requestId), version, purpose, description)

private fun change(
    id: Int,
    request: Int,
    vararg formations: Int,
) = simple(id, "CHANGE_REQUEST", ref(request), listOfRefs(*formations))

private fun directive(
    id: Int,
    vararg requests: Int,
    orderId: String = "CO-1",
) = simple(id, "ACTION_DIRECTIVE", str(orderId), unset, str("a"), str("c"), listOfRefs(*requests))

private fun person(
    id: Int,
    last: String = "Last",
) = simple(id, "PERSON", str("p1"), str(last), unset, unset, unset, unset)

private fun organization(id: Int) = simple(id, "ORGANIZATION", unset, str("Org"), unset)

private fun pair(
    id: Int,
    person: Int,
    organization: Int,
) = simple(id, "PERSON_AND_ORGANIZATION", ref(person), ref(organization))

private fun role(
    id: Int,
    name: String = "initiator",
) = simple(id, "PERSON_AND_ORGANIZATION_ROLE", str(name))

private fun assignment(
    id: Int,
    pair: Int,
    role: Int,
    vararg items: Int,
    entity: String = "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT",
) = simple(id, entity, ref(pair), ref(role), listOfRefs(*items))

private fun complex(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

// product 1, formation 2; request 3 with CHANGE_REQUEST 4; person 10, organization 11, pair 12, role 13
private fun base(): List<Part21EntityInstance> = listOf(product(1), formation(2, 1), request(3), change(4, 3, 2))

private fun people(): List<Part21EntityInstance> = listOf(person(10), organization(11), pair(12, 10, 11), role(13))

private fun read(vararg more: Part21EntityInstance) = ChangeReader.read(base() + more.toList())

class ChangeReaderTest :
    StringSpec({
        "the written shape is read, in any order of the file".config(timeout = limit) {
            val all = base() + people() + assignment(14, 12, 13, 4) + directive(15, 3)
            for (instances in listOf(all, all.reversed())) {
                val read = ChangeReader.read(instances)
                read.summary.status shouldBe ChangeReadStatus.READ
                read.summary.unrecognised shouldBe 0
                read.summary.notEvaluated shouldBe 0
                read.summary.truncated shouldBe false
                val request = read.summary.requests.single()
                request.id shouldBe "CR-1"
                request.version shouldBe null
                request.purpose shouldBe null
                request.description shouldBe "d"
                request.revisions.map { it.productId to it.revision } shouldBe listOf("P1" to "B")
                request.requesterState shouldBe ImportedApprovalDetailState.READ
                request.requester!!.lastName shouldBe "Last"
                request.requester!!.firstName shouldBe null
                request.requester!!.organization shouldBe "Org"
                request.requester!!.toString() shouldNotContain "Last"
                read.summary.orders
                    .single()
                    .requests shouldBe listOf("CR-1")
                read.requestInstances shouldBe listOf(3)
                read.requestFormations shouldBe listOf(listOf(2))
                read.orderRequestInstances shouldBe listOf(listOf(3))
            }
        }

        "a stated version and purpose come through, empty and unset do not".config(timeout = limit) {
            val stated = ChangeReader.read(listOf(request(3, version = str("2"), purpose = str("why"))))
            stated.summary.requests
                .single()
                .version shouldBe "2"
            stated.summary.requests
                .single()
                .purpose shouldBe "why"
            val none = ChangeReader.read(listOf(request(3, version = unset, purpose = str(""), description = unset)))
            val only = none.summary.requests.single()
            only.version shouldBe null
            only.purpose shouldBe null
            only.description shouldBe null
            only.revisions.shouldBeEmpty()
        }

        "broken shapes are counted, never read".config(timeout = limit) {
            val unrecognised =
                mapOf(
                    "arity" to simple(20, "VERSIONED_ACTION_REQUEST", str("x"), str(""), str("p")),
                    "id type" to simple(20, "VERSIONED_ACTION_REQUEST", ref(1), str(""), str("p"), unset),
                    "purpose unset" to request(20, "x", purpose = unset),
                    "change to nothing" to change(20, 99, 2),
                    "change to a formation" to change(20, 2, 2),
                    "change to itself" to change(20, 20, 2),
                    "change without items" to simple(20, "CHANGE_REQUEST", ref(3), listOfRefs()),
                    "change item not a list" to simple(20, "CHANGE_REQUEST", ref(3), ref(2)),
                    "item missing" to change(20, 3, 99),
                    "item is a product" to change(20, 3, 1),
                    "directive arity" to simple(20, "ACTION_DIRECTIVE", str("o"), unset, str("a"), str("c")),
                    "directive empty" to directive(20),
                    "directive request missing" to directive(20, 99),
                    "directive analysis unset" to
                        simple(20, "ACTION_DIRECTIVE", str("o"), unset, unset, str("c"), listOfRefs(3)),
                )
            for ((name, instance) in unrecognised) {
                withClue(name) {
                    val summary = read(instance).summary
                    summary.unrecognised shouldBe 1
                    summary.requests
                        .single()
                        .revisions.size shouldBe 1
                }
            }
            read(directive(20, 3, 99))
                .summary.orders
                .single()
                .requests shouldBe listOf("CR-1")
        }

        "several change requests of one request are merged, a formation once".config(timeout = limit) {
            val read = read(product(20), formation(21, 20, ""), change(22, 3, 21, 2), change(23, 3, 2))
            read.summary.requests
                .single()
                .revisions
                .map { it.productId to it.revision } shouldBe listOf("P1" to "B", "P20" to null)
            val placeholder =
                ChangeReader.read(
                    listOf(product(1), formation(2, 1, "P1-F"), request(3), change(4, 3, 2)),
                )
            placeholder.summary.requests
                .single()
                .revisions
                .single()
                .revision shouldBe null
        }

        "two requesters are ambiguous, the same one twice is not, a broken one is unreadable".config(timeout = limit) {
            val other = listOf(person(20, "Else"), pair(21, 20, 11), assignment(22, 21, 13, 4))
            val first = people() + assignment(14, 12, 13, 4)
            val same = read(*(first + assignment(15, 12, 13, 4)).toTypedArray()).summary.requests.single()
            same.requesterState shouldBe ImportedApprovalDetailState.READ
            val two = read(*(first + other).toTypedArray()).summary.requests.single()
            two.requesterState shouldBe ImportedApprovalDetailState.AMBIGUOUS
            two.requester shouldBe null
            for (broken in listOf(assignment(15, 99, 13, 4), assignment(15, 12, 99, 4))) {
                for (instances in listOf(first + broken, people() + broken + assignment(14, 12, 13, 4))) {
                    val found = read(*instances.toTypedArray()).summary.requests.single()
                    found.requesterState shouldBe ImportedApprovalDetailState.UNREADABLE
                    found.requester shouldBe null
                }
            }
        }

        "other roles and the applied form are counted, unrelated assignments are not".config(timeout = limit) {
            val cases =
                mapOf(
                    "other role" to assignment(20, 12, 21, 4),
                    "applied on the request" to
                        assignment(20, 12, 13, 3, entity = "APPLIED_PERSON_AND_ORGANIZATION_ASSIGNMENT"),
                    "applied on the change" to
                        assignment(20, 12, 13, 4, entity = "APPLIED_PERSON_AND_ORGANIZATION_ASSIGNMENT"),
                    "design on the request" to assignment(20, 12, 13, 3),
                    "complex" to
                        complex(
                            20,
                            "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT" to listOf(listOfRefs(4)),
                            "PERSON_AND_ORGANIZATION_ASSIGNMENT" to listOf(ref(12), ref(13)),
                        ),
                )
            for ((name, instance) in cases) {
                withClue(name) {
                    val summary = read(*(people() + role(21, "approver") + instance).toTypedArray()).summary
                    summary.notEvaluated shouldBe 1
                    summary.requests
                        .single()
                        .requesterState shouldBe ImportedApprovalDetailState.NONE
                }
            }
            val unrelated = read(*(people() + assignment(20, 12, 13, 1)).toTypedArray()).summary
            unrelated.notEvaluated shouldBe 0
            ChangeReader.read(people() + assignment(20, 12, 13, 1)).summary.status shouldBe ChangeReadStatus.NONE
        }

        "complex and related entities are not evaluated".config(timeout = limit) {
            val names =
                listOf(
                    "APPLIED_ACTION_REQUEST_ASSIGNMENT",
                    "ACTION_REQUEST_STATUS",
                    "ACTION_REQUEST_SOLUTION",
                    "START_REQUEST",
                    "START_WORK",
                    "CHANGE",
                    "DIRECTED_ACTION",
                    "VERSIONED_ACTION_REQUEST_RELATIONSHIP",
                    "ACTION_DIRECTIVE_RELATIONSHIP",
                )
            for (name in names) {
                withClue(name) { read(simple(20, name, ref(3))).summary.notEvaluated shouldBe 1 }
            }
            for (name in listOf("VERSIONED_ACTION_REQUEST", "CHANGE_REQUEST", "ACTION_DIRECTIVE")) {
                withClue(name) {
                    val summary = read(complex(20, name to listOf(ref(3)), "OTHER" to emptyList())).summary
                    summary.notEvaluated shouldBe 1
                }
            }
            // a reference to a complex instance
            val item = read(complex(20, "X" to emptyList(), "Y" to emptyList()), change(21, 3, 20)).summary
            item.notEvaluated shouldBe 1
        }

        "long, bidi and surrogate texts are cut and cleaned".config(timeout = limit) {
            val long = "a".repeat(100_000)
            val summary =
                ChangeReader
                    .read(listOf(request(3, "x\u202ey", description = str(long)), directive(4, 3, orderId = long)))
                    .summary
            summary.requests
                .single()
                .id shouldNotContain "\u202e"
            summary.requests
                .single()
                .description!!
                .length shouldBe 256
            summary.orders
                .single()
                .id.length shouldBe 64
            val surrogate = ChangeReader.read(listOf(request(3, "a".repeat(63) + "\ud83d\ude00")))
            surrogate.summary.requests
                .single()
                .id shouldBe "a".repeat(63)
        }

        "limits truncate".config(timeout = limit) {
            val requests = (1..ChangeReader.MAX_REQUESTS + 1).map { request(100 + it, "CR-$it") }
            ChangeReader.read(requests.dropLast(1)).summary.truncated shouldBe false
            val over = ChangeReader.read(requests).summary
            over.truncated shouldBe true
            over.requests.size shouldBe ChangeReader.MAX_REQUESTS

            val orders = (1..ChangeReader.MAX_ORDERS + 1).map { directive(5000 + it, 3, orderId = "O$it") }
            read(*orders.dropLast(1).toTypedArray()).summary.truncated shouldBe false
            read(*orders.toTypedArray()).summary.truncated shouldBe true

            val formations = (1..ChangeReader.MAX_REVISIONS_PER_REQUEST + 1).map { formation(10_000 + it, 1) }
            val ids = formations.map { it.id }.toIntArray()
            val many = ChangeReader.read(listOf(product(1), request(3), change(4, 3, *ids)) + formations).summary
            many.truncated shouldBe true
            many.requests
                .single()
                .revisions.size shouldBe ChangeReader.MAX_REVISIONS_PER_REQUEST

            val statuses = (1..ChangeReader.MAX_INSTANCES + 1).map { simple(100 + it, "ACTION_REQUEST_STATUS") }
            ChangeReader.read(statuses).summary.truncated shouldBe true
        }

        "too many person assignments make every requester unreadable".config(timeout = limit) {
            val unrelated =
                (1..ChangeReader.MAX_PERSON_ASSIGNMENTS).map { assignment(1000 + it, 12, 13, 1) }
            val summary =
                ChangeReader.read(base() + people() + assignment(14, 12, 13, 4) + unrelated).summary
            summary.truncated shouldBe true
            summary.requests
                .single()
                .requesterState shouldBe ImportedApprovalDetailState.UNREADABLE
            summary.requests
                .single()
                .requester shouldBe null
        }

        "very long lists are walked with the deadline".config(timeout = limit) {
            val ids = IntArray(100_000) { 2 }
            var checks = 0
            val read =
                ChangeReader.read(base() + change(20, 3, *ids) + directive(21, *IntArray(100_000) { 3 })) {
                    checks++
                }
            read.summary.orders
                .single()
                .requests shouldBe listOf("CR-1")
            (checks > 500) shouldBe true
            shouldThrow<StepImporter.LimitExceeded> {
                ChangeReader.read(base()) { throw StepImporter.LimitExceeded("late") }
            }
        }

        "not read holds no file text".config(timeout = limit) {
            val summary = ChangeReader.notRead("why").summary
            summary.status shouldBe ChangeReadStatus.NOT_READ
            summary.requests.shouldBeEmpty()
        }
    })
