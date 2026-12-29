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
import kotlin.time.Duration.Companion.seconds

private val limit = 120.seconds

private const val NAUO = "NEXT_ASSEMBLY_USAGE_OCCURRENCE"
private const val PDE = "PRODUCT_DEFINITION_EFFECTIVITY"

private fun usage(
    id: Int,
    name: String = "u$id",
) = simple(id, NAUO, str("id-$id"), str(name), Part21Value.Unset, ref(900), ref(901), Part21Value.Unset)

private fun effectivity(
    id: Int,
    name: String,
    usage: Int,
) = simple(id, PDE, str(name), ref(usage))

private fun read(vararg instances: Part21EntityInstance) = EffectivityReader.read(instances.toList())

private fun complex(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

class EffectivityReaderTest :
    StringSpec({
        "the written block gives the ids in order, a repeated id once".config(timeout = limit) {
            val read =
                read(
                    usage(1),
                    usage(2),
                    effectivity(10, "E-2", 1),
                    effectivity(11, "E-1", 1),
                    effectivity(12, "E-2", 1),
                )
            read.byUsage.keys shouldBe setOf(1)
            read.byUsage.getValue(1).state shouldBe ImportedEffectivityState.READ
            read.byUsage.getValue(1).ids shouldBe listOf("E-2", "E-1")
            read.summary.status shouldBe EffectivityReadStatus.READ
            read.summary.unrecognised shouldBe 0
            read.summary.notEvaluated shouldBe 0
        }

        "a file without effectivity gives NONE".config(timeout = limit) {
            val read = read(usage(1))
            read.byUsage.isEmpty() shouldBe true
            read.summary.status shouldBe EffectivityReadStatus.NONE
        }

        "broken instances are never READ".config(timeout = limit) {
            val product = simple(5, "PRODUCT", str("p"))

            data class Case(
                val instance: Part21EntityInstance,
                val unrecognised: Int,
                val notEvaluated: Int,
                val state: ImportedEffectivityState?,
            )
            val cases =
                mapOf(
                    "dangling" to Case(simple(10, PDE, str("E"), ref(99)), 1, 0, null),
                    "wrong type" to Case(simple(10, PDE, str("E"), str("x")), 1, 0, null),
                    "swapped" to Case(simple(10, PDE, ref(1), str("E")), 1, 0, ImportedEffectivityState.INVALID),
                    "too few" to Case(simple(10, PDE, ref(1)), 1, 0, ImportedEffectivityState.INVALID),
                    "too many" to
                        Case(simple(10, PDE, str("E"), ref(1), str("x")), 1, 0, ImportedEffectivityState.INVALID),
                    "unset id" to
                        Case(simple(10, PDE, Part21Value.Unset, ref(1)), 1, 0, ImportedEffectivityState.INVALID),
                    "empty id" to Case(effectivity(10, "", 1), 1, 0, ImportedEffectivityState.INVALID),
                    "control only" to Case(effectivity(10, "\u0007", 1), 1, 0, ImportedEffectivityState.INVALID),
                    "target is a product" to Case(effectivity(10, "E", 5), 0, 1, null),
                )
            for ((name, case) in cases) {
                withClue(name) {
                    val read = read(usage(1), product, case.instance)
                    read.summary.unrecognised shouldBe case.unrecognised
                    read.summary.notEvaluated shouldBe case.notEvaluated
                    read.byUsage[1]?.state shouldBe case.state
                    read.byUsage[1]?.ids?.shouldBeEmpty()
                    // a valid id beside it does not make a broken usage readable
                    if (case.state != null) {
                        val both = read(usage(1), product, effectivity(9, "G", 1), case.instance)
                        both.byUsage.getValue(1).state shouldBe case.state
                        both.byUsage
                            .getValue(1)
                            .ids
                            .shouldBeEmpty()
                    }
                }
            }
        }

        "other kinds and complex instances are never READ, also beside a valid id".config(timeout = limit) {
            val kinds =
                mapOf(
                    "configuration" to simple(10, "CONFIGURATION_EFFECTIVITY", str("C"), ref(1), ref(50)),
                    "invented" to simple(10, "X_EFFECTIVITY", str("C"), ref(1)),
                    "plain with a reference" to simple(10, "EFFECTIVITY", str("C"), ref(1)),
                    "assignment" to simple(10, "EFFECTIVITY_ASSIGNMENT", listOfRefs(1)),
                    "complex" to
                        complex(
                            10,
                            "DATED_EFFECTIVITY" to listOf(ref(50), Part21Value.Unset),
                            "EFFECTIVITY" to listOf(str("C")),
                            PDE to listOf(ref(1)),
                        ),
                )
            for ((name, instance) in kinds) {
                withClue(name) {
                    for (instances in listOf(
                        listOf(usage(1), instance),
                        listOf(usage(1), effectivity(9, "G", 1), instance),
                        listOf(usage(1), instance, effectivity(11, "G", 1)),
                    )) {
                        val read = EffectivityReader.read(instances)
                        read.summary.notEvaluated shouldBe 1
                        val found = read.byUsage[1]
                        // a list argument is not followed: the assignment alone marks nothing
                        if (found != null && name != "assignment") {
                            found.state shouldBe ImportedEffectivityState.NOT_EVALUATED
                            found.ids.shouldBeEmpty()
                        }
                    }
                }
            }
            val plain = read(usage(1), simple(10, "EFFECTIVITY", str("C")))
            plain.byUsage.isEmpty() shouldBe true
            plain.summary.notEvaluated shouldBe 1
        }

        "256 ids per usage are read, one more makes the usage unreadable".config(timeout = limit) {
            val many = (1..257).map { effectivity(100 + it, "E$it", 1) }
            val atLimit = EffectivityReader.read(listOf(usage(1)) + many.take(256))
            atLimit.byUsage.getValue(1).state shouldBe ImportedEffectivityState.READ
            atLimit.byUsage
                .getValue(1)
                .ids.size shouldBe 256
            val over = EffectivityReader.read(listOf(usage(1)) + many)
            over.byUsage.getValue(1).state shouldBe ImportedEffectivityState.UNREADABLE
            over.byUsage
                .getValue(1)
                .ids
                .shouldBeEmpty()
        }

        "30000 effectivities are read, one more truncates".config(timeout = limit) {
            val usages = (1..200).map { usage(it) }
            val many =
                (0..EffectivityReader.MAX_EFFECTIVITIES).map {
                    effectivity(
                        1000 + it,
                        "E${it / 200}",
                        1 + it % 200,
                    )
                }
            val atLimit = EffectivityReader.read(usages + many.dropLast(1))
            atLimit.summary.truncated shouldBe false
            atLimit.byUsage.getValue(1).state shouldBe ImportedEffectivityState.READ
            val over = EffectivityReader.read(usages + many)
            over.summary.truncated shouldBe true
            over.byUsage.values.all { it.state == ImportedEffectivityState.UNREADABLE && it.ids.isEmpty() } shouldBe
                true
        }

        "a long shared text is cut before it is copied".config(timeout = limit) {
            val long = "x".repeat(1_000_000)
            val instances = (1..5_000).flatMap { listOf(usage(it), effectivity(10_000 + it, long, it)) }
            val read = EffectivityReader.read(instances)
            read.byUsage
                .getValue(1)
                .ids
                .single()
                .length shouldBe EffectivityReader.MAX_ID_CHARS
        }

        "control, bidi and surrogate characters are cleaned".config(timeout = limit) {
            val read = read(usage(1), effectivity(10, "a\u0007b\u202ec", 1))
            read.byUsage.getValue(1).ids shouldBe listOf("abc")
            val cut = read(usage(1), effectivity(10, "x".repeat(63) + "\ud83d\ude00", 1))
            cut.byUsage.getValue(1).ids shouldBe listOf("x".repeat(63))
        }

        "the deadline is passed on, any other failure gives NOT_READ".config(timeout = limit) {
            val instances = listOf(usage(1), effectivity(10, "E", 1))
            shouldThrow<StepImporter.LimitExceeded> {
                EffectivityReader.read(instances) { throw StepImporter.LimitExceeded("late") }
            }
            val failed = EffectivityReader.read(instances) { error("secret text") }
            failed.summary.status shouldBe EffectivityReadStatus.NOT_READ
            failed.summary.reason shouldBe "the effectivities of the file could not be read"
            failed.byUsage.isEmpty() shouldBe true
        }

        "assign matches only unique names".config(timeout = limit) {
            val read =
                read(
                    usage(1, "one"),
                    usage(2, "twice"),
                    usage(3, "twice"),
                    usage(4, ""),
                    usage(5, "shared"),
                    usage(6, "gone"),
                    effectivity(11, "a", 1),
                    effectivity(12, "b", 2),
                    effectivity(14, "d", 4),
                    effectivity(15, "e", 5),
                    effectivity(16, "f", 6),
                )
            val (assigned, summary) = read.assign(listOf("one", "twice", "", "shared", "shared"))
            assigned.keys shouldBe setOf("one")
            assigned.getValue("one").ids shouldBe listOf("a")
            summary.unassigned shouldBe 4
            summary.status shouldBe EffectivityReadStatus.READ
        }
    })
