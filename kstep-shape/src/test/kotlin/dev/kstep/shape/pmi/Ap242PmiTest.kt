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

internal fun num(v: Double) = Part21Value.Num(v.toString())

internal fun ref(id: Int) = Part21Value.Ref(id)

internal fun point(
    id: Int,
    x: Double,
    y: Double,
    z: Double,
) = Part21SimpleInstance(
    id,
    "CARTESIAN_POINT",
    listOf(Part21Value.Str(""), Part21Value.ListValue(listOf(num(x), num(y), num(z)))),
)

internal fun direction(
    id: Int,
    x: Double,
    y: Double,
    z: Double,
) = Part21SimpleInstance(
    id,
    "DIRECTION",
    listOf(Part21Value.Str(""), Part21Value.ListValue(listOf(num(x), num(y), num(z)))),
)

internal fun millimetreContext(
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
internal fun planarFace(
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

/** A cylinder of [radius] with its axis through ([x], [y], [z]) along ([ax], [ay], [az]); ids start at [base]. */
internal fun cylindricalFace(
    base: Int,
    radius: Double,
    x: Double = 0.0,
    y: Double = 0.0,
    z: Double = 0.0,
    ax: Double = 0.0,
    ay: Double = 0.0,
    az: Double = 1.0,
): List<Part21EntityInstance> =
    listOf(
        point(base, x, y, z),
        direction(base + 1, ax, ay, az),
        direction(base + 2, 1.0, 0.0, 0.0),
        Part21SimpleInstance(
            base + 3,
            "AXIS2_PLACEMENT_3D",
            listOf(Part21Value.Str(""), ref(base), ref(base + 1), ref(base + 2)),
        ),
        Part21SimpleInstance(
            base + 4,
            "CYLINDRICAL_SURFACE",
            listOf(Part21Value.Str(""), ref(base + 3), num(radius)),
        ),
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

internal val PROBE_CYL = CylinderProbe(doubleArrayOf(0.0, 0.0, 3.0), doubleArrayOf(0.0, 0.0, 1.0), 5.0)

internal val PROBE_Z0 = PlaneProbe(doubleArrayOf(5.0, 5.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0))
internal val PROBE_Z10 = PlaneProbe(doubleArrayOf(5.0, 5.0, 10.0), doubleArrayOf(0.0, 0.0, 1.0))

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

        "sizes are written, numbered and read back with sorted face ids" {
            val cyl = geometry + cylindricalFace(30, 5.0)
            val ctx = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35))
            val sizes =
                listOf(
                    PmiSize(PmiSizeKind.DIAMETER, listOf(2), 10.0, 0.05, 0.0, listOf(PROBE_CYL)),
                    PmiSize(PmiSizeKind.WIDTH, listOf(1, 0), 10.0, 0.1, 0.1, listOf(PROBE_Z10, PROBE_Z0)),
                )
            val built = Ap242Pmi.build(emptyList(), emptyList(), sizes, ctx, 100)
            built.map { it.id } shouldContainExactly (100 until 100 + built.size).toList()
            val text = Part21Document(Part21Header("x", "x", listOf("x")), cyl + built).render()
            text shouldContain "DIMENSIONAL_SIZE(#"
            text shouldContain ",'diameter')"
            text shouldContain ",'thickness')"
            text shouldContain "COMPOSITE_SHAPE_ASPECT('','',#50,.T.)"
            text.contains("-0.0") shouldBe false
            Ap242Pmi.read(text) shouldContainExactly
                listOf(
                    PmiRead.Size(PmiSizeKind.DIAMETER, listOf(35), 10.0, 0.0, 0.05),
                    PmiRead.Size(PmiSizeKind.WIDTH, listOf(15, 25), 10.0, -0.1, 0.1),
                )
        }

        "composite relations never become datums and odd sizes are skipped" {
            val ctx = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25))
            val width =
                listOf(PmiSize(PmiSizeKind.WIDTH, listOf(0, 1), 10.0, 0.1, 0.1, listOf(PROBE_Z0, PROBE_Z10)))
            val built = Ap242Pmi.build(emptyList(), emptyList(), width, ctx, 100)
            Ap242Pmi.readInstances(geometry + built).filterIsInstance<PmiRead.Datum>() shouldHaveSize 0
            // a third component
            val composite = built.first { it is Part21SimpleInstance && it.entityName == "COMPOSITE_SHAPE_ASPECT" }
            val three =
                geometry + built +
                    Part21SimpleInstance(
                        900,
                        "SHAPE_ASPECT_RELATIONSHIP",
                        listOf(Part21Value.Str(""), Part21Value.Str(""), ref(composite.id), ref(15)),
                    )
            Ap242Pmi.readInstances(three) shouldHaveSize 0
            // an unknown size name
            val renamed =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "DIMENSIONAL_SIZE") {
                        it.copy(args = listOf(it.args[0], Part21Value.Str("height")))
                    } else {
                        it
                    }
                }
            Ap242Pmi.readInstances(geometry + renamed) shouldHaveSize 0
            // applies_to is not an aspect
            val broken =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "DIMENSIONAL_SIZE") {
                        it.copy(args = listOf(ref(15), it.args[1]))
                    } else {
                        it
                    }
                }
            Ap242Pmi.readInstances(geometry + broken) shouldHaveSize 0
        }

        "the face check accepts a cylinder on a shifted or reversed axis and refuses everything else" {
            val g = geometry + cylindricalFace(30, 5.0) + cylindricalFace(40, 5.0, az = -1.0, z = 100.0)
            val byId = g.associateBy { it.id }
            val ids = g.mapTo(HashSet()) { it.id }
            Ap242Pmi.checkFaceMapping(byId, ids, 2, 35, PROBE_CYL)
            Ap242Pmi.checkFaceMapping(byId, ids, 3, 45, PROBE_CYL)

            fun refused(
                probe: CylinderProbe,
                face: Int = 35,
            ) = shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids, 2, face, probe) }.kind shouldBe
                PmiErrorKind.UNSUPPORTED_FACE
            refused(CylinderProbe(doubleArrayOf(0.0, 0.0, 3.0), doubleArrayOf(0.0, 0.0, 1.0), 5.5))
            refused(CylinderProbe(doubleArrayOf(1.0, 0.0, 3.0), doubleArrayOf(0.0, 0.0, 1.0), 5.0))
            refused(CylinderProbe(doubleArrayOf(0.0, 0.0, 3.0), doubleArrayOf(0.0, 0.6, 0.8), 5.0))
            // a plane instead of a cylinder, and a cylinder probe against a plane
            refused(PROBE_CYL, face = 15)
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids, 0, 35, PROBE_Z0) }
            // outside the part
            shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(byId, ids - 35, 2, 35, PROBE_CYL) }
            // radius 0 or not a number in the file
            for (bad in listOf(0.0, Double.NaN)) {
                val broken =
                    (geometry + cylindricalFace(30, bad)).associateBy { it.id }
                shouldThrow<PmiException> { Ap242Pmi.checkFaceMapping(broken, broken.keys, 2, 35, PROBE_CYL) }
            }
        }

        "sizes are validated" {
            fun size(
                kind: PmiSizeKind = PmiSizeKind.DIAMETER,
                faces: List<Int> = listOf(0),
                nominal: Double = 10.0,
                plus: Double = 0.1,
                minus: Double = 0.1,
                probes: List<FaceProbe> = listOf(PROBE_CYL),
            ) = PmiSize(kind, faces, nominal, plus, minus, probes)
            PmiValidation.check(emptyList(), emptyList(), listOf(size()))
            val wide = size(PmiSizeKind.WIDTH, listOf(0, 1), probes = listOf(PROBE_Z0, PROBE_Z10))
            PmiValidation.check(emptyList(), emptyList(), listOf(wide))
            for (
            bad in
            listOf(
                size(faces = listOf(0, 1)),
                size(faces = listOf(-1)),
                size(probes = emptyList()),
                size(probes = listOf(PROBE_Z0)),
                size(nominal = Double.NaN),
                size(nominal = 0.0),
                size(nominal = 2e6),
                size(plus = 0.0, minus = 0.0),
                size(minus = -1.0),
                size(PmiSizeKind.WIDTH, listOf(0), probes = listOf(PROBE_Z0)),
                size(PmiSizeKind.WIDTH, listOf(1, 1), probes = listOf(PROBE_Z0, PROBE_Z10)),
                size(PmiSizeKind.WIDTH, listOf(0, 1), probes = listOf(PROBE_Z0, PROBE_CYL)),
            )
            ) {
                shouldThrow<PmiException> { PmiValidation.check(emptyList(), emptyList(), listOf(bad)) }
            }
            // a diameter and a radius on one face, and the same width twice (in either order)
            shouldThrow<PmiException> {
                PmiValidation.check(emptyList(), emptyList(), listOf(size(), size(PmiSizeKind.RADIUS)))
            }
            shouldThrow<PmiException> {
                PmiValidation.check(
                    emptyList(),
                    emptyList(),
                    listOf(wide, wide.copy(faces = listOf(1, 0), probes = listOf(PROBE_Z10, PROBE_Z0))),
                )
            }
            val many = (0 until PartPmi.MAX_ITEMS_PER_PART + 1).map { size(faces = listOf(it)) }
            shouldThrow<PmiException> { PmiValidation.check(emptyList(), emptyList(), many) }
            val mixed = (0 until PartPmi.MAX_ITEMS_PER_PART).map { PmiDatum("A", it, PROBE_Z0) }
            shouldThrow<PmiException> {
                PmiValidation.check(
                    listOf(mixed[0]),
                    emptyList(),
                    many.take(PartPmi.MAX_ITEMS_PER_PART),
                )
            }
        }

        "a cylinder probe refuses bad vectors and radii" {
            val up = doubleArrayOf(0.0, 0.0, 1.0)
            shouldThrow<PmiException> { CylinderProbe(doubleArrayOf(0.0, 0.0), up, 1.0) }
            shouldThrow<PmiException> { CylinderProbe(up, doubleArrayOf(Double.NaN, 0.0, 1.0), 1.0) }
            shouldThrow<PmiException> { CylinderProbe(up, up, 0.0) }
            shouldThrow<PmiException> { CylinderProbe(up, up, Double.NaN) }
        }

        // forms: face index 0 and 1 are the planes, 2 is a cylinder (face #35)
        val formGeometry = geometry + cylindricalFace(30, 5.0)
        val formContext = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35))

        fun form(
            kind: PmiFormKind = PmiFormKind.FLATNESS,
            face: Int = 0,
            zone: Double = 0.05,
            probe: FaceProbe = if (kind == PmiFormKind.FLATNESS) PROBE_Z0 else PROBE_CYL,
        ) = PmiFormTolerance(kind, face, zone, probe)
        val allForms =
            listOf(
                form(),
                form(PmiFormKind.CYLINDRICITY, 2, 0.02),
                form(PmiFormKind.STRAIGHTNESS, 2, 0.01),
            )

        fun buildForms(forms: List<PmiFormTolerance>) =
            Ap242Pmi.build(emptyList(), emptyList(), emptyList(), forms, formContext, 100)

        "the three form tolerances are written with consecutive ids and read back exactly" {
            val built = buildForms(allForms)
            built.map { it.id } shouldContainExactly (100 until 100 + built.size).toList()
            val text = Part21Document(Part21Header("x", "x", listOf("x")), formGeometry + built).render()
            text shouldContain "FLATNESS_TOLERANCE('','',#"
            text shouldContain "CYLINDRICITY_TOLERANCE('','',#"
            text shouldContain "STRAIGHTNESS_TOLERANCE('','',#"
            Ap242Pmi.read(text) shouldContainExactly
                listOf(
                    PmiRead.FormTolerance(PmiFormKind.FLATNESS, 15, 0.05),
                    PmiRead.FormTolerance(PmiFormKind.CYLINDRICITY, 35, 0.02),
                    PmiRead.FormTolerance(PmiFormKind.STRAIGHTNESS, 35, 0.01),
                )
        }

        "a form tolerance that does not have the exact shape is skipped without an exception" {
            val built = buildForms(listOf(form()))

            fun edited(change: (List<Part21Value>) -> List<Part21Value>) =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "FLATNESS_TOLERANCE") {
                        it.copy(args = change(it.args))
                    } else {
                        it
                    }
                }

            fun magnitude(value: Double) =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "LENGTH_MEASURE_WITH_UNIT") {
                        it.copy(
                            args =
                                listOf(Part21Value.Typed("LENGTH_MEASURE", listOf(num(value))), it.args[1]),
                        )
                    } else {
                        it
                    }
                }
            for (
            broken in
            listOf(
                edited { it.dropLast(1) },
                edited { it + Part21Value.Unset },
                edited { listOf(it[0], it[1], it[2], ref(15)) },
                edited { listOf(it[0], it[1], Part21Value.Unset, it[3]) },
                edited { listOf(it[0], it[1], ref(999), it[3]) },
                magnitude(0.0),
                magnitude(-0.1),
            )
            ) {
                Ap242Pmi.readInstances(formGeometry + broken) shouldHaveSize 0
            }
            Ap242Pmi.readInstances(formGeometry + built) shouldHaveSize 1
        }

        "form tolerances are validated" {
            fun check(forms: List<PmiFormTolerance>) = PmiValidation.check(emptyList(), emptyList(), emptyList(), forms)
            check(allForms)
            for (
            bad in
            listOf(
                form(zone = Double.NaN),
                form(zone = Double.POSITIVE_INFINITY),
                form(zone = 0.0),
                form(zone = -1.0),
                form(zone = 2e6),
                form(face = -1),
                form(PmiFormKind.FLATNESS, probe = PROBE_CYL),
                form(PmiFormKind.CYLINDRICITY, probe = PROBE_Z0),
                form(PmiFormKind.STRAIGHTNESS, probe = PROBE_Z0),
            )
            ) {
                shouldThrow<PmiException> { check(listOf(bad)) }
            }
            shouldThrow<PmiException> { check(listOf(form(), form(zone = 0.2))) }
            val many = (0..PartPmi.MAX_ITEMS_PER_PART).map { form(face = it) }
            check(many.take(PartPmi.MAX_ITEMS_PER_PART))
            shouldThrow<PmiException> { check(many) }
            shouldThrow<PmiException> {
                PmiValidation.check(datums, emptyList(), emptyList(), many.take(PartPmi.MAX_ITEMS_PER_PART))
            }
        }

        "without form tolerances the built instances are unchanged" {
            val before = Ap242Pmi.build(datums, distances, context, 100)
            Ap242Pmi.build(datums, distances, emptyList(), emptyList(), context, 100) shouldBe before
            val withForm = Ap242Pmi.build(datums, distances, emptyList(), listOf(form()), context, 100)
            withForm.take(before.size) shouldBe before
        }

        // datum systems (wave 6e): datums A (face 0, z = 0), B (face 1) and C (face 3); faces 4 to 6 are targets
        val dsGeometry =
            geometry + cylindricalFace(30, 5.0) + planarFace(40, 20.0) + planarFace(60, 30.0)
        val dsContext = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35, 3 to 45, 4 to 65))
        // the normals are what the orientation check reads: A looks down z, B along x, C along y
        val dsDatums =
            listOf(
                PmiDatum("A", 0, PROBE_Z0),
                PmiDatum("B", 1, PlaneProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(1.0, 0.0, 0.0))),
                PmiDatum("C", 3, PlaneProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0))),
            )

        fun plane(
            x: Double,
            y: Double,
            z: Double,
        ) = PlaneProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(x, y, z))

        fun cylinderAlong(
            x: Double,
            y: Double,
            z: Double,
        ) = CylinderProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(x, y, z), 5.0)

        fun tolerance(
            kind: PmiDatumToleranceKind = PmiDatumToleranceKind.PARALLELISM,
            face: Int = 4,
            zone: Double = 0.05,
            datums: List<String> = listOf("A"),
            probe: FaceProbe = plane(0.0, 0.0, 1.0),
        ) = PmiDatumTolerance(kind, face, zone, datums, probe)

        val allTolerances =
            listOf(
                tolerance(),
                tolerance(
                    PmiDatumToleranceKind.PERPENDICULARITY,
                    2,
                    0.02,
                    listOf("A", "B"),
                    cylinderAlong(0.0, 0.0, 1.0),
                ),
                tolerance(PmiDatumToleranceKind.POSITION, 2, 0.1, listOf("C", "A", "B"), cylinderAlong(0.0, 0.0, 1.0)),
            )

        fun buildSystems(tolerances: List<PmiDatumTolerance>) =
            Ap242Pmi.build(dsDatums, emptyList(), emptyList(), emptyList(), tolerances, dsContext, 100)

        fun simpleNamed(
            built: List<Part21EntityInstance>,
            name: String,
        ) = built.filterIsInstance<Part21SimpleInstance>().filter { it.entityName == name }

        val expectedSystems =
            listOf(
                PmiRead.DatumTolerance(PmiDatumToleranceKind.PARALLELISM, 65, 0.05, listOf("A")),
                PmiRead.DatumTolerance(PmiDatumToleranceKind.PERPENDICULARITY, 35, 0.02, listOf("A", "B")),
                PmiRead.DatumTolerance(PmiDatumToleranceKind.POSITION, 35, 0.1, listOf("C", "A", "B")),
            )

        "datum systems are written with the expected entities, attribute counts and precedence order" {
            val built = buildSystems(allTolerances)
            built.map { it.id } shouldContainExactly (100 until 100 + built.size).toList()
            val datumId =
                simpleNamed(built, "DATUM").associate { (it.args[4] as Part21Value.Str).text to it.id }
            val compartments = simpleNamed(built, "DATUM_REFERENCE_COMPARTMENT")
            compartments shouldHaveSize 6
            compartments.forEach {
                it.args.size shouldBe 6
                it.args[3] shouldBe Part21Value.Enumeration("F")
                it.args[5] shouldBe Part21Value.Unset
            }
            compartments.map { it.args[4] } shouldContainExactly
                listOf("A", "A", "B", "C", "A", "B").map { ref(datumId.getValue(it)) }
            val systems = simpleNamed(built, "DATUM_SYSTEM")
            systems.map { it.args.size } shouldContainExactly listOf(5, 5, 5)
            (systems[2].args[4] as Part21Value.ListValue).items shouldContainExactly
                compartments.takeLast(3).map { ref(it.id) }
            simpleNamed(built, "PARALLELISM_TOLERANCE").single().args.size shouldBe 5
            simpleNamed(built, "PERPENDICULARITY_TOLERANCE").single().args.size shouldBe 5
            simpleNamed(built, "POSITION_TOLERANCE") shouldHaveSize 0
            val position = built.filterIsInstance<Part21ComplexInstance>().single()
            position.parts.map { it.entityName } shouldContainExactly
                listOf("GEOMETRIC_TOLERANCE", "GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE", "POSITION_TOLERANCE")
            position.parts.map { it.entityName } shouldContainExactly position.parts.map { it.entityName }.sorted()
            position.parts.map { it.args.size } shouldContainExactly listOf(4, 1, 0)
        }

        "datum tolerances read back from instances and from the written text with the labels in order" {
            val built = buildSystems(allTolerances)
            Ap242Pmi.readInstances(dsGeometry + built).filterIsInstance<PmiRead.DatumTolerance>() shouldContainExactly
                expectedSystems
            val text = Part21Document(Part21Header("x", "x", listOf("x")), dsGeometry + built).render()
            text shouldContain "POSITION_TOLERANCE()"
            Ap242Pmi.read(text).filterIsInstance<PmiRead.DatumTolerance>() shouldContainExactly expectedSystems
        }

        "compartments have no description and every datum system gets its own ordinal name (wave 6g)" {
            val built = buildSystems(allTolerances)
            simpleNamed(built, "DATUM_REFERENCE_COMPARTMENT").forEach {
                it.args[0] shouldBe Part21Value.Str("")
                it.args[1] shouldBe Part21Value.Unset
            }
            simpleNamed(built, "DATUM_SYSTEM").map { it.args[0] } shouldContainExactly
                listOf("1", "2", "3").map { Part21Value.Str(it) }
        }

        "the reader accepts a bare reference as identified item and refuses a huge list without failing" {
            val built = buildSystems(allTolerances)
            val usages = simpleNamed(built, "GEOMETRIC_ITEM_SPECIFIC_USAGE")
            usages.isNotEmpty() shouldBe true

            fun withItem(item: (Part21Value) -> Part21Value) =
                built.map {
                    if (it is Part21SimpleInstance && it.entityName == "GEOMETRIC_ITEM_SPECIFIC_USAGE") {
                        it.copy(args = it.args.take(4) + item(it.args[4]))
                    } else {
                        it
                    }
                }

            val bare =
                withItem { (it as Part21Value.ListValue).items.single() }
            Ap242Pmi.readInstances(dsGeometry + bare).filterIsInstance<PmiRead.DatumTolerance>() shouldContainExactly
                expectedSystems
            val huge = withItem { Part21Value.ListValue(List(200_000) { _ -> ref(65) }) }
            Ap242Pmi.readInstances(dsGeometry + huge).filterIsInstance<PmiRead.DatumTolerance>() shouldHaveSize 0
        }

        "further geometric tolerance subtypes of the schema count as PMI roots" {
            listOf(
                "GEOMETRIC_TOLERANCE_WITH_DEFINED_UNIT",
                "GEOMETRIC_TOLERANCE_WITH_DEFINED_AREA_UNIT",
                "GEOMETRIC_TOLERANCE_WITH_MAXIMUM_TOLERANCE",
                "MODIFIED_GEOMETRIC_TOLERANCE",
                "UNEQUALLY_DISPOSED_GEOMETRIC_TOLERANCE",
            ).forEach {
                Ap242Pmi.isPmiRoot(Part21SimpleInstance(900, it, emptyList())) shouldBe true
            }
        }

        "without datum tolerances the built instances are unchanged and they come last" {
            val before = Ap242Pmi.build(datums, distances, emptyList(), listOf(form()), context, 100)
            Ap242Pmi.build(datums, distances, emptyList(), listOf(form()), emptyList(), context, 100) shouldBe before
            val parallel = tolerance(face = 1)
            val with =
                Ap242Pmi.build(datums, distances, emptyList(), listOf(form()), listOf(parallel), context, 100)
            with.take(before.size) shouldBe before
        }

        "the reader skips datum systems that do not have the exact shape" {
            val parallel = listOf(tolerance(datums = listOf("A", "B", "C")))
            val built = buildSystems(parallel)

            fun read(instances: List<Part21EntityInstance>) =
                Ap242Pmi.readInstances(dsGeometry + instances).filterIsInstance<PmiRead.DatumTolerance>()

            fun edit(
                name: String,
                change: (List<Part21Value>) -> List<Part21Value>,
            ): List<Part21EntityInstance> {
                var done = false
                return built.map {
                    if (!done && it is Part21SimpleInstance && it.entityName == name) {
                        done = true
                        it.copy(args = change(it.args))
                    } else {
                        it
                    }
                }
            }
            read(built) shouldHaveSize 1
            val compartment = simpleNamed(built, "DATUM_REFERENCE_COMPARTMENT").first()
            val system = simpleNamed(built, "DATUM_SYSTEM").single()
            val secondDatum = simpleNamed(built, "DATUM")[1]
            for (
            broken in
            listOf(
                edit("DATUM_REFERENCE_COMPARTMENT") { it.dropLast(1) + Part21Value.ListValue(emptyList()) },
                edit("DATUM_REFERENCE_COMPARTMENT") { it.dropLast(1) },
                edit("DATUM_REFERENCE_COMPARTMENT") { it.take(4) + ref(15) + it[5] },
                // the same label twice
                edit("DATUM_REFERENCE_COMPARTMENT") { it.take(4) + ref(secondDatum.id) + it[5] },
                edit("DATUM_SYSTEM") {
                    it.take(4) + Part21Value.ListValue((it[4] as Part21Value.ListValue).items + ref(compartment.id))
                },
                edit("DATUM_SYSTEM") { it.take(4) + Part21Value.ListValue(emptyList()) },
                edit("PARALLELISM_TOLERANCE") {
                    it.take(4) + Part21Value.ListValue(listOf(ref(system.id), ref(system.id)))
                },
                edit("PARALLELISM_TOLERANCE") { it.dropLast(1) },
            )
            ) {
                read(broken) shouldHaveSize 0
            }
        }

        "a position complex instance with an extra or a missing part is skipped" {
            val position =
                listOf(tolerance(PmiDatumToleranceKind.POSITION, datums = listOf("A")))
            val built = buildSystems(position)

            fun edit(change: (List<Part21InstancePart>) -> List<Part21InstancePart>) =
                built.map { if (it is Part21ComplexInstance) it.copy(parts = change(it.parts)) else it }
            Ap242Pmi.readInstances(dsGeometry + built).filterIsInstance<PmiRead.DatumTolerance>() shouldHaveSize 1
            for (
            broken in
            listOf(
                edit { it + Part21InstancePart("MODIFIED_GEOMETRIC_TOLERANCE", emptyList()) },
                edit { it.dropLast(1) },
                edit { it.drop(1) },
                edit { it.dropLast(1) + Part21InstancePart("POSITION_TOLERANCE", listOf(Part21Value.Unset)) },
            )
            ) {
                Ap242Pmi
                    .readInstances(dsGeometry + broken)
                    .filterIsInstance<PmiRead.DatumTolerance>() shouldHaveSize 0
            }
        }

        fun checkSystems(tolerances: List<PmiDatumTolerance>) =
            PmiValidation.check(dsDatums, emptyList(), emptyList(), emptyList(), tolerances)

        fun refusal(vararg tolerances: PmiDatumTolerance) =
            shouldThrow<PmiException> { checkSystems(tolerances.toList()) }.message!!

        "datum references and zones are validated and an invalid label is never echoed" {
            checkSystems(allTolerances)
            refusal(tolerance(datums = listOf("Z"))) shouldBe "datum 'Z' is not defined for this part"
            val invalid = refusal(tolerance(datums = listOf("<secret>")))
            invalid shouldBe "a datum reference is not a valid label"
            for (bad in listOf(emptyList(), listOf("A", "B", "C", "A"))) {
                refusal(tolerance(datums = bad)) shouldContain "1 to 3 datum references"
            }
            refusal(tolerance(datums = listOf("A", "A"))) shouldContain "referenced twice"
            refusal(tolerance(face = 0)) shouldBe "the parallelism of face 0 references its own datum 'A'"
            refusal(tolerance(face = 1, datums = listOf("A", "B"))) shouldContain "references its own datum 'B'"
            for (zone in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.0, 1e6 + 1)) {
                refusal(tolerance(zone = zone)) shouldContain "tolerance zone"
            }
            refusal(tolerance(face = -1)) shouldContain "face index"
            refusal(tolerance(), tolerance(zone = 0.2)) shouldBe "the parallelism of face 4 is defined twice"
            checkSystems(listOf(tolerance(), tolerance(PmiDatumToleranceKind.POSITION)))
        }

        "the orientation is checked against the primary datum only, and never for a position" {
            val par = PmiDatumToleranceKind.PARALLELISM
            val perp = PmiDatumToleranceKind.PERPENDICULARITY

            fun accepted(
                kind: PmiDatumToleranceKind,
                probe: FaceProbe,
                datums: List<String> = listOf("A"),
            ) = checkSystems(listOf(tolerance(kind, probe = probe, datums = datums)))

            fun refused(
                kind: PmiDatumToleranceKind,
                probe: FaceProbe,
            ) = refusal(tolerance(kind, probe = probe)) shouldContain "to datum 'A' (ADR-0164)"
            // plane: the datum normal is -z
            accepted(par, plane(0.0, 0.0, 1.0))
            accepted(par, plane(0.0, 0.0, -2.0))
            refused(par, plane(0.0, 0.6, 0.8))
            refused(par, plane(1.0, 0.0, 0.0))
            accepted(perp, plane(1.0, 0.0, 0.0))
            refused(perp, plane(0.0, 0.0, 1.0))
            refused(perp, plane(0.0, 0.6, 0.8))
            // cylinder: parallel means the axis lies in the datum plane, perpendicular means it stands on it
            accepted(par, cylinderAlong(1.0, 0.0, 0.0))
            refused(par, cylinderAlong(0.0, 0.0, 1.0))
            accepted(perp, cylinderAlong(0.0, 0.0, -1.0))
            refused(perp, cylinderAlong(1.0, 0.0, 0.0))
            refused(par, plane(0.0, 0.0, 0.0))
            // a tilted position and a secondary datum that does not fit are accepted
            accepted(PmiDatumToleranceKind.POSITION, plane(0.0, 0.6, 0.8))
            accepted(PmiDatumToleranceKind.POSITION, cylinderAlong(0.0, 0.6, 0.8), listOf("A", "B", "C"))
            accepted(par, plane(0.0, 0.0, 1.0), listOf("A", "B"))
        }

        "datum tolerances count towards the item limit of a part" {
            val forms = (10 until 10 + PartPmi.MAX_ITEMS_PER_PART - 5).map { form(face = it) }
            val two = listOf(tolerance(), tolerance(PmiDatumToleranceKind.POSITION))
            // 3 datums + 251 forms + 2 = 256
            PmiValidation.check(dsDatums, emptyList(), emptyList(), forms, two)
            shouldThrow<PmiException> {
                PmiValidation.check(
                    dsDatums,
                    emptyList(),
                    emptyList(),
                    forms,
                    two + tolerance(face = 5),
                )
            }.message!! shouldContain "too many PMI items"
        }
    })
