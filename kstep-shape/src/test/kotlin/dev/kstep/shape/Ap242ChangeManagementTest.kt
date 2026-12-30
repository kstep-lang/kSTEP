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
import io.kotest.matchers.string.shouldContain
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

private fun str(text: String) = Part21Value.Str(text)

private fun ref(id: Int) = Part21Value.Ref(id)

private fun list(vararg ids: Int) = Part21Value.ListValue(ids.map { ref(it) })

private val unset = Part21Value.Unset

private val secret = ChangeRequester("Zq7-person", "Zq7-org", "Zq7-last")

private fun request(
    revisions: List<ProductDefinition>,
    id: String = "CR-1",
    description: String = "wider flange",
    requester: ChangeRequester? = null,
) = ChangeRequest(id, description, revisions, requester)

private fun refused(
    requests: List<ChangeRequest>,
    orders: List<ChangeOrder> = emptyList(),
): String = shouldThrow<ShapeExportException> { Ap242ChangeManagement.check(requests, orders) }.message!!

class Ap242ChangeManagementTest :
    StringSpec({
        "exact arguments and order, version is an empty text, persons are shared".config(timeout = limit) {
            val a = definitionOf("A")
            val b = definitionOf("B")
            val who = ChangeRequester("p1", "Org", "Last")
            val other = ChangeRequester("p1", "Org", firstName = "First")
            val first = request(listOf(a, b), requester = who)
            val second = request(listOf(b), "CR-2", "second", ChangeRequester("p1", "Org", "Last"))
            val third = request(listOf(a), "CR-3", "third", other)
            val orders = listOf(ChangeOrder("CO-1", listOf(first, third)), ChangeOrder("CO-2", listOf(second), "d"))
            val requests = listOf(first, second, third)
            Ap242ChangeManagement.check(requests, orders)
            val block =
                Ap242ChangeManagement.build(requests, orders, 100) { if (it === a.formation) 11 else 12 }
            block.map { it.id } shouldBe (100 until 100 + block.size).toList()
            val unspecified = str("unspecified")
            block.map { it.entityName to it.args } shouldBe
                listOf(
                    "VERSIONED_ACTION_REQUEST" to listOf(str("CR-1"), str(""), unspecified, str("wider flange")),
                    "CHANGE_REQUEST" to listOf(ref(100), list(11, 12)),
                    "VERSIONED_ACTION_REQUEST" to listOf(str("CR-2"), str(""), unspecified, str("second")),
                    "CHANGE_REQUEST" to listOf(ref(102), list(12)),
                    "VERSIONED_ACTION_REQUEST" to listOf(str("CR-3"), str(""), unspecified, str("third")),
                    "CHANGE_REQUEST" to listOf(ref(104), list(11)),
                    "PERSON" to listOf(str("p1"), str("Last"), unset, unset, unset, unset),
                    "ORGANIZATION" to listOf(unset, str("Org"), unset),
                    "PERSON_AND_ORGANIZATION" to listOf(ref(106), ref(107)),
                    "PERSON_AND_ORGANIZATION_ROLE" to listOf(str("initiator")),
                    "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT" to listOf(ref(108), ref(109), list(101)),
                    "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT" to listOf(ref(108), ref(109), list(103)),
                    "PERSON" to listOf(str("p1"), unset, str("First"), unset, unset, unset),
                    "PERSON_AND_ORGANIZATION" to listOf(ref(112), ref(107)),
                    "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT" to listOf(ref(113), ref(109), list(105)),
                    "ACTION_DIRECTIVE" to listOf(str("CO-1"), unset, unspecified, unspecified, list(100, 104)),
                    "ACTION_DIRECTIVE" to listOf(str("CO-2"), str("d"), unspecified, unspecified, list(102)),
                )
        }

        "no requests, no block".config(timeout = limit) {
            Ap242ChangeManagement.build(emptyList(), emptyList(), 1) { 1 }.shouldBeEmpty()
        }

        "bad texts, lists and references are refused without a value".config(timeout = limit) {
            val a = definitionOf("A")
            val good = request(listOf(a))
            val cases: Map<String, () -> String> =
                mapOf(
                    "blank id" to { refused(listOf(request(listOf(a), id = " "))) },
                    "long id" to { refused(listOf(request(listOf(a), id = "x".repeat(65)))) },
                    "long description" to { refused(listOf(request(listOf(a), description = "x".repeat(257)))) },
                    "control description" to { refused(listOf(request(listOf(a), description = "Zq7\u0007"))) },
                    "surrogate" to { refused(listOf(request(listOf(a), description = "Zq7\ud800"))) },
                    "repeated id" to { refused(listOf(good, request(listOf(a)))) },
                    "no revision" to { refused(listOf(request(emptyList()))) },
                    "revision twice" to { refused(listOf(request(listOf(a, a)))) },
                    "nameless requester" to {
                        refused(listOf(request(listOf(a), requester = ChangeRequester("Zq7", "Zq7"))))
                    },
                    "bad requester" to {
                        refused(listOf(request(listOf(a), requester = ChangeRequester("Zq7\u202e", "o", "l"))))
                    },
                    "long requester id" to {
                        refused(listOf(request(listOf(a), requester = ChangeRequester("x".repeat(65), "o", "l"))))
                    },
                    "long organization" to {
                        refused(listOf(request(listOf(a), requester = ChangeRequester("p", "x".repeat(129), "l"))))
                    },
                    "no request in order" to { refused(listOf(good), listOf(ChangeOrder("CO", emptyList()))) },
                    "foreign request" to {
                        refused(listOf(good), listOf(ChangeOrder("CO", listOf(request(listOf(a))))))
                    },
                    "request twice" to { refused(listOf(good), listOf(ChangeOrder("CO", listOf(good, good)))) },
                    "repeated order id" to {
                        val order = ChangeOrder("CO", listOf(good))
                        refused(listOf(good), listOf(order, order))
                    },
                    "blank order description" to {
                        refused(listOf(good), listOf(ChangeOrder("CO", listOf(good), "")))
                    },
                )
            for ((name, message) in cases) {
                withClue(name) { message() shouldNotContain "Zq7" }
            }
        }

        "limits hold at N and refuse N+1".config(timeout = limit) {
            val a = definitionOf("A")
            val many = (1..ChangeRequest.MAX_REQUESTS + 1).map { request(listOf(a), "CR-$it") }
            Ap242ChangeManagement.check(many.dropLast(1), emptyList())
            refused(many) shouldContain "more than 1000 change requests"

            val definitions = (1..ChangeRequest.MAX_REVISIONS_PER_REQUEST + 1).map { definitionOf("P$it") }
            Ap242ChangeManagement.check(listOf(request(definitions.dropLast(1))), emptyList())
            refused(listOf(request(definitions))) shouldContain "1000 revisions"

            val full = definitions.dropLast(1)
            val thirty = (1..30).map { request(full, "CR-$it") }
            Ap242ChangeManagement.check(thirty, emptyList())
            refused(thirty + request(listOf(a), "one more")) shouldContain "30000 revisions"

            val requests = many.dropLast(1)
            Ap242ChangeManagement.check(requests, listOf(ChangeOrder("CO", requests)))
            val orders = (1..ChangeOrder.MAX_ORDERS + 1).map { ChangeOrder("CO-$it", listOf(requests[0])) }
            Ap242ChangeManagement.check(requests, orders.dropLast(1))
            refused(requests, orders) shouldContain "1000 change orders"

            val big = (1..30).map { ChangeOrder("CO-$it", requests) }
            Ap242ChangeManagement.check(requests, big)
            refused(requests, big + ChangeOrder("x", listOf(requests[0]))) shouldContain "30000 requests"
        }

        "an id overflow is refused".config(timeout = limit) {
            val a = definitionOf("A")
            shouldThrow<ShapeExportException> {
                Ap242ChangeManagement.build(listOf(request(listOf(a))), emptyList(), Int.MAX_VALUE) { 1 }
            }
        }

        "toString never shows personal data".config(timeout = limit) {
            secret.toString() shouldNotContain "Zq7"
        }
    })
