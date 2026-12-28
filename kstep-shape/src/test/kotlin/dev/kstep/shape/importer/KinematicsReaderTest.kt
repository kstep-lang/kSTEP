package dev.kstep.shape.importer

import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.ASSEMBLY_DEFINITION_ID
import dev.kstep.shape.kinematics.Axis
import dev.kstep.shape.kinematics.FIRST_USAGE_ID
import dev.kstep.shape.kinematics.Joint
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.build
import dev.kstep.shape.kinematics.contextInstances
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

private typealias Doc = List<Part21EntityInstance>

private fun str(value: String) = Part21Value.Str(value)

private fun ref(id: Int) = Part21Value.Ref(id)

private fun num(value: String) = Part21Value.Num(value)

private fun list(vararg values: Part21Value) = Part21Value.ListValue(values.toList())

private fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

private fun products(mechanism: Mechanism): Doc {
    val usages = mechanism.links.flatMap { it.usages }
    return listOf(
        simple(ASSEMBLY_DEFINITION_ID, "PRODUCT_DEFINITION", str("d"), str(""), ref(710), Part21Value.Unset),
        simple(710, "PRODUCT_DEFINITION_FORMATION", str("f"), str(""), ref(720)),
        simple(720, "PRODUCT", str("ASM-ID"), str("ASM"), str(""), list()),
    ) +
        usages.mapIndexed { i, u ->
            simple(
                FIRST_USAGE_ID + i,
                "NEXT_ASSEMBLY_USAGE_OCCURRENCE",
                str(u.id),
                str(u.id),
                str(""),
                ref(ASSEMBLY_DEFINITION_ID),
                ref(750),
                Part21Value.Unset,
            )
        }
}

private fun document(
    mechanism: Mechanism = Axis().mechanism,
    context: Doc = contextInstances(),
): Doc = context + build(mechanism, context) + products(mechanism)

private fun read(doc: Doc): ImportedKinematics = KinematicsReader.read(doc)

private fun Doc.named(name: String): List<Part21SimpleInstance> =
    filterIsInstance<Part21SimpleInstance>().filter { it.entityName == name }

private fun Doc.byId(id: Int): Part21EntityInstance = first { it.id == id }

private fun Doc.simpleById(value: Part21Value): Part21SimpleInstance =
    byId((value as Part21Value.Ref).id) as Part21SimpleInstance

private fun Doc.nextId(): Int = maxOf { it.id } + 1

private fun Doc.replace(
    id: Int,
    change: (Part21SimpleInstance) -> Part21EntityInstance,
): Doc = map { if (it.id == id && it is Part21SimpleInstance) change(it) else it }

private fun Part21SimpleInstance.withArg(
    index: Int,
    value: Part21Value,
) = copy(args = args.mapIndexed { i, a -> if (i == index) value else a })

private fun Doc.setArg(
    id: Int,
    index: Int,
    value: Part21Value,
): Doc = replace(id) { it.withArg(index, value) }

private fun Doc.pair(joint: Int): Part21SimpleInstance =
    simpleById(named("PAIR_REPRESENTATION_RELATIONSHIP")[joint].args[5])

private fun Doc.mechanism(): Part21SimpleInstance = named("MECHANISM_REPRESENTATION").first()

// the metre instead of the millimetre in every context (they all share the unit instance)
private fun Doc.inMetres(): Doc =
    map {
        if (it.id == 1) {
            Part21ComplexInstance(
                1,
                listOf(
                    Part21InstancePart("LENGTH_UNIT", emptyList()),
                    Part21InstancePart("NAMED_UNIT", listOf(Part21Value.Derived)),
                    Part21InstancePart("SI_UNIT", listOf(Part21Value.Unset, Part21Value.Enumeration("METRE"))),
                ),
            )
        } else {
            it
        }
    }

private fun Doc.withUnits(
    contexts: Set<Int>,
    units: List<Int>,
    extra: Doc = emptyList(),
): Doc =
    map { instance ->
        if (instance.id in contexts && instance is Part21ComplexInstance) {
            Part21ComplexInstance(
                instance.id,
                instance.parts.map { part ->
                    if (part.entityName == "GLOBAL_UNIT_ASSIGNED_CONTEXT") {
                        Part21InstancePart(part.entityName, listOf(Part21Value.ListValue(units.map { ref(it) })))
                    } else {
                        part
                    }
                },
            )
        } else {
            instance
        }
    } + extra

private fun Doc.contextIds(): Set<Int> =
    filterIsInstance<Part21ComplexInstance>()
        .filter { c -> c.parts.any { it.entityName == "GLOBAL_UNIT_ASSIGNED_CONTEXT" } }
        .map { it.id }
        .toSet()

private fun complexUnit(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

private val degreeUnits =
    listOf(
        complexUnit(
            20,
            "CONVERSION_BASED_UNIT" to listOf(str("DEGREE"), ref(21)),
            "NAMED_UNIT" to listOf(Part21Value.Unset),
            "PLANE_ANGLE_UNIT" to emptyList(),
        ),
        simple(
            21,
            "PLANE_ANGLE_MEASURE_WITH_UNIT",
            Part21Value.Typed("PLANE_ANGLE_MEASURE", listOf(num("0.017453292519943295"))),
            ref(2),
        ),
    )

private fun assertMatches(
    imported: ImportedKinematics,
    mechanism: Mechanism,
) {
    imported.status shouldBe KinematicsReadStatus.READ
    imported.unrecognised shouldBe 0
    val read = imported.mechanisms.single()
    read.status shouldBe KinematicsReadStatus.READ
    read.name shouldBe mechanism.name
    read.assembly shouldBe "ASM"
    read.links.map { it.name }.toSet() shouldBe mechanism.links.map { it.name }.toSet()
    for (link in mechanism.links) {
        val other = read.links.single { it.name == link.name }
        other.isGround shouldBe link.isGround
        other.components shouldBe link.usages.map { it.id }
    }
    read.joints.size shouldBe mechanism.joints.size
    for ((joint, other) in mechanism.joints.zip(read.joints)) {
        other.status shouldBe KinematicsReadStatus.READ
        other.name shouldBe joint.id
        other.kind shouldBe joint.kind
        read.links[other.fromLink!!].name shouldBe joint.from.name
        read.links[other.toLink!!].name shouldBe joint.to.name
        (other.at!! - joint.at).norm() shouldBe (0.0 plusOrMinus 1e-9)
        (other.axis!! - joint.axis).norm() shouldBe (0.0 plusOrMinus 1e-9)
        if (joint.kind == JointKind.SCREW) other.pitchMm shouldBe joint.pitchMm else other.pitchMm shouldBe null
        val range = joint.range
        if (range == null) {
            other.lower shouldBe null
            other.upper shouldBe null
        } else {
            other.lower!! shouldBe (range.start plusOrMinus 1e-9)
            other.upper!! shouldBe (range.endInclusive plusOrMinus 1e-9)
        }
    }
}

// Reads a broken document: the status, no number on any joint that is not read and no digit of the file in any reason.
private fun check(
    doc: Doc,
    status: KinematicsReadStatus,
): ImportedKinematics {
    val result = read(doc)
    result.status shouldBe status
    for (mechanism in result.mechanisms) {
        for (joint in mechanism.joints.filter { it.status != KinematicsReadStatus.READ }) {
            listOf(joint.at, joint.axis, joint.lower, joint.upper, joint.pitchMm).all { it == null } shouldBe true
        }
        val reasons = listOfNotNull(mechanism.reason) + mechanism.joints.mapNotNull { it.reason }
        // the only numbers in a reason are the fixed limits
        reasons.filterNot { it.startsWith("more than ") }.none { r -> r.any { it.isDigit() } } shouldBe true
    }
    StepImporter.kinematicsWarnings(result).isNotEmpty() shouldBe true
    return result
}

private fun Doc.replacePair(pair: Part21SimpleInstance): Doc = replace(pair.id) { pair }

/** Reading the kinematics back (ADR-0224). No OCCT. */
class KinematicsReaderTest :
    StringSpec({
        val limit = 60.seconds

        "every reversal of from, to and axis reads back the model".config(timeout = limit) {
            val directions = listOf(Vec3.X, Vec3(-1.0, 0.0, 0.0))
            for (bits in 0 until 64) {
                val mechanism =
                    Axis(
                        prismaticReversed = bits and 1 != 0,
                        prismaticAxis = directions[(bits shr 1) and 1],
                        revoluteReversed = bits and 4 != 0,
                        revoluteAxis = directions[(bits shr 3) and 1],
                        screwReversed = bits and 16 != 0,
                        screwAxis = directions[(bits shr 5) and 1],
                    ).mechanism
                assertMatches(read(document(mechanism)), mechanism)
            }
        }

        "a skew axis, a left-handed thread and ranges read back" {
            val skew = Vec3(1.0, -2.0, 3.0).let { it * (1.0 / it.norm()) }
            val mechanism =
                Axis(
                    prismaticAxis = skew,
                    revoluteAxis = skew,
                    screwAxis = skew,
                    pitch = -3.0,
                    slideRange = -10.0..200.0,
                    spindleRange = -90.0..0.0,
                ).mechanism
            assertMatches(read(document(mechanism)), mechanism)
            StepImporter.kinematicsWarnings(read(document(mechanism))) shouldBe emptyList()
        }

        "a screw with a range reads back in degrees" {
            val axis = Axis()
            val nut =
                Joint("nut", JointKind.SCREW, axis.spindle, axis.carriage, axis.at, Vec3.X, 5.0, -360.0..180.0)
            val mechanism =
                Mechanism(
                    axis.assembly,
                    "X axis",
                    listOf(axis.ground, axis.spindle, axis.carriage),
                    listOf(axis.slide, axis.turn, nut),
                    listOf(axis.turn),
                )
            assertMatches(read(document(mechanism)), mechanism)
        }

        "a metre context scales position, translation limit and pitch, not the angle" {
            val mechanism = Axis(slideRange = 0.0..2.0, spindleRange = -90.0..0.0).mechanism
            val joints = read(document(mechanism).inMetres()).mechanisms.single().joints
            joints[0].at shouldBe Vec3(10_000.0, 40_000.0, 40_000.0)
            joints[0].upper shouldBe 2000.0
            joints[1].lower!! shouldBe (-90.0 plusOrMinus 1e-9)
            joints[2].pitchMm shouldBe 5000.0
        }

        "a conversion based degree unit is resolved" {
            var doc = document(Axis(spindleRange = -90.0..0.0).mechanism)
            val pair = doc.pair(1)
            doc = doc.setArg(pair.id, 12, num("-90.")).setArg(pair.id, 13, num("0."))
            doc = doc.withUnits(doc.contextIds(), listOf(1, 20, 3), degreeUnits)
            val joint = read(doc).mechanisms.single().joints[1]
            joint.status shouldBe KinematicsReadStatus.READ
            joint.lower!! shouldBe (-90.0 plusOrMinus 1e-9)
            joint.upper shouldBe 0.0
        }

        "one-sided limits, explicit degrees of freedom and a missing ref_direction" {
            var doc = document(Axis(slideRange = -10.0..200.0).mechanism)
            val slide = doc.pair(0)
            doc = doc.setArg(slide.id, 12, Part21Value.Unset)
            for (i in 6 until 12) {
                doc = doc.setArg(slide.id, i, Part21Value.Enumeration(if (i == 6) "T" else "F"))
            }
            val joint = read(doc).mechanisms.single().joints[0]
            joint.lower shouldBe null
            joint.upper shouldBe 200.0

            // axis Z of a revolute joint with no ref_direction on both frames: X is the default
            var plain = document()
            val spin = plain.pair(1)
            for (i in listOf(3, 4)) plain = plain.setArg((spin.args[i] as Part21Value.Ref).id, 3, Part21Value.Unset)
            val read = read(plain).mechanisms.single().joints[1]
            read.status shouldBe KinematicsReadStatus.READ
            (read.axis!! - Vec3.X).norm() shouldBe (0.0 plusOrMinus 1e-9)
        }

        "a file without kinematics is NONE, a DIMENSION_PAIR is not kinematics" {
            read(emptyList()).status shouldBe KinematicsReadStatus.NONE
            read(listOf(simple(1, "DIMENSION_PAIR", str("x")), simple(2, "ADJACENT_TRIANGLE_PAIR"))).status shouldBe
                KinematicsReadStatus.NONE
        }

        "an unknown kind of pair is listed with its name, the other joints are read".config(timeout = limit) {
            val original = document()
            val slide = original.pair(0)
            for (name in listOf("GEAR_PAIR", "CYLINDRICAL_PAIR_WITH_RANGE", "INVENTED_PAIR")) {
                val result =
                    check(original.replacePair(slide.copy(entityName = name)), KinematicsReadStatus.UNSUPPORTED)
                val joints = result.mechanisms.single().joints
                joints.size shouldBe 3
                joints[0].status shouldBe KinematicsReadStatus.UNSUPPORTED
                joints[0].pairEntity shouldBe name
                joints[0].name shouldBe "slide"
                joints[0].fromLink shouldNotBe null
                joints.drop(1).map { it.status } shouldBe List(2) { KinematicsReadStatus.READ }
                result.unrecognised shouldBe 0
                StepImporter.kinematicsWarnings(result).joinToString() shouldContain name
            }
            val combined =
                original.map {
                    if (it.id != slide.id) {
                        it
                    } else {
                        Part21ComplexInstance(
                            it.id,
                            listOf(
                                Part21InstancePart("ACTUATED_KINEMATIC_PAIR", emptyList()),
                                Part21InstancePart("KINEMATIC_PAIR", listOf(slide.args[5])),
                                Part21InstancePart("PRISMATIC_PAIR", emptyList()),
                            ),
                        )
                    }
                }
            val result = check(combined, KinematicsReadStatus.UNSUPPORTED)
            result.mechanisms
                .single()
                .joints[0]
                .pairEntity shouldBe
                "ACTUATED_KINEMATIC_PAIR+KINEMATIC_PAIR+PRISMATIC_PAIR"
        }

        "kinematic instances that belong to nothing are counted and named" {
            val original = document()
            val free = original.nextId()
            for (name in listOf("REVOLUTE_PAIR", "REVOLUTE_PAIR_VALUE", "MECHANISM_STATE_REPRESENTATION")) {
                val result = check(original + simple(free, name), KinematicsReadStatus.UNSUPPORTED)
                result.unrecognised shouldBe 1
                result.unrecognisedTypes shouldBe listOf(name)
                result.mechanisms.single().status shouldBe KinematicsReadStatus.READ
            }
            val orphan = check(listOf(simple(1, "SCREW_PAIR")), KinematicsReadStatus.UNSUPPORTED)
            orphan.mechanisms shouldBe emptyList()
            orphan.unrecognised shouldBe 1
        }

        "a directed topology is not supported and stays counted" {
            val doc = document()
            val topology = doc.named("KINEMATIC_TOPOLOGY_STRUCTURE").single()
            val result =
                check(
                    doc.replace(topology.id) { it.copy(entityName = "KINEMATIC_TOPOLOGY_DIRECTED_STRUCTURE") },
                    KinematicsReadStatus.UNSUPPORTED,
                )
            result.unrecognisedTypes shouldContain "KINEMATIC_TOPOLOGY_DIRECTED_STRUCTURE"
        }

        "broken structure is invalid".config(timeout = limit) {
            val original = document(Axis(slideRange = -10.0..200.0).mechanism)
            val mechanism = original.mechanism()
            val items = (mechanism.args[1] as Part21Value.ListValue).items
            val topology = original.named("KINEMATIC_TOPOLOGY_STRUCTURE").single()
            val property = original.named("KINEMATIC_PROPERTY_MECHANISM_REPRESENTATION").single()
            val slide = original.pair(0)
            val relationship = original.named("PAIR_REPRESENTATION_RELATIONSHIP")[0]
            val joint = original.simpleById(slide.args[5])
            val rep1 = original.simpleById(relationship.args[3])
            val origin = original.simpleById(original.simpleById(slide.args[3]).args[1])
            val placement = original.simpleById(slide.args[3])
            val free = original.nextId()
            val cases =
                listOf(
                    "one joint more in the topology" to
                        (
                            original.setArg(
                                topology.id,
                                1,
                                Part21Value.ListValue((topology.args[1] as Part21Value.ListValue).items + ref(free)),
                            ) + simple(free, "KINEMATIC_JOINT", str("x"), joint.args[1], joint.args[2])
                        ),
                    "a joint twice" to original.setArg(mechanism.id, 1, Part21Value.ListValue(items + items[0])),
                    "no ground statement" to original.filterNot { it.id == property.id },
                    "two ground statements" to original + property.copy(id = free),
                    "swapped representations" to
                        original.replace(relationship.id) {
                            it.withArg(3, relationship.args[4]).withArg(4, relationship.args[3])
                        },
                    "frame not in the items" to original.setArg(rep1.id, 1, list()),
                    "start equals end" to original.setArg(joint.id, 2, joint.args[1]),
                    "a missing argument" to original.replace(slide.id) { it.copy(args = it.args.dropLast(1)) },
                    "a hanging reference" to original.setArg(slide.id, 3, ref(free)),
                    "a wrongly typed reference" to original.setArg(slide.id, 3, joint.args[1]),
                    "a pair that is the relationship itself" to
                        original.setArg(relationship.id, 5, ref(relationship.id)),
                    "a joint that starts at itself" to original.setArg(joint.id, 1, ref(joint.id)),
                    "an infinite number" to original.setArg(slide.id, 13, num("1.E999")),
                    "an overlong number" to original.setArg(slide.id, 13, num("1".repeat(65))),
                    "a zero axis" to
                        original.setArg(
                            (placement.args[2] as Part21Value.Ref).id,
                            1,
                            list(num("0."), num("0."), num("0.")),
                        ),
                    "a text instead of a coordinate" to
                        original.setArg(origin.id, 1, list(str("1"), str("2"), str("3"))),
                    "lower above upper" to original.setArg(slide.id, 12, num("500.")),
                    "an overflow after the conversion" to original.setArg(slide.id, 13, num("1.E308")).inMetres(),
                    "an explicit freedom that contradicts" to
                        original.setArg(
                            slide.id,
                            7,
                            Part21Value.Enumeration("T"),
                        ),
                    "two length units" to original.withUnits(original.contextIds(), listOf(1, 1, 2)),
                )
            for ((label, doc) in cases) {
                val result = read(doc)
                io.kotest.assertions.withClue(label) { result.status shouldBe KinematicsReadStatus.INVALID }
                check(doc, KinematicsReadStatus.INVALID)
            }
            val screw = original.pair(2)
            check(original.setArg(screw.id, 6, num("0.")), KinematicsReadStatus.INVALID)
        }

        "different frames and different units of the contexts are not supported" {
            val original = document()
            val slide = original.pair(0)
            val second = original.simpleById(slide.args[4])
            val moved =
                original.setArg((second.args[1] as Part21Value.Ref).id, 1, list(num("11."), num("40."), num("40.")))
            val result = check(moved, KinematicsReadStatus.UNSUPPORTED)
            result.mechanisms
                .single()
                .joints[0]
                .status shouldBe KinematicsReadStatus.UNSUPPORTED

            val metre =
                complexUnit(
                    30,
                    "LENGTH_UNIT" to emptyList(),
                    "NAMED_UNIT" to listOf(Part21Value.Derived),
                    "SI_UNIT" to listOf(Part21Value.Unset, Part21Value.Enumeration("METRE")),
                )
            val oneLink = (original.named("RIGID_LINK_REPRESENTATION").first().args[2] as Part21Value.Ref).id
            val mixed =
                check(
                    original.withUnits(setOf(oneLink), listOf(30, 2, 3), listOf(metre)),
                    KinematicsReadStatus.UNSUPPORTED,
                )
            mixed.mechanisms
                .single()
                .joints
                .map { it.status } shouldContain KinematicsReadStatus.UNSUPPORTED
        }

        "limits: mechanisms, joints and components".config(timeout = limit) {
            val original = document()
            val mechanism = original.mechanism()
            val items = (mechanism.args[1] as Part21Value.ListValue).items
            val joints =
                check(
                    original.setArg(mechanism.id, 1, Part21Value.ListValue(List(65) { items[0] })),
                    KinematicsReadStatus.UNSUPPORTED,
                )
            joints.mechanisms.single().reason!! shouldContain "more than 64 joints"
            joints.mechanisms.single().joints shouldBe emptyList()

            val many =
                original +
                    List(8) { mechanism.copy(id = original.nextId() + it) }
            val result = read(many)
            result.status shouldNotBe KinematicsReadStatus.READ
            result.mechanisms.size shouldBe 8
            result.reason!! shouldContain "more than 8 mechanisms"

            val dependent = original.named("CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION").first()
            val relation = original.simpleById(dependent.args[1])
            val usage = original.simpleById(relation.args[2])
            var next = original.nextId()
            val extra = ArrayList<Part21EntityInstance>()
            repeat(4097) {
                val usageId = next++
                val relationId = next++
                val dependentId = next++
                extra += usage.copy(id = usageId)
                extra += relation.withArg(2, ref(usageId)).copy(id = relationId)
                extra += dependent.withArg(1, ref(relationId)).copy(id = dependentId)
            }
            val components = check(original + extra, KinematicsReadStatus.UNSUPPORTED)
            components.mechanisms.single().reason!! shouldContain "more than 4096 components"
            components.mechanisms
                .single()
                .links
                .sumOf { it.components.size } shouldBe 4096
        }

        "a component in two links of a mechanism is invalid" {
            val original = document()
            val dependents = original.named("CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION")
            val first = original.simpleById(dependents[0].args[1])
            val second = original.simpleById(dependents[1].args[1])
            check(original.setArg(second.id, 2, first.args[2]), KinematicsReadStatus.INVALID)
        }

        "control and bidi characters of names are removed, long names are cut" {
            val original = document()
            val link = original.named("KINEMATIC_LINK").first()
            val hostile = "a\u001b\u202Eb\nc" + "x".repeat(10_000)
            val name =
                read(original.setArg(link.id, 0, str(hostile)))
                    .mechanisms
                    .single()
                    .links[0]
                    .name
            name.startsWith("abc") shouldBe true
            name.length shouldBe 253
            // no half surrogate pair at the cut
            val emoji = "x".repeat(255) + String(Character.toChars(0x1F600))
            read(original.setArg(link.id, 0, str(emoji)))
                .mechanisms
                .single()
                .links[0]
                .name shouldBe "x".repeat(255)
        }

        "very many references to a huge name and a long shared item list stay cheap".config(timeout = limit) {
            val original = document()
            val dependent = original.named("CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION").first()
            val relation = original.simpleById(dependent.args[1])
            val usage = original.simpleById(relation.args[2])
            val huge = usage.withArg(0, str("n".repeat(1_000_000)))
            val representation = original.named("RIGID_LINK_REPRESENTATION").first()
            val items = (representation.args[1] as Part21Value.ListValue).items
            var next = original.nextId()
            val extra = ArrayList<Part21EntityInstance>()
            repeat(100_000) { extra += dependent.copy(id = next++) }
            val doc =
                original
                    .replace(usage.id) { huge }
                    .setArg(representation.id, 1, Part21Value.ListValue(items + List(100_000) { items[0] })) + extra
            val result = read(doc)
            result.status shouldBe KinematicsReadStatus.INVALID
        }

        "the checkpoint can stop the reader" {
            shouldThrow<IllegalStateException> {
                KinematicsReader.read(document()) { error("stop") }
            }
        }

        "examine turns a failure into INVALID and notRead says why" {
            val failing = ImportedKinematicsReader.notRead("nothing")
            failing.status shouldBe KinematicsReadStatus.NOT_READ
            failing.reason shouldBe "nothing"
            StepImporter.kinematicsWarnings(failing).single() shouldContain "unknown whether the file contains"
            ImportedKinematicsReader.examine(document(), null).status shouldBe KinematicsReadStatus.READ
        }

        "a limit of 2 pi is converted to degrees" {
            val doc = document(Axis(spindleRange = -90.0..0.0).mechanism)
            val spin = doc.pair(1)
            val joint = read(doc.setArg(spin.id, 12, num((-2 * PI).toString()))).mechanisms.single().joints[1]
            joint.lower!! shouldBe (-360.0 plusOrMinus 1e-9)
        }
    })
