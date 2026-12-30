package dev.kstep.shape.importer

import dev.kstep.shape.EffectivityRange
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

private fun day(
    id: Int,
    year: String,
    day: String,
    month: String,
) = simple(id, "CALENDAR_DATE", Part21Value.Num(year), Part21Value.Num(day), Part21Value.Num(month))

private fun dated(
    id: Int,
    name: String,
    end: Part21Value,
    start: Part21Value,
) = complex(
    id,
    "DATED_EFFECTIVITY" to listOf(end, start),
    "EFFECTIVITY" to listOf(str(name)),
    PDE to listOf(ref(1)),
)

private fun serial(
    id: Int,
    name: String,
    from: Part21Value,
    to: Part21Value,
    usage: Int = 1,
) = complex(
    id,
    "EFFECTIVITY" to listOf(str(name)),
    PDE to listOf(ref(usage)),
    "SERIAL_NUMBERED_EFFECTIVITY" to listOf(from, to),
)

private fun lot(
    id: Int,
    name: String,
    measure: Part21Value,
) = complex(
    id,
    "EFFECTIVITY" to listOf(str(name)),
    "LOT_EFFECTIVITY" to listOf(str("L-7"), measure),
    PDE to listOf(ref(1)),
)

/** Exponents [base], unit `base + 1`, measure `base + 2`. */
private fun measure(
    base: Int,
    size: String,
): List<Part21EntityInstance> =
    listOf(
        simple(base, "DIMENSIONAL_EXPONENTS"),
        simple(base + 1, "CONTEXT_DEPENDENT_UNIT", ref(base), str("each")),
        simple(
            base + 2,
            "MEASURE_WITH_UNIT",
            Part21Value.Typed("COUNT_MEASURE", listOf(Part21Value.Num(size))),
            ref(base + 1),
        ),
    )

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
                    "unknown complex" to
                        complex(
                            10,
                            "TIME_INTERVAL_BASED_EFFECTIVITY" to listOf(ref(50)),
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
                        // since ADR-0239 the usages in a list of an assignment are followed too
                        if (name == "assignment") found!!.state shouldBe ImportedEffectivityState.NOT_EVALUATED
                        if (found != null) {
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

        "every effectivity assignment marks the usages in its list and of its effectivity".config(timeout = limit) {
            val items = { entity: String -> simple(10, entity, ref(50), listOfRefs(1)) }
            val cases =
                mapOf(
                    "applied" to listOf(items("APPLIED_EFFECTIVITY_ASSIGNMENT")),
                    "configured" to listOf(items("CONFIGURED_EFFECTIVITY_ASSIGNMENT")),
                    "ineffectivity" to listOf(items("APPLIED_INEFFECTIVITY_ASSIGNMENT")),
                    "complex assignment" to
                        listOf(
                            complex(
                                10,
                                "APPLIED_EFFECTIVITY_ASSIGNMENT" to listOf(listOfRefs(1)),
                                "EFFECTIVITY_ASSIGNMENT" to listOf(ref(50)),
                            ),
                        ),
                    "assigned effectivity" to
                        listOf(
                            effectivity(50, "E", 1),
                            simple(10, "APPLIED_EFFECTIVITY_ASSIGNMENT", ref(50), listOfRefs()),
                        ),
                    "assigned complex effectivity" to
                        listOf(
                            complex(
                                50,
                                "EFFECTIVITY" to listOf(str("E")),
                                "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("1"), Part21Value.Unset),
                                PDE to listOf(ref(1)),
                            ),
                            simple(10, "APPLIED_EFFECTIVITY_ASSIGNMENT", ref(50), listOfRefs()),
                        ),
                )
            for ((name, instances) in cases) {
                withClue(name) {
                    val valid = listOf(usage(1), effectivity(9, "G", 1))
                    for (order in listOf(valid + instances, instances + valid)) {
                        val read = EffectivityReader.read(order)
                        read.byUsage.getValue(1).state shouldBe ImportedEffectivityState.NOT_EVALUATED
                        read.byUsage
                            .getValue(1)
                            .ids
                            .shouldBeEmpty()
                        (read.summary.notEvaluated >= 1) shouldBe true
                    }
                }
            }
            val counted = read(simple(10, "APPLIED_EFFECTIVITY_ASSIGNMENT", ref(50), listOfRefs(900)))
            counted.summary.notEvaluated shouldBe 1
            counted.summary.status shouldBe EffectivityReadStatus.READ
            counted.byUsage.isEmpty() shouldBe true
            // only one level of list is followed
            val nested =
                simple(10, "APPLIED_EFFECTIVITY_ASSIGNMENT", ref(50), Part21Value.ListValue(listOf(listOfRefs(1))))
            read(usage(1), nested).byUsage.isEmpty() shouldBe true
        }

        "a long assignment list is walked with the deadline".config(timeout = limit) {
            val many =
                simple(10, "APPLIED_EFFECTIVITY_ASSIGNMENT", ref(50), listOfRefs(*IntArray(100_000) { 1 }))
            var checks = 0
            EffectivityReader.read(listOf(usage(1), many)) { checks++ }.byUsage.size shouldBe 1
            (checks > 300) shouldBe true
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

        "each kind of range comes back, the name only list stays empty".config(timeout = limit) {
            val read =
                read(
                    usage(1),
                    day(20, "2027", "31", "12"),
                    day(21, "2026", "1", "3"),
                    dated(10, "D", ref(20), ref(21)),
                    dated(11, "F", Part21Value.Unset, ref(21)),
                    dated(12, "U", ref(20), Part21Value.Unset),
                    serial(13, "S", str("100"), str("200")),
                    serial(14, "T", str("A"), Part21Value.Unset),
                    *measure(30, "50.").toTypedArray(),
                    lot(15, "L", ref(32)),
                )
            val stated = read.byUsage.getValue(1)
            stated.state shouldBe ImportedEffectivityState.READ
            stated.ids.shouldBeEmpty()
            val from = LocalDate.of(2026, 3, 1)
            val until = LocalDate.of(2027, 12, 31)
            stated.ranges.map { it.id to it.range } shouldBe
                listOf(
                    "D" to EffectivityRange.Dates(from, until),
                    "F" to EffectivityRange.Dates(from, null),
                    "U" to EffectivityRange.Dates(null, until),
                    "S" to EffectivityRange.SerialNumbers("100", "200"),
                    "T" to EffectivityRange.SerialNumbers("A", null),
                    "L" to EffectivityRange.Lot("L-7", 50),
                )
            stated.ranges.last().lotUnit shouldBe "each"
            read.summary.unrecognised shouldBe 0
            read.summary.notEvaluated shouldBe 0
        }

        "the order of the parts does not matter, a fourth or a repeated part is not evaluated".config(timeout = limit) {
            val parts =
                listOf(
                    PDE to listOf<Part21Value>(ref(1)),
                    "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("1"), Part21Value.Unset),
                    "EFFECTIVITY" to listOf(str("E")),
                )
            read(usage(1), complex(10, *parts.toTypedArray()))
                .byUsage
                .getValue(1)
                .ranges
                .single()
                .id shouldBe "E"
            val changed =
                mapOf(
                    "fourth" to parts + ("LOT_EFFECTIVITY" to listOf(str("L"), ref(9))),
                    "repeated" to listOf(parts[0], parts[2], parts[2]),
                    "no kind" to listOf(parts[0], parts[2], "X_EFFECTIVITY" to emptyList()),
                    "no name" to listOf(parts[0], parts[1], "LOT_EFFECTIVITY" to listOf(str("L"), ref(9))),
                )
            for ((name, other) in changed) {
                withClue(name) {
                    val read = read(usage(1), complex(10, *other.toTypedArray()))
                    read.byUsage.getValue(1).state shouldBe ImportedEffectivityState.NOT_EVALUATED
                    read.byUsage
                        .getValue(1)
                        .ranges
                        .shouldBeEmpty()
                    read.summary.notEvaluated shouldBe 1
                }
            }
        }

        "a broken range is invalid, another kind of value is not evaluated".config(timeout = limit) {
            val good = day(20, "2026", "1", "3")
            val later = day(21, "2027", "1", "3")
            val invalid =
                mapOf(
                    "both unset" to listOf(dated(10, "E", Part21Value.Unset, Part21Value.Unset)),
                    "start after end" to listOf(good, later, dated(10, "E", ref(20), ref(21))),
                    "no such day" to listOf(day(22, "2026", "31", "2"), dated(10, "E", ref(22), Part21Value.Unset)),
                    "year 1581" to listOf(day(22, "1581", "31", "12"), dated(10, "E", ref(22), Part21Value.Unset)),
                    "year 10000" to listOf(day(22, "10000", "1", "1"), dated(10, "E", ref(22), Part21Value.Unset)),
                    "long number" to
                        listOf(day(22, "0".repeat(100_000) + "2026", "1", "1"), dated(10, "E", ref(22), ref(22))),
                    "wrong type" to listOf(dated(10, "E", str("2026-01-01"), Part21Value.Unset)),
                    "wrong entity" to listOf(simple(22, "PRODUCT", str("p")), dated(10, "E", ref(22), ref(22))),
                    "missing" to listOf(dated(10, "E", ref(99), Part21Value.Unset)),
                    "empty id" to listOf(good, dated(10, "", ref(20), Part21Value.Unset)),
                    "serial not a text" to listOf(serial(10, "E", ref(1), Part21Value.Unset)),
                    "serial empty end" to listOf(serial(10, "E", str("1"), str(""))),
                    "argument count" to
                        listOf(
                            complex(
                                10,
                                "EFFECTIVITY" to listOf(str("E")),
                                PDE to listOf(ref(1)),
                                "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("1")),
                            ),
                        ),
                    "lot measure missing" to listOf(lot(10, "E", ref(99))),
                    "lot measure wrong entity" to listOf(simple(30, "PRODUCT", str("p")), lot(10, "E", ref(30))),
                )
            val sizes = listOf("0.", "-1.", "1.5", "2000000000.", "1E999999999", "NaN", "9".repeat(100_000))
            val badSizes = sizes.associate { "size ${it.take(12)}" to measure(30, it) + lot(10, "E", ref(32)) }
            for ((name, instances) in invalid + badSizes) {
                withClue(name) {
                    val read = EffectivityReader.read(listOf(usage(1)) + instances)
                    read.byUsage.getValue(1).state shouldBe ImportedEffectivityState.INVALID
                    read.byUsage
                        .getValue(1)
                        .ranges
                        .shouldBeEmpty()
                    read.summary.unrecognised shouldBe 1
                }
            }
            val count = Part21Value.Typed("COUNT_MEASURE", listOf(Part21Value.Num("1.")))
            val mass = Part21Value.Typed("MASS_MEASURE", listOf(Part21Value.Num("1.")))
            val other =
                mapOf(
                    "date and time" to
                        listOf(simple(22, "DATE_AND_TIME", ref(1), ref(2)), dated(10, "E", ref(22), ref(22))),
                    "event" to listOf(simple(22, "EVENT_OCCURRENCE"), dated(10, "E", ref(22), Part21Value.Unset)),
                    "ordinal" to
                        listOf(simple(22, "ORDINAL_DATE"), dated(10, "E", Part21Value.Unset, ref(22))),
                    "other measure value" to
                        listOf(
                            simple(31, "CONTEXT_DEPENDENT_UNIT", ref(30), str("each")),
                            simple(32, "MEASURE_WITH_UNIT", mass, ref(31)),
                            lot(10, "E", ref(32)),
                        ),
                    "measure subtype" to
                        listOf(simple(32, "MASS_MEASURE_WITH_UNIT", mass, ref(31)), lot(10, "E", ref(32))),
                    "other unit" to
                        listOf(
                            simple(31, "SI_UNIT"),
                            simple(32, "MEASURE_WITH_UNIT", count, ref(31)),
                            lot(10, "E", ref(32)),
                        ),
                )
            for ((name, instances) in other) {
                withClue(name) {
                    val read = EffectivityReader.read(listOf(usage(1)) + instances)
                    read.byUsage.getValue(1).state shouldBe ImportedEffectivityState.NOT_EVALUATED
                    read.summary.notEvaluated shouldBe 1
                    read.summary.unrecognised shouldBe 0
                }
            }
        }

        "a range with a usage that is none is counted, never assigned".config(timeout = limit) {
            val to = { target: Part21Value ->
                complex(
                    10,
                    "EFFECTIVITY" to listOf(str("E")),
                    PDE to listOf(target),
                    "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("1"), Part21Value.Unset),
                )
            }
            val missing = read(usage(1), to(ref(99)))
            missing.byUsage.isEmpty() shouldBe true
            missing.summary.unrecognised shouldBe 1
            val product = read(usage(1), simple(5, "PRODUCT", str("p")), to(ref(5)))
            product.summary.notEvaluated shouldBe 1
            // a usage hidden behind a wrong argument count still spoils a name beside it
            val two =
                complex(
                    10,
                    "EFFECTIVITY" to listOf(str("E")),
                    PDE to listOf(ref(1), ref(1)),
                    "SERIAL_NUMBERED_EFFECTIVITY" to listOf(str("1"), Part21Value.Unset),
                )
            val spoiled = read(usage(1), effectivity(9, "G", 1), two)
            spoiled.byUsage.getValue(1).state shouldBe ImportedEffectivityState.INVALID
            spoiled.byUsage
                .getValue(1)
                .ids
                .shouldBeEmpty()
        }

        "one id states one thing".config(timeout = limit) {
            val range = serial(10, "E", str("1"), Part21Value.Unset)
            val same = serial(11, "E", str("1"), Part21Value.Unset)
            val twice = read(usage(1), range, same).byUsage.getValue(1)
            twice.state shouldBe ImportedEffectivityState.READ
            twice.ranges.size shouldBe 1
            val changed = serial(11, "E", str("2"), Part21Value.Unset)
            for (contradiction in listOf(
                listOf(range, changed),
                listOf(range, effectivity(11, "E", 1)),
                listOf(effectivity(11, "E", 1), range),
            )) {
                val found = EffectivityReader.read(listOf(usage(1)) + contradiction).byUsage.getValue(1)
                found.state shouldBe ImportedEffectivityState.INVALID
                found.ids.shouldBeEmpty()
                found.ranges.shouldBeEmpty()
            }
        }

        "names and ranges share the limit of 256 per usage".config(timeout = limit) {
            val names = (1..128).map { effectivity(1000 + it, "E$it", 1) }
            val ranges = (1..129).map { serial(2000 + it, "S$it", str("1"), Part21Value.Unset) }
            val atLimit = EffectivityReader.read(listOf(usage(1)) + names + ranges.take(128))
            atLimit.byUsage.getValue(1).state shouldBe ImportedEffectivityState.READ
            atLimit.byUsage
                .getValue(1)
                .ranges.size shouldBe 128
            val over = EffectivityReader.read(listOf(usage(1)) + names + ranges).byUsage.getValue(1)
            over.state shouldBe ImportedEffectivityState.UNREADABLE
            over.ids.shouldBeEmpty()
            over.ranges.shouldBeEmpty()
        }

        "30000 ranges are read, one more truncates".config(timeout = limit) {
            val usages = (1..200).map { usage(it) }
            val many =
                (0..EffectivityReader.MAX_EFFECTIVITIES).map {
                    serial(1000 + it, "E${it / 200}", str("1"), Part21Value.Unset, 1 + it % 200)
                }
            EffectivityReader.read(usages + many.dropLast(1)).summary.truncated shouldBe false
            val over = EffectivityReader.read(usages + many)
            over.summary.truncated shouldBe true
            over.byUsage.values.all { it.ranges.isEmpty() } shouldBe true
        }

        "long shared texts and hostile characters of a range are cut and cleaned".config(timeout = limit) {
            val long = "x".repeat(1_000_000)
            val instances =
                (1..2_000).flatMap { listOf(usage(it), serial(10_000 + it, "E", str(long), str("a\u202eb"), it)) }
            val found =
                EffectivityReader
                    .read(instances)
                    .byUsage
                    .getValue(1)
                    .ranges
                    .single()
            val range = found.range as EffectivityRange.SerialNumbers
            range.from.length shouldBe EffectivityReader.MAX_ID_CHARS
            range.to shouldBe "ab"
        }

        "the deadline is asked while ranges are read".config(timeout = limit) {
            val instances = listOf(usage(1)) + (1..2_000).map { serial(10 + it, "E$it", str("1"), Part21Value.Unset) }
            var calls = 0
            EffectivityReader.read(instances) { calls++ }
            (calls > 4) shouldBe true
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
