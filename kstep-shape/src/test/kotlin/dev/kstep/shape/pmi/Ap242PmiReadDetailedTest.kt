package dev.kstep.shape.pmi

import dev.kstep.shape.Ap242Units
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private fun str(text: String) = Part21Value.Str(text)

private fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

class Ap242PmiReadDetailedTest :
    StringSpec({
        // context #1, unit #2, planes #10..#15 (z = 0) and #20..#25 (z = 10), cylinder #30..#35
        val geometry = millimetreContext(1, 2) + planarFace(10, 0.0) + planarFace(20, 10.0) + cylindricalFace(30, 5.0)
        val ctx = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35))
        val datumB = PmiDatum("B", 1, PROBE_Z10)
        val datumA = PmiDatum("A", 0, PROBE_Z0)

        fun all(): List<Part21EntityInstance> =
            Ap242Pmi.build(
                listOf(datumA),
                listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                listOf(
                    PmiSize(PmiSizeKind.DIAMETER, listOf(2), 10.0, 0.05, 0.0, listOf(PROBE_CYL)),
                    PmiSize(PmiSizeKind.WIDTH, listOf(1, 0), 10.0, 0.1, 0.1, listOf(PROBE_Z10, PROBE_Z0)),
                ),
                listOf(PmiFormTolerance(PmiFormKind.FLATNESS, 1, 0.05, PROBE_Z10)),
                listOf(
                    PmiDatumTolerance(
                        PmiDatumToleranceKind.PARALLELISM,
                        1,
                        0.05,
                        listOf("A"),
                        PlaneProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)),
                    ),
                    PmiDatumTolerance(
                        PmiDatumToleranceKind.POSITION,
                        2,
                        0.1,
                        listOf("A"),
                        PROBE_CYL,
                    ),
                ),
                ctx,
                100,
            )

        "readDetailed reads all five kinds like readInstances and reports nothing unrecognised" {
            val instances = geometry + all()
            val report = Ap242Pmi.readDetailed(instances)
            report.items shouldBe Ap242Pmi.readInstances(instances)
            report.items shouldHaveSize 7
            report.rootCount shouldBe 7
            report.unrecognised shouldBe 0
            report.truncated shouldBe false
        }

        "foreign PMI is counted as unrecognised and never throws" {
            val ids = listOf(900, 901, 902, 903)
            val foreign =
                listOf(
                    simple(ids[0], "ANGULAR_SIZE", Part21Value.Ref(1), str("angle")),
                    simple(
                        ids[1],
                        "DIMENSIONAL_LOCATION",
                        str("curve length"),
                        str(""),
                        Part21Value.Ref(1),
                        Part21Value.Ref(1),
                    ),
                    simple(
                        ids[2],
                        "ANGULARITY_TOLERANCE",
                        str(""),
                        str(""),
                        Part21Value.Ref(1),
                        Part21Value.Ref(1),
                        Part21Value.ListValue(emptyList()),
                    ),
                    simple(ids[3], "FLATNESS_TOLERANCE", str(""), str(""), Part21Value.Ref(1)),
                )
            val report = Ap242Pmi.readDetailed(geometry + foreign)
            report.items shouldHaveSize 0
            report.unrecognised shouldBe 4
            val mixed = Ap242Pmi.readDetailed(geometry + all() + foreign)
            mixed.items shouldHaveSize 7
            mixed.unrecognised shouldBe 4
        }

        "requireMillimetre drops values in another unit, keeps datums and counts the rest" {
            val centi = millimetreContext(1, 2, prefix = "CENTI") + planarFace(10, 0.0) + planarFace(20, 10.0)
            val built =
                Ap242Pmi.build(
                    listOf(datumA),
                    listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                    ctx,
                    100,
                )
            val relaxed = Ap242Pmi.readDetailed(centi + built)
            relaxed.items shouldHaveSize 2
            val strict = Ap242Pmi.readDetailed(centi + built, requireMillimetre = true)
            strict.items shouldContainExactly listOf(PmiRead.Datum("A", 15))
            strict.unrecognised shouldBe 1
            // the unit of a millimetre file is accepted
            Ap242Pmi.readDetailed(geometry + built, requireMillimetre = true).items shouldHaveSize 2
            // a missing unit instance is not a millimetre
            val noUnit = geometry.filterNot { it.id == 2 }
            Ap242Pmi.readDetailed(noUnit + built, requireMillimetre = true).items shouldHaveSize 1
        }

        "the item cap is exact and reported as truncated" {
            val built =
                Ap242Pmi.build(
                    listOf(datumA, datumB),
                    listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                    listOf(PmiSize(PmiSizeKind.DIAMETER, listOf(2), 10.0, 0.05, 0.0, listOf(PROBE_CYL))),
                    ctx,
                    100,
                )
            val instances = geometry + built
            val capped = Ap242Pmi.readDetailed(instances, maxItems = 3)
            capped.items shouldHaveSize 3
            capped.truncated shouldBe true
            // the item cut by the cap was valid: it is not "unrecognised"
            capped.unrecognised shouldBe 0
            val exact = Ap242Pmi.readDetailed(instances, maxItems = 4)
            exact.items shouldHaveSize 4
            exact.unrecognised shouldBe 0
            exact.truncated shouldBe false
            // a foreign candidate after exactly maxItems valid items must not set truncated
            val foreign =
                simple(
                    9_000,
                    "DIMENSIONAL_LOCATION",
                    str("curve length"),
                    str(""),
                    Part21Value.Ref(9_001),
                    Part21Value.Ref(9_002),
                )
            val withForeign = Ap242Pmi.readDetailed(instances + foreign, maxItems = 4)
            withForeign.items shouldHaveSize 4
            withForeign.truncated shouldBe false
            withForeign.unrecognised shouldBe 1
        }

        // many dimensions and characteristic representations that lead nowhere: linear lookups made this quadratic
        fun hostile(count: Int): List<Part21EntityInstance> {
            val base = 1_000
            val out = ArrayList<Part21EntityInstance>(count * 2 + 2)
            out += simple(base, "SHAPE_ASPECT", str(""), str(""), Part21Value.Ref(50), Part21Value.Enumeration("T"))
            out +=
                simple(
                    base + 1,
                    "GEOMETRIC_ITEM_SPECIFIC_USAGE",
                    str(""),
                    str(""),
                    Part21Value.Ref(base),
                    Part21Value.Ref(51),
                    Part21Value.ListValue(listOf(Part21Value.Ref(15))),
                )
            for (i in 0 until count) {
                val id = base + 2 + i * 2
                out += simple(id, "DIMENSIONAL_SIZE", Part21Value.Ref(base), str("diameter"))
                out +=
                    simple(id + 1, "DIMENSIONAL_CHARACTERISTIC_REPRESENTATION", Part21Value.Ref(id), Part21Value.Ref(7))
            }
            return out
        }

        "reading many unresolved dimensions is not quadratic".config(timeout = 30.seconds) {
            val count = 40_000
            val report = Ap242Pmi.readDetailed(geometry + hostile(count))
            report.items shouldHaveSize 0
            report.unrecognised shouldBe count
        }

        "the checkpoint runs during the read and its exception propagates" {
            var calls = 0
            Ap242Pmi.readDetailed(geometry + hostile(500), checkpoint = { calls++ })
            calls shouldBeGreaterThan 0

            class Stop : RuntimeException()
            shouldThrow<Stop> { Ap242Pmi.readDetailed(geometry + hostile(500), checkpoint = { throw Stop() }) }
        }

        "isMillimetreUnit accepts the millimetre only" {
            val byId = geometry.associateBy { it.id }
            Ap242Units.isMillimetreUnit(byId, 2) shouldBe true
            Ap242Units.isMillimetreUnit(byId, 99) shouldBe false
            Ap242Units.isMillimetreUnit(byId, 10) shouldBe false
            val metre = (millimetreContext(1, 2, prefix = "CENTI")).associateBy { it.id }
            Ap242Units.isMillimetreUnit(metre, 2) shouldBe false
        }
    })
