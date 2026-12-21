package dev.kstep.shape.pmi

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

/** Checks every PMI instance [Ap242Pmi.build] writes against [Ap242PmiSchemaTable] (ADR-0164 wave 6g). */
internal object PmiLayoutCheck {
    fun violations(instances: List<Part21EntityInstance>): List<String> {
        val byId = instances.associateBy { it.id }
        val out = ArrayList<String>()

        fun namesOf(id: Int): Set<String>? =
            when (val i = byId[id]) {
                null -> null
                is Part21SimpleInstance -> setOf(i.entityName)
                is Part21ComplexInstance -> i.parts.map { it.entityName }.toSet()
            }

        fun checkRef(
            where: String,
            attr: Attr,
            value: Part21Value.Ref,
        ) {
            if (attr.refTo.isEmpty()) return
            val names = namesOf(value.id) ?: return // outside the written block: part, context, face, unit
            if (names.none { it in attr.refTo }) out += "$where.${attr.name} points at $names"
        }

        fun checkArgs(
            where: String,
            attrs: List<Attr>,
            args: List<Part21Value>,
        ) {
            if (args.size != attrs.size) {
                out += "$where has ${args.size} arguments, expected ${attrs.size}"
                return
            }
            attrs.zip(args).forEach { (attr, v) ->
                if (v is Part21Value.Unset) {
                    if (!attr.optional) out += "$where.${attr.name} is unset but required"
                    return@forEach
                }
                val ok =
                    when (attr.kind) {
                        AttrKind.REF -> v is Part21Value.Ref
                        AttrKind.STR -> v is Part21Value.Str
                        AttrKind.ENUM -> v is Part21Value.Enumeration
                        AttrKind.LIST -> v is Part21Value.ListValue
                        AttrKind.VALUE -> v is Part21Value.Typed || v is Part21Value.Num
                    }
                if (!ok) {
                    out += "$where.${attr.name} has the wrong kind: $v"
                    return@forEach
                }
                if (v is Part21Value.Ref) checkRef(where, attr, v)
                if (v is Part21Value.ListValue && attr.refTo.isNotEmpty()) {
                    v.items.forEach { item ->
                        if (item is Part21Value.Ref) {
                            checkRef(where, attr, item)
                        } else {
                            out +=
                                "$where.${attr.name} item is no reference"
                        }
                    }
                }
            }
        }

        for (i in instances) {
            when (i) {
                is Part21SimpleInstance -> {
                    val attrs = Ap242PmiSchemaTable.flattened(i.entityName)
                    if (attrs == null) {
                        if (i.entityName in KNOWN_OUTSIDE) continue
                        out += "#${i.id} ${i.entityName} is not in the table"
                        continue
                    }
                    checkArgs("#${i.id} ${i.entityName}", attrs, i.args)
                }
                is Part21ComplexInstance ->
                    for (part in i.parts) {
                        val own = Ap242PmiSchemaTable.layouts[part.entityName]?.ownAttributes
                        if (own == null) {
                            out += "#${i.id} part ${part.entityName} is not in the table"
                            continue
                        }
                        checkArgs("#${i.id} part ${part.entityName}", own, part.args)
                    }
            }
        }
        out += rules(instances, byId)
        return out
    }

    // Entities of the test fixture that are not PMI entities (geometry, units, context).
    private val KNOWN_OUTSIDE =
        setOf("CARTESIAN_POINT", "DIRECTION", "AXIS2_PLACEMENT_3D", "PLANE", "CYLINDRICAL_SURFACE", "ADVANCED_FACE")

    private fun rules(
        instances: List<Part21EntityInstance>,
        byId: Map<Int, Part21EntityInstance>,
    ): List<String> {
        val out = ArrayList<String>()
        val simple = instances.filterIsInstance<Part21SimpleInstance>()
        simple.filter { it.entityName == "DATUM" }.forEach {
            if (it.args.getOrNull(0) != Part21Value.Str("")) out += "#${it.id} DATUM name must be empty"
            if (it.args.getOrNull(3) !=
                Part21Value.Enumeration("F")
            ) {
                out += "#${it.id} DATUM must not be product definitional"
            }
        }
        simple.filter { it.entityName == "DATUM_FEATURE" }.forEach {
            if (it.args.getOrNull(3) !=
                Part21Value.Enumeration("T")
            ) {
                out += "#${it.id} DATUM_FEATURE must be product definitional"
            }
        }
        simple.filter { it.entityName == "DATUM_REFERENCE_COMPARTMENT" }.forEach {
            if (it.args.getOrNull(1) !=
                Part21Value.Unset
            ) {
                out += "#${it.id} DATUM_REFERENCE_COMPARTMENT has a description"
            }
            if (it.args.getOrNull(3) !=
                Part21Value.Enumeration("F")
            ) {
                out += "#${it.id} compartment must not be product definitional"
            }
        }
        val systems = simple.filter { it.entityName == "DATUM_SYSTEM" }
        val names = systems.map { it.args.getOrNull(0) to it.args.getOrNull(2) }
        if (names.toSet().size != names.size) out += "DATUM_SYSTEM names are not unique per part"
        systems.forEach {
            if (it.args.getOrNull(3) !=
                Part21Value.Enumeration("F")
            ) {
                out += "#${it.id} DATUM_SYSTEM must not be product definitional"
            }
            val items = (it.args.getOrNull(4) as? Part21Value.ListValue)?.items.orEmpty()
            if (items.size !in 1..3) out += "#${it.id} DATUM_SYSTEM has ${items.size} constituents"
            if (items.toSet().size != items.size) out += "#${it.id} DATUM_SYSTEM constituents are not unique"
        }
        simple.filter { it.entityName == "DIMENSIONAL_SIZE" }.forEach {
            val target = (it.args[0] as? Part21Value.Ref)?.id?.let { id -> byId[id] } as? Part21SimpleInstance
            if (target?.args?.getOrNull(3) !=
                Part21Value.Enumeration("T")
            ) {
                out += "#${it.id} DIMENSIONAL_SIZE applies to a non-definitional aspect"
            }
        }
        instances
            .filterIsInstance<Part21ComplexInstance>()
            .filter { c ->
                c.parts.any {
                    it.entityName ==
                        "POSITION_TOLERANCE"
                }
            }.forEach {
                if (it.parts.map { p -> p.entityName } !=
                    listOf("GEOMETRIC_TOLERANCE", "GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE", "POSITION_TOLERANCE")
                ) {
                    out += "#${it.id} position tolerance parts are wrong"
                }
                if (it.parts.map { p -> p.args.size } !=
                    listOf(4, 1, 0)
                ) {
                    out += "#${it.id} position tolerance argument counts are wrong"
                }
            }
        return out
    }
}

class Ap242PmiSchemaLayoutTest :
    StringSpec({
        val geometry =
            millimetreContext(1, 2) + planarFace(10, 0.0) + planarFace(20, 10.0) + planarFace(40, 20.0) +
                planarFace(60, 30.0) + cylindricalFace(30, 5.0)
        val ctx = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35, 3 to 45, 4 to 65))

        fun plane(
            x: Double,
            y: Double,
            z: Double,
        ) = PlaneProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(x, y, z))

        val datums =
            listOf(
                PmiDatum("A", 0, PROBE_Z0),
                PmiDatum("B", 1, plane(1.0, 0.0, 0.0)),
                PmiDatum("C", 3, plane(0.0, 1.0, 0.0)),
            )
        val cyl = CylinderProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 5.0)

        fun fixture(): List<Part21EntityInstance> =
            Ap242Pmi.build(
                datums,
                listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                listOf(
                    PmiSize(PmiSizeKind.DIAMETER, listOf(2), 10.0, 0.05, 0.0, listOf(PROBE_CYL)),
                    PmiSize(PmiSizeKind.WIDTH, listOf(1, 0), 10.0, 0.1, 0.1, listOf(PROBE_Z10, PROBE_Z0)),
                ),
                listOf(PmiFormTolerance(PmiFormKind.FLATNESS, 1, 0.05, PROBE_Z10)),
                listOf(
                    PmiDatumTolerance(PmiDatumToleranceKind.PARALLELISM, 4, 0.05, listOf("A"), plane(0.0, 0.0, 1.0)),
                    PmiDatumTolerance(PmiDatumToleranceKind.PERPENDICULARITY, 2, 0.02, listOf("A", "B"), cyl),
                    PmiDatumTolerance(PmiDatumToleranceKind.POSITION, 2, 0.1, listOf("C", "A", "B"), cyl),
                ),
                ctx,
                100,
            )

        "every written PMI instance follows the attribute layout of the schema table" {
            val built = fixture()
            PmiLayoutCheck.violations(built).shouldBeEmpty()
            val kinds =
                built
                    .flatMap {
                        when (it) {
                            is Part21SimpleInstance -> listOf(it.entityName)
                            is Part21ComplexInstance -> it.parts.map { p -> p.entityName }
                        }
                    }.toSet()
            listOf(
                "DATUM_SYSTEM",
                "DATUM_REFERENCE_COMPARTMENT",
                "POSITION_TOLERANCE",
                "FLATNESS_TOLERANCE",
                "COMPOSITE_SHAPE_ASPECT",
            ).forEach { kinds shouldContain it }
        }

        "the check reports a wrong argument count and a compartment description" {
            val built = fixture()
            val tampered =
                built.map {
                    when {
                        it is Part21SimpleInstance && it.entityName == "DATUM_FEATURE" ->
                            it.copy(
                                args = it.args.dropLast(1),
                            )
                        it is Part21SimpleInstance && it.entityName == "DATUM_REFERENCE_COMPARTMENT" ->
                            it.copy(args = listOf(it.args[0], Part21Value.Str("")) + it.args.drop(2))
                        else -> it
                    }
                }
            val found = PmiLayoutCheck.violations(tampered)
            found.any { it.contains("DATUM_FEATURE") && it.contains("arguments") } shouldBe true
            found.any { it.contains("has a description") } shouldBe true
        }

        "the check reports duplicate datum system names" {
            val built =
                fixture().map {
                    if (it is Part21SimpleInstance && it.entityName == "DATUM_SYSTEM") {
                        it.copy(args = listOf(Part21Value.Str("1")) + it.args.drop(1))
                    } else {
                        it
                    }
                }
            PmiLayoutCheck.violations(built).any { it.contains("not unique per part") } shouldBe true
        }
    })
