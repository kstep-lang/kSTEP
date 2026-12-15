package dev.kstep.shape.pmi

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun num(v: Double) = Part21Value.Num(v.toString())

private fun ref(id: Int) = Part21Value.Ref(id)

private fun point(
    id: Int,
    x: Double,
    y: Double,
    z: Double,
) = Part21SimpleInstance(
    id,
    "CARTESIAN_POINT",
    listOf(Part21Value.Str(""), Part21Value.ListValue(listOf(num(x), num(y), num(z)))),
)

private fun direction(
    id: Int,
    x: Double,
    y: Double,
    z: Double,
) = Part21SimpleInstance(
    id,
    "DIRECTION",
    listOf(Part21Value.Str(""), Part21Value.ListValue(listOf(num(x), num(y), num(z)))),
)

private fun millimetreContext(
    id: Int,
    unit: Int,
    prefix: String = "MILLI",
) = listOf(
    Part21ComplexInstance(
        unit,
        listOf(
            Part21InstancePart("LENGTH_UNIT", emptyList()),
            Part21InstancePart("NAMED_UNIT", listOf(Part21Value.Unset)),
            Part21InstancePart("SI_UNIT", listOf(Part21Value.Enumeration(prefix), Part21Value.Enumeration("METRE"))),
        ),
    ),
    Part21ComplexInstance(
        id,
        listOf(
            Part21InstancePart("GEOMETRIC_REPRESENTATION_CONTEXT", listOf(Part21Value.Num("3"))),
            Part21InstancePart("GLOBAL_UNIT_ASSIGNED_CONTEXT", listOf(Part21Value.ListValue(listOf(ref(unit))))),
            Part21InstancePart("REPRESENTATION_CONTEXT", listOf(Part21Value.Str(""), Part21Value.Str(""))),
        ),
    ),
)

/** A plane at height [z] with an ADVANCED_FACE on it; ids start at [base]. */
private fun planarFace(
    base: Int,
    z: Double,
    axisZ: Double = 1.0,
): List<Part21EntityInstance> =
    listOf(
        point(base, 0.0, 0.0, z),
        direction(base + 1, 0.0, 0.0, axisZ),
        direction(base + 2, 1.0, 0.0, 0.0),
        Part21SimpleInstance(
            base + 3,
            "AXIS2_PLACEMENT_3D",
            listOf(
                Part21Value.Str(""),
                ref(base),
                ref(base + 1),
                ref(
                    base + 2,
                ),
            ),
        ),
        Part21SimpleInstance(base + 4, "PLANE", listOf(Part21Value.Str(""), ref(base + 3))),
        Part21SimpleInstance(
            base + 5,
            "ADVANCED_FACE",
            listOf(
                Part21Value.Str(""),
                Part21Value.ListValue(emptyList()),
                ref(base + 4),
                Part21Value.Enumeration("T"),
            ),
        ),
    )

private val PROBE_Z0 = PlaneProbe(doubleArrayOf(5.0, 5.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0))
private val PROBE_Z10 = PlaneProbe(doubleArrayOf(5.0, 5.0, 10.0), doubleArrayOf(0.0, 0.0, 1.0))

class Ap242PmiTest :
    StringSpec({
        // context #1, unit #2, faces #10..#15 (z = 0) and #20..#25 (z = 10)
        val geometry = millimetreContext(1, 2) + planarFace(10, 0.0) + planarFace(20, 10.0)
        val context =
            PmiContext(
                pdsId = 50,
                shapeRepresentationId = 51,
                geometricContextId = 1,
                lengthUnitId = 2,
                faceEntityIds =
                    mapOf(
                        0 to 15,
                        1 to 25,
                    ),
            )
        val datums = listOf(PmiDatum("A", 0, PROBE_Z0))
        val distances = listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10))

        "build numbers the entities from the start id and reads back exactly" {
            val built = Ap242Pmi.build(datums, distances, context, 100)
            built.map { it.id } shouldContainExactly (100 until 100 + built.size).toList()
            val text = Part21Document(Part21Header("x", "x", listOf("x")), geometry + built).render()
            text shouldContain "DATUM('','',#50,.F.,'A')"
            text shouldContain "DIMENSIONAL_LOCATION('linear distance'"
            text shouldContain "'nominal value'"
            val read = Ap242Pmi.read(text)
            read shouldContainExactly
                listOf(
                    PmiRead.Datum("A", 15),
                    PmiRead.LinearDistance(15, 25, 10.0, -0.05, 0.1),
                )
        }

        "a zero lower tolerance is written as plain 0.0, not as a negative zero" {
            val zero = listOf(PmiLinearDistance(0, 1, 10.0, 0.2, 0.0, PROBE_Z0, PROBE_Z10))
            val text =
                Part21Document(
                    Part21Header("x", "x", listOf("x")),
                    geometry + Ap242Pmi.build(emptyList(), zero, context, 100),
                ).render()
            text shouldContain "LENGTH_MEASURE(0.0)"
            text.contains("-0.0") shouldBe false
            (Ap242Pmi.read(text).single() as PmiRead.LinearDistance).lower shouldBe 0.0
        }

        "a face without a verified entity is refused" {
            val e =
                shouldThrow<PmiException> {
                    Ap242Pmi.build(listOf(PmiDatum("A", 7, PROBE_Z0)), emptyList(), context, 100)
                }
            e.kind shouldBe PmiErrorKind.UNSUPPORTED_FACE
        }

        "read skips items that do not have the exact shape and never throws" {
            val built = Ap242Pmi.build(datums, emptyList(), context, 100)
            // the usage points at a CARTESIAN_POINT instead of an ADVANCED_FACE
            val broken =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "GEOMETRIC_ITEM_SPECIFIC_USAGE") {
                        it.copy(args = it.args.dropLast(1) + Part21Value.ListValue(listOf(ref(10))))
                    } else {
                        it
                    }
                }
            Ap242Pmi.readInstances(geometry + broken) shouldHaveSize 0
            // a datum feature that is related to nothing
            Ap242Pmi.readInstances(
                geometry +
                    built.filterNot { it is Part21SimpleInstance && it.entityName == "SHAPE_ASPECT_RELATIONSHIP" },
            ) shouldHaveSize
                0
            // two usages for one aspect would be ambiguous: the item list must hold exactly one face
            val two =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "GEOMETRIC_ITEM_SPECIFIC_USAGE") {
                        it.copy(args = it.args.dropLast(1) + Part21Value.ListValue(listOf(ref(15), ref(25))))
                    } else {
                        it
                    }
                }
            Ap242Pmi.readInstances(geometry + two) shouldHaveSize 0
        }

        "read of garbage text is a PmiException, not a crash" {
            shouldThrow<PmiException> { Ap242Pmi.read("this is not STEP") }
        }

        "the face check accepts the right plane and refuses a shifted, tilted, foreign or missing one" {
            val byId = geometry.associateBy { it.id }
            val ids = geometry.mapTo(HashSet()) { it.id }
            Ap242Pmi.checkFaceMapping(byId, ids, 0, 15, PROBE_Z0)
            Ap242Pmi.checkFaceMapping(byId, ids, 1, 25, PROBE_Z10)
            // wrong plane height
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids, 0, 25, PROBE_Z0) }.kind shouldBe
                PmiErrorKind.UNSUPPORTED_FACE
            // normal not parallel to the plane axis
            val tilted = PlaneProbe(doubleArrayOf(5.0, 5.0, 0.0), doubleArrayOf(0.0, 0.6, 0.8))
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids, 0, 15, tilted) }
            // not an ADVANCED_FACE
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids, 0, 14, PROBE_Z0) }
            // outside the geometry of this part
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids - 15, 0, 15, PROBE_Z0) }
            // unknown id
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids + 99, 0, 99, PROBE_Z0) }
            // the opposite orientation is still the same plane
            Ap242Pmi.checkFaceMapping(
                geometry.associateBy {
                    it.id
                },
                ids,
                0,
                15,
                PlaneProbe(doubleArrayOf(1.0, 2.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)),
            )
        }

        "only a millimetre context is accepted" {
            val byId = geometry.associateBy { it.id }
            Ap242Pmi.millimetreUnitId(byId, 1) shouldBe 2
            val metre = (millimetreContext(1, 2, prefix = "CENTI") + planarFace(10, 0.0)).associateBy { it.id }
            shouldThrow<PmiException> { Ap242Pmi.millimetreUnitId(metre, 1) }.kind shouldBe PmiErrorKind.INVALID
            shouldThrow<PmiException> { Ap242Pmi.millimetreUnitId(byId, 10) }
        }

        "labels, counts and values are validated" {
            fun datum(
                label: String,
                face: Int = 0,
            ) = PmiDatum(label, face, PROBE_Z0)
            for (bad in listOf("", "a", "I", "O", "Q", "AB1", "ABCD", "A B", "A'")) {
                shouldThrow<PmiException> { PmiValidation.check(listOf(datum(bad)), emptyList()) }
            }
            shouldThrow<PmiException> { PmiValidation.check(listOf(datum("A"), datum("A", 1)), emptyList()) }
            shouldThrow<PmiException> { PmiValidation.check(listOf(datum("A"), datum("B")), emptyList()) }
            PmiValidation.check(listOf(datum("A"), datum("B", 1), datum("AB", 2), datum("XYZ", 3)), emptyList())

            fun dist(
                nominal: Double = 10.0,
                plus: Double = 0.1,
                minus: Double = 0.1,
                from: Int = 0,
                to: Int = 1,
            ) = PmiLinearDistance(from, to, nominal, plus, minus, PROBE_Z0, PROBE_Z10)
            PmiValidation.check(emptyList(), listOf(dist()))
            for (
            bad in
            listOf(
                dist(nominal = Double.NaN),
                dist(nominal = 0.0),
                dist(nominal = -1.0),
                dist(nominal = 2e6),
                dist(plus = Double.POSITIVE_INFINITY),
                dist(plus = -0.1),
                dist(minus = Double.NaN),
                dist(plus = 0.0, minus = 0.0),
                dist(from = 0, to = 0),
                dist(from = -1),
            )
            ) {
                shouldThrow<PmiException> { PmiValidation.check(emptyList(), listOf(bad)) }
            }
            shouldThrow<PmiException> { PmiValidation.check(emptyList(), listOf(dist(), dist())) }
        }

        "the item limit is enforced" {
            val many = (0 until PartPmi.MAX_ITEMS_PER_PART + 1).map { PmiDatum("A", it, PROBE_Z0) }
            shouldThrow<PmiException> { PmiValidation.check(many, emptyList()) }
        }

        "a plane probe refuses non finite or wrongly sized vectors" {
            shouldThrow<PmiException> { PlaneProbe(doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)) }
            shouldThrow<PmiException> { PlaneProbe(doubleArrayOf(0.0, 0.0, Double.NaN), doubleArrayOf(0.0, 0.0, 1.0)) }
        }
    })
