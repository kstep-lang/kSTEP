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
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun str(value: String) = Part21Value.Str(value)

private fun num(lexeme: String) = Part21Value.Num(lexeme)

private fun ref(id: Int) = Part21Value.Ref(id)

private fun simple(
    id: Int,
    entity: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, entity, args.toList())

private fun complex(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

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
            val simples = block.map { it as Part21SimpleInstance }
            simples.map { it.id } shouldBe listOf(7, 8, 9)
            simples.map { it.entityName }.distinct() shouldBe listOf("PRODUCT_DEFINITION_EFFECTIVITY")
            simples.map { it.args } shouldBe
                listOf(
                    listOf(Part21Value.Str("E-2"), Part21Value.Ref(3)),
                    listOf(Part21Value.Str("E-1"), Part21Value.Ref(4)),
                    listOf(Part21Value.Str("E-1"), Part21Value.Ref(3)),
                )
        }

        "dates: end before start, day before month, parts in alphabetical order".config(timeout = limit) {
            val a = usage("A")
            val range = EffectivityRange.Dates(LocalDate.of(2026, 3, 1), LocalDate.of(2027, 12, 31))
            val block = Ap242UsageEffectivity.build(listOf(UsageEffectivity(a, "E", range)), 10) { 3 }
            block shouldBe
                listOf(
                    simple(10, "CALENDAR_DATE", num("2027"), num("31"), num("12")),
                    simple(11, "CALENDAR_DATE", num("2026"), num("1"), num("3")),
                    complex(
                        12,
                        "DATED_EFFECTIVITY" to listOf(ref(10), ref(11)),
                        "EFFECTIVITY" to listOf(str("E")),
                        "PRODUCT_DEFINITION_EFFECTIVITY" to listOf(ref(3)),
                    ),
                )
            val from = EffectivityRange.Dates(LocalDate.of(2026, 3, 1), null)
            val open = Ap242UsageEffectivity.build(listOf(UsageEffectivity(a, "E", from)), 10) { 3 }
            (open.last() as Part21ComplexInstance).parts.first().args shouldBe listOf(Part21Value.Unset, ref(10))
        }

        "serial numbers and lots, with one unit, one set of exponents and one measure per size".config(
            timeout = limit,
        ) {
            val a = usage("A")
            val block =
                Ap242UsageEffectivity.build(
                    listOf(
                        UsageEffectivity(a, "S", EffectivityRange.SerialNumbers("100", "200")),
                        UsageEffectivity(a, "T", EffectivityRange.SerialNumbers("X", null)),
                        UsageEffectivity(a, "L", EffectivityRange.Lot("L-7", 50)),
                        UsageEffectivity(a, "M", EffectivityRange.Lot("L-8", 50)),
                    ),
                    1,
                ) { 3 }
            val target = "PRODUCT_DEFINITION_EFFECTIVITY" to listOf(ref(3))
            val zeros = Array(7) { num("0.") }
            block shouldBe
                listOf(
                    complex(
                        1,
                        "EFFECTIVITY" to listOf(str("S")),
                        target,
                        "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("100"), str("200")),
                    ),
                    complex(
                        2,
                        "EFFECTIVITY" to listOf(str("T")),
                        target,
                        "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("X"), Part21Value.Unset),
                    ),
                    simple(3, "DIMENSIONAL_EXPONENTS", *zeros),
                    simple(4, "CONTEXT_DEPENDENT_UNIT", ref(3), str("each")),
                    simple(5, "MEASURE_WITH_UNIT", Part21Value.Typed("COUNT_MEASURE", listOf(num("50."))), ref(4)),
                    complex(
                        6,
                        "EFFECTIVITY" to listOf(str("L")),
                        "LOT_EFFECTIVITY" to listOf(str("L-7"), ref(5)),
                        target,
                    ),
                    complex(
                        7,
                        "EFFECTIVITY" to listOf(str("M")),
                        "LOT_EFFECTIVITY" to listOf(str("L-8"), ref(5)),
                        target,
                    ),
                )
        }

        "every range that cannot be written is refused without the value".config(timeout = limit) {
            val a = usage("A")
            val day = LocalDate.of(2026, 1, 1)
            val ranges =
                listOf(
                    EffectivityRange.Dates(null, null),
                    EffectivityRange.Dates(day.plusDays(1), day),
                    EffectivityRange.Dates(LocalDate.of(1581, 12, 31), null),
                    EffectivityRange.Dates(null, LocalDate.of(10000, 1, 1)),
                    EffectivityRange.SerialNumbers("", null),
                    EffectivityRange.SerialNumbers("Zq7\u0007", null),
                    EffectivityRange.SerialNumbers("1", "Zq7".repeat(30)),
                    EffectivityRange.SerialNumbers("10", "9"),
                    EffectivityRange.Lot(" ", 1),
                    EffectivityRange.Lot("Zq7", 0),
                    EffectivityRange.Lot("Zq7", -1),
                    EffectivityRange.Lot("Zq7", UsageEffectivity.MAX_LOT_SIZE + 1),
                )
            for (range in ranges) {
                withClue(range) {
                    val failure =
                        shouldThrow<ShapeExportException> {
                            Ap242UsageEffectivity.check(listOf(UsageEffectivity(a, "E", range)))
                        }
                    failure.message!! shouldNotContain "Zq7"
                }
            }
            Ap242UsageEffectivity.check(
                listOf(
                    UsageEffectivity(a, "d", EffectivityRange.Dates(day, day)),
                    UsageEffectivity(a, "s", EffectivityRange.SerialNumbers("099", "100")),
                    UsageEffectivity(a, "n", EffectivityRange.SerialNumbers("B", "A")),
                    UsageEffectivity(a, "l", EffectivityRange.Lot("x", UsageEffectivity.MAX_LOT_SIZE)),
                ),
            )
        }

        "an id repeated across kinds is refused".config(timeout = limit) {
            val a = usage("A")
            shouldThrow<ShapeExportException> {
                Ap242UsageEffectivity.check(
                    listOf(UsageEffectivity(a, "E"), UsageEffectivity(a, "E", EffectivityRange.Lot("x", 1))),
                )
            }
        }

        "serial order is judged for digits only, without converting".config(timeout = limit) {
            val descending = UsageEffectivity::isDescendingSerialRange
            descending("10", "9") shouldBe true
            descending("9", "10") shouldBe false
            descending("099", "100") shouldBe false
            descending("100", "0100") shouldBe false
            descending("9".repeat(64), "1") shouldBe true
            descending("B", "A") shouldBe false
            descending("10", "A9") shouldBe false
        }

        "the ids overflow also in the middle of the helpers".config(timeout = limit) {
            val a = usage("A")
            val lot = listOf(UsageEffectivity(a, "l", EffectivityRange.Lot("x", 1)))
            Ap242UsageEffectivity.build(lot, Int.MAX_VALUE - 3) { 1 }.last().id shouldBe Int.MAX_VALUE
            for (start in Int.MAX_VALUE - 2..Int.MAX_VALUE) {
                shouldThrow<ShapeExportException> { Ap242UsageEffectivity.build(lot, start) { 1 } }
            }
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
