package dev.kstep.shape.importer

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

private fun definition(
    id: Int,
    formation: Int,
) = simple(id, "PRODUCT_DEFINITION", str("d"), unset, ref(formation), unset)

private fun context(id: Int) = simple(id, "PRODUCT_CONCEPT_CONTEXT", str("unspecified"), unset, str("industrial"))

private fun concept(
    id: Int,
    context: Int = 1,
) = simple(id, "PRODUCT_CONCEPT", str("PC"), str("Family"), unset, ref(context))

private fun item(
    id: Int,
    concept: Int = 2,
    itemId: String = "CI",
) = simple(id, "CONFIGURATION_ITEM", str(itemId), str("Variant"), unset, ref(concept), unset)

private fun design(
    id: Int,
    item: Int,
    target: Int,
) = simple(id, "CONFIGURATION_DESIGN", ref(item), ref(target))

private fun base(): List<Part21EntityInstance> =
    listOf(context(1), concept(2), item(3), product(4), formation(5, 4), definition(6, 5))

private fun read(vararg more: Part21EntityInstance) = ConfigurationReader.read(base() + more.toList())

class ConfigurationReaderTest :
    StringSpec({
        "the written shape is read, design through formation or definition once".config(timeout = limit) {
            val read = read(design(7, 3, 5), design(8, 3, 6), design(9, 3, 5))
            read.summary.status shouldBe ConfigurationReadStatus.READ
            read.summary.unrecognised shouldBe 0
            read.summary.notEvaluated shouldBe 0
            val item = read.summary.items.single()
            item.id shouldBe "CI"
            item.concept!!.marketSegment shouldBe "industrial"
            item.designs.map { it.productId to it.revision } shouldBe listOf("P4" to "B")
            read.designFormations shouldBe listOf(listOf(5))
        }

        "an empty or placeholder revision id is no revision".config(timeout = limit) {
            for (revision in listOf("", "P4-F")) {
                val read =
                    ConfigurationReader.read(
                        listOf(context(1), concept(2), item(3), product(4), formation(5, 4, revision), design(7, 3, 5)),
                    )
                read.summary.items
                    .single()
                    .designs
                    .single()
                    .revision shouldBe null
            }
        }

        "a file without any of the four entities gives NONE".config(timeout = limit) {
            val read = ConfigurationReader.read(listOf(product(4), formation(5, 4)))
            read.summary.status shouldBe ConfigurationReadStatus.NONE
            read.summary.items.shouldBeEmpty()
        }

        "broken references and arities are counted and never invent data".config(timeout = limit) {
            data class Case(
                val instances: List<Part21EntityInstance>,
                val unrecognised: Int,
                val items: Int,
                val designs: Int,
            )
            val good = listOf(context(1), concept(2), item(3), product(4), formation(5, 4))
            val noItem = listOf(context(1), concept(2), product(4), formation(5, 4))
            val cases =
                mapOf(
                    "design dangling" to Case(good + design(7, 3, 99), 1, 1, 0),
                    "design self" to Case(good + design(7, 3, 7), 1, 1, 0),
                    "design on a product" to Case(good + design(7, 3, 4), 1, 1, 0),
                    "design arity" to Case(good + simple(7, "CONFIGURATION_DESIGN", ref(3)), 1, 1, 0),
                    "design item is product" to Case(good + design(7, 4, 5), 1, 1, 0),
                    "design item dangling" to Case(good + design(7, 99, 5), 1, 1, 0),
                    "formation without product" to
                        Case(listOf(context(1), concept(2), item(3), formation(5, 99), design(7, 3, 5)), 1, 1, 0),
                    "item arity" to
                        Case(noItem + simple(3, "CONFIGURATION_ITEM", str("a")) + design(7, 3, 5), 1, 0, 0),
                    "item id type" to
                        Case(
                            noItem + simple(3, "CONFIGURATION_ITEM", ref(4), str("n"), unset, ref(2), unset),
                            1,
                            0,
                            0,
                        ),
                    "item purpose type" to
                        Case(
                            noItem + simple(3, "CONFIGURATION_ITEM", str("a"), str("n"), unset, ref(2), ref(4)),
                            1,
                            0,
                            0,
                        ),
                    "concept dangling" to Case(noItem + item(3, concept = 99), 1, 1, 0),
                    "concept self" to Case(noItem + item(3, concept = 3), 1, 1, 0),
                    "concept wrong type" to Case(noItem + item(3, concept = 4), 1, 1, 0),
                )
            for ((name, case) in cases) {
                withClue(name) {
                    val read = ConfigurationReader.read(case.instances)
                    read.summary.unrecognised shouldBe case.unrecognised
                    read.summary.items.size shouldBe case.items
                    read.summary.items.sumOf { it.designs.size } shouldBe case.designs
                }
            }
            ConfigurationReader
                .read(noItem + item(3, concept = 4))
                .summary.items
                .single()
                .concept shouldBe null
        }

        "a broken context leaves the segment out and is counted once".config(timeout = limit) {
            val read =
                ConfigurationReader.read(
                    listOf(concept(2, context = 99), item(3), item(8, itemId = "CI-2")),
                )
            read.summary.items.map { it.concept!!.marketSegment } shouldBe listOf(null, null)
            read.summary.unrecognised shouldBe 1
        }

        "complex instances are counted, not evaluated".config(timeout = limit) {
            fun complex(
                id: Int,
                name: String,
            ) = Part21ComplexInstance(id, listOf(Part21InstancePart(name, listOf(str("x")))))

            val read =
                ConfigurationReader.read(
                    listOf(complex(2, "PRODUCT_CONCEPT"), item(3), complex(7, "CONFIGURATION_DESIGN")),
                )
            read.summary.notEvaluated shouldBe 3
            read.summary.unrecognised shouldBe 0
            read.summary.items
                .single()
                .concept shouldBe null
        }

        "long and control texts are shortened and cleaned".config(timeout = limit) {
            val read =
                ConfigurationReader.read(
                    listOf(
                        simple(
                            3,
                            "CONFIGURATION_ITEM",
                            str("i".repeat(1000)),
                            str("a\u0007b\u202ec"),
                            str("d".repeat(255) + "\ud83d\ude00"),
                            ref(99),
                            str(""),
                        ),
                    ),
                )
            val found = read.summary.items.single()
            found.id shouldBe "i".repeat(64)
            found.name shouldNotContain "\u0007"
            found.name shouldNotContain "\u202e"
            found.description shouldBe "d".repeat(255)
            found.purpose shouldBe null
        }

        "items beyond 1000 and designs beyond 1000 per item set truncated".config(timeout = limit) {
            val items = (0..1000).map { item(100 + it, itemId = "I$it") }
            val tooMany = ConfigurationReader.read(listOf(context(1), concept(2)) + items)
            tooMany.summary.items.size shouldBe 1000
            tooMany.summary.truncated shouldBe true
            ConfigurationReader.read(listOf(context(1), concept(2)) + items.dropLast(1)).summary.truncated shouldBe
                false

            val formations = (0..1000).map { formation(10_000 + it, 4) }
            val designs = (0..1000).map { design(20_000 + it, 3, 10_000 + it) }
            val many =
                ConfigurationReader.read(
                    listOf(context(1), concept(2), item(3), product(4)) + formations + designs,
                )
            many.summary.items
                .single()
                .designs.size shouldBe 1000
            many.summary.truncated shouldBe true
        }

        "more than 30000 designs in total set truncated".config(timeout = limit) {
            val items = (0..30).map { item(100 + it, itemId = "I$it") }
            val formations = (0 until 1000).map { formation(10_000 + it, 4) }
            var id = 100_000
            val designs = items.flatMap { i -> formations.map { design(id++, i.id, it.id) } }.take(30_001)
            val read = ConfigurationReader.read(listOf(product(4)) + items + formations + designs)
            read.summary.items.sumOf { it.designs.size } shouldBe 30_000
            read.summary.truncated shouldBe true
        }

        "more instances than the limit set truncated".config(timeout = limit) {
            val contexts = (1..ConfigurationReader.MAX_INSTANCES + 1).map { context(it) }
            ConfigurationReader.read(contexts).summary.truncated shouldBe true
            ConfigurationReader.read(contexts.dropLast(1)).summary.truncated shouldBe false
        }

        "an expired deadline is passed on".config(timeout = limit) {
            shouldThrow<StepImporter.LimitExceeded> {
                ConfigurationReader.read(base()) { throw StepImporter.LimitExceeded("late") }
            }
        }

        "another failure gives NOT_READ, and neither reason nor warnings carry file text".config(timeout = limit) {
            val failed = ConfigurationReader.read(base()) { error("Zq7") }.summary
            failed.status shouldBe ConfigurationReadStatus.NOT_READ
            failed.reason!! shouldNotContain "Zq7"
            StepImporter.configurationWarnings(failed).single() shouldNotContain "Zq7"

            val hostile =
                ConfigurationReader
                    .read(listOf(item(3, itemId = "Zq7"), design(7, 3, 99), item(8, concept = 99, itemId = "Zq7b")))
                    .summary
            val warnings = StepImporter.configurationWarnings(hostile)
            warnings.isNotEmpty() shouldBe true
            warnings.joinToString() shouldNotContain "Zq7"
        }
    })
