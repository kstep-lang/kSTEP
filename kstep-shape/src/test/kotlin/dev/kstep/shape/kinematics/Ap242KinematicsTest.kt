package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Vec3
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EncodingException
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val CONTEXT_ID = 5
private const val START = 1000

private fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

private fun complex(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

private fun enumeration(name: String) = Part21Value.Enumeration(name)

// A geometric context as OCCT writes it: millimetre, radian, steradian and one uncertainty.
private fun contextInstances(
    lengthPrefix: Part21Value = enumeration("MILLI"),
    angle: Part21Value = Part21Value.Unset,
): List<Part21EntityInstance> =
    listOf(
        complex(
            1,
            "LENGTH_UNIT" to emptyList(),
            "NAMED_UNIT" to listOf(Part21Value.Derived),
            "SI_UNIT" to listOf(lengthPrefix, enumeration("METRE")),
        ),
        complex(
            2,
            "NAMED_UNIT" to listOf(Part21Value.Derived),
            "PLANE_ANGLE_UNIT" to emptyList(),
            "SI_UNIT" to listOf(angle, enumeration("RADIAN")),
        ),
        complex(
            3,
            "NAMED_UNIT" to listOf(Part21Value.Derived),
            "SI_UNIT" to listOf(Part21Value.Unset, enumeration("STERADIAN")),
            "SOLID_ANGLE_UNIT" to emptyList(),
        ),
        simple(4, "UNCERTAINTY_MEASURE_WITH_UNIT"),
        complex(
            CONTEXT_ID,
            "GEOMETRIC_REPRESENTATION_CONTEXT" to listOf(Part21Value.Num("3")),
            "GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT" to listOf(Part21Value.ListValue(listOf(Part21Value.Ref(4)))),
            "GLOBAL_UNIT_ASSIGNED_CONTEXT" to
                listOf(Part21Value.ListValue((1..3).map { Part21Value.Ref(it) })),
            "REPRESENTATION_CONTEXT" to listOf(Part21Value.Str(""), Part21Value.Str("")),
        ),
    )

private fun geometricUsages(mechanism: Mechanism): List<NextAssemblyUsageOccurrence> =
    mechanism.links.flatMap { it.usages }

private fun build(
    mechanism: Mechanism,
    context: List<Part21EntityInstance> = contextInstances(),
): List<Part21EntityInstance> {
    val usages = IdentityHashMap<NextAssemblyUsageOccurrence, KinematicUsage>()
    geometricUsages(mechanism).forEachIndexed { i, u ->
        usages[u] = KinematicUsage(RigidPlacement(Vec3(i.toDouble(), 2.0, 3.0)), 900 + i, 800 + i)
    }
    return Ap242Kinematics.build(
        listOf(mechanism),
        KinematicsContext(
            startId = START,
            byId = context.associateBy { it.id },
            sharedContextId = CONTEXT_ID,
            productDefinitionId = { 700 },
            usageId = { 701 },
            usages = usages,
        ),
    )
}

/** Reading helpers over the written block. */
private class Block(
    val instances: List<Part21EntityInstance>,
) {
    private val byId = instances.associateBy { it.id }

    fun named(name: String): List<Part21SimpleInstance> =
        instances.filterIsInstance<Part21SimpleInstance>().filter { it.entityName == name }

    fun complexes(part: String): List<Part21ComplexInstance> =
        instances.filterIsInstance<Part21ComplexInstance>().filter { c -> c.parts.any { it.entityName == part } }

    fun simpleAt(value: Part21Value): Part21SimpleInstance =
        byId.getValue((value as Part21Value.Ref).id) as Part21SimpleInstance

    fun text(value: Part21Value): String = (value as Part21Value.Str).text

    fun number(value: Part21Value): Double = (value as Part21Value.Num).lexeme.toDouble()

    fun ids(value: Part21Value): List<Int> = (value as Part21Value.ListValue).items.map { (it as Part21Value.Ref).id }

    fun vector(value: Part21Value): Vec3 {
        val c = (simpleAt(value).args[1] as Part21Value.ListValue).items.map { number(it) }
        return Vec3(c[0], c[1], c[2])
    }

    fun pairs(): List<Part21SimpleInstance> =
        instances.filterIsInstance<Part21SimpleInstance>().filter { "_PAIR" in it.entityName }
}

/** The frame of a written `AXIS2_PLACEMENT_3D`. */
private class Frame(
    val origin: Vec3,
    val z: Vec3,
    val x: Vec3,
) {
    val y: Vec3 = z cross x

    fun toLocal(p: Vec3): Vec3 = (p - origin).let { Vec3(it dot x, it dot y, it dot z) }

    fun toWorld(p: Vec3): Vec3 = origin + x * p.x + y * p.y + z * p.z
}

private fun Block.frame(value: Part21Value): Frame {
    val axis = simpleAt(value)
    return Frame(vector(axis.args[1]), vector(axis.args[2]), vector(axis.args[3]))
}

/** The motion that a pair of the file describes at [q] (mm or radians), in the coordinates of the frame. */
private fun pairMotion(
    entity: String,
    pitch: Double?,
    q: Double,
    p: Vec3,
): Vec3 {
    if (entity.startsWith("PRISMATIC")) return p + Vec3(q, 0.0, 0.0)
    val turned = Vec3(p.x * cos(q) - p.y * sin(q), p.x * sin(q) + p.y * cos(q), p.z)
    return if (entity.startsWith("SCREW")) turned + Vec3(0.0, 0.0, requireNotNull(pitch) * q / (2 * PI)) else turned
}

private val probes =
    listOf(Vec3.ZERO, Vec3(100.0, 0.0, 0.0), Vec3(0.0, 100.0, 0.0), Vec3(0.0, 0.0, 100.0), Vec3(1.0, 2.0, 3.0))

/**
 * Independent motion check: for every position the solver finds, the motion written in the file (frames, pair kind,
 * value) takes the "from" link to the "to" link exactly as the solver does.
 */
private fun agreesWithSolver(axis: Axis) {
    val mechanism = axis.mechanism
    val block = Block(build(mechanism))
    val relationships = block.named("PAIR_REPRESENTATION_RELATIONSHIP")
    relationships.size shouldBe mechanism.joints.size
    val requests =
        listOf("slide" to 37.0, "spin" to 123.0, "nut" to -271.0)
    for ((requested, value) in requests) {
        val solved = MechanismSolver.solve(mechanism, JointPosition(requested, value))
        for ((index, joint) in mechanism.joints.withIndex()) {
            val relationship = relationships[index]
            val pair = block.simpleAt(relationship.args[5])
            block.text(pair.args[0]) shouldBe joint.id
            val from = block.text(block.simpleAt(block.simpleAt(relationship.args[3]).args[3]).args[0])
            val to = block.text(block.simpleAt(block.simpleAt(relationship.args[4]).args[3]).args[0])
            from shouldBe joint.from.name
            to shouldBe joint.to.name
            val frame1 = block.frame(pair.args[3])
            val frame2 = block.frame(pair.args[4])
            val pitch = if (pair.entityName.startsWith("SCREW")) block.number(pair.args[6]) else null
            val raw = solved.values.getValue(joint.id)
            val q = if (joint.kind == JointKind.PRISMATIC) raw else raw * PI / 180.0
            for (p in probes) {
                val expected = solved.motionOf(joint.to).apply(p)
                val moved = frame1.toWorld(pairMotion(pair.entityName, pitch, q, frame2.toLocal(p)))
                (expected - solved.motionOf(joint.from).apply(moved)).norm() shouldBeLessThan 1e-6
            }
        }
    }
}

private fun refused(
    contains: String,
    action: () -> Unit,
) {
    val e = shouldThrow<KinematicsException> { action() }
    e.code shouldBe KStepKinematicsCodes.NOT_EXPORTABLE
    e.message.orEmpty() shouldContain contains
}

private val header =
    Part21Header(
        fileName = "k.step",
        timestamp = "2026-01-01T00:00:00",
        schemaIdentifiers = listOf("placeholder"),
    )

/** The entities of the kinematic block (ADR-0221). */
class Ap242KinematicsTest :
    StringSpec({
        "names, argument counts and argument order of the pairs, with and without a range" {
            val block = Block(build(Axis().mechanism))
            block.pairs().map { it.entityName to it.args.size } shouldBe
                listOf("PRISMATIC_PAIR" to 12, "REVOLUTE_PAIR" to 12, "SCREW_PAIR" to 7)
            val ranged = Block(build(Axis(slideRange = -10.0..200.0, spindleRange = -90.0..0.0).mechanism))
            ranged.pairs().map { it.entityName to it.args.size } shouldBe
                listOf("PRISMATIC_PAIR_WITH_RANGE" to 14, "REVOLUTE_PAIR_WITH_RANGE" to 14, "SCREW_PAIR" to 7)
            val prismatic = ranged.pairs()[0]
            prismatic.args[0] shouldBe Part21Value.Str("slide")
            prismatic.args[1] shouldBe Part21Value.Derived
            prismatic.args[2] shouldBe Part21Value.Unset
            ranged.simpleAt(prismatic.args[3]).entityName shouldBe "AXIS2_PLACEMENT_3D"
            ranged.simpleAt(prismatic.args[4]).entityName shouldBe "AXIS2_PLACEMENT_3D"
            ranged.simpleAt(prismatic.args[5]).entityName shouldBe "KINEMATIC_JOINT"
            prismatic.args.subList(6, 12) shouldBe List(6) { Part21Value.Derived }
            ranged.number(prismatic.args[12]) shouldBe -10.0
            ranged.number(prismatic.args[13]) shouldBe 200.0
            val revolute = ranged.pairs()[1]
            ranged.number(revolute.args[12]) shouldBe (-PI / 2).plusOrMinus(1e-12)
            ranged.number(revolute.args[13]) shouldBe 0.0
            ranged.number(ranged.pairs()[2].args[6]) shouldBe 5.0
        }

        "a screw with a range has nine arguments in radians and a negative pitch is written as it is" {
            val axis = Axis(pitch = -2.5)
            val ranged =
                Joint(
                    "nut",
                    JointKind.SCREW,
                    axis.spindle,
                    axis.carriage,
                    axis.at,
                    Vec3.X,
                    -2.5,
                    -360.0..180.0,
                )
            val mechanism =
                Mechanism(
                    axis.assembly,
                    "X axis",
                    listOf(axis.ground, axis.spindle, axis.carriage),
                    listOf(axis.slide, axis.turn, ranged),
                    listOf(axis.turn),
                )
            val block = Block(build(mechanism))
            val screw = block.named("SCREW_PAIR_WITH_RANGE").single()
            screw.args.size shouldBe 9
            block.number(screw.args[6]) shouldBe -2.5
            block.number(screw.args[7]) shouldBe (-2 * PI).plusOrMinus(1e-12)
            block.number(screw.args[8]) shouldBe PI.plusOrMinus(1e-12)
        }

        "topology, contexts, associations and base follow the rules of the mapping" {
            val block = Block(build(Axis().mechanism))
            val joints = block.named("KINEMATIC_JOINT").map { it.id }
            val topology = block.named("KINEMATIC_TOPOLOGY_STRUCTURE").single()
            block.ids(topology.args[1]) shouldBe joints
            val relationships = block.named("PAIR_REPRESENTATION_RELATIONSHIP")
            relationships.map { it.args.size } shouldBe List(3) { 6 }
            relationships.map { block.simpleAt(it.args[5]).args[5] } shouldBe joints.map { Part21Value.Ref(it) }
            val mechanism = block.named("MECHANISM_REPRESENTATION").single()
            block.ids(mechanism.args[1]) shouldBe relationships.map { it.id }

            // one context per link, and every representation of a link uses the context of that link
            val contexts = block.complexes("GLOBAL_UNIT_ASSIGNED_CONTEXT").map { it.id }
            contexts.size shouldBe 3
            contexts.toSet().size shouldBe 3
            val representations = block.named("RIGID_LINK_REPRESENTATION")
            representations.size shouldBe 6
            representations.groupBy { it.args[3] }.values.forEach { perLink ->
                perLink.map { it.args[2] }.toSet().size shouldBe 1
            }

            // at most one shape association per link representation
            val associations = block.complexes("KINEMATIC_LINK_REPRESENTATION_ASSOCIATION")
            associations.size shouldBe 3
            associations.map { it.parts[1].args[2] }.toSet().size shouldBe 3
            associations.forEach { c -> c.parts.map { it.entityName } shouldBe c.parts.map { it.entityName }.sorted() }
            block.named("CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION").size shouldBe 3
            block.named("ITEM_DEFINED_TRANSFORMATION").map { it.args[3] } shouldBe
                listOf(900, 901, 902).map { Part21Value.Ref(it) }

            val property = block.named("KINEMATIC_PROPERTY_MECHANISM_REPRESENTATION").single()
            val base = property.args[2]
            relationships.count { it.args[3] == base || it.args[4] == base } shouldBe 2
            block.text(block.simpleAt(base).args[0]) shouldBe "ground"
            mechanism.args[2] shouldBe block.simpleAt(base).args[2]
            block.named("PRODUCT_DEFINITION_KINEMATICS").single().args[2] shouldBe Part21Value.Ref(700)
        }

        "ids are consecutive from the start id, the same input gives the same bytes and there is no negative zero" {
            val axis = Axis(prismaticAxis = Vec3(-1.0, 0.0, 0.0), revoluteAxis = Vec3(-1.0, 0.0, 0.0))
            val first = build(axis.mechanism)
            first.map { it.id } shouldBe (START until START + first.size).toList()
            val text = Part21Document(header, first).render()
            Part21Document(header, build(axis.mechanism)).render() shouldBe text
            Regex("-0\\.(?![0-9])|-0\\.0(?![0-9])").findAll(text).toList().shouldBeEmpty()
        }

        "the written motion agrees with the solver for every reversal of from, to and axis" {
            val directions = listOf(Vec3.X, Vec3(-1.0, 0.0, 0.0))
            for (bits in 0 until 64) {
                agreesWithSolver(
                    Axis(
                        prismaticReversed = bits and 1 != 0,
                        prismaticAxis = directions[(bits shr 1) and 1],
                        revoluteReversed = bits and 4 != 0,
                        revoluteAxis = directions[(bits shr 3) and 1],
                        screwReversed = bits and 16 != 0,
                        screwAxis = directions[(bits shr 5) and 1],
                    ),
                )
            }
        }

        "the written motion agrees with the solver for a skew axis and a left-handed thread" {
            val skew = Vec3(1.0, -2.0, 3.0).let { it * (1.0 / it.norm()) }
            for (pitch in listOf(5.0, -3.0)) {
                agreesWithSolver(Axis(prismaticAxis = skew, revoluteAxis = skew, screwAxis = skew, pitch = pitch))
                agreesWithSolver(
                    Axis(prismaticAxis = skew * -1.0, revoluteAxis = skew, screwAxis = skew * -1.0, pitch = pitch),
                )
            }
        }

        "perpendicular is a unit vector at right angles to the axis" {
            for (axis in listOf(Vec3.X, Vec3.Y, Vec3.Z, Vec3(1.0, 1.0, 1.0) * (1.0 / Vec3(1.0, 1.0, 1.0).norm()))) {
                val side = Ap242Kinematics.perpendicular(axis)
                side.norm() shouldBe 1.0.plusOrMinus(1e-12)
                (side dot axis) shouldBe 0.0.plusOrMinus(1e-12)
            }
        }

        "refused: a mechanism without a joint" {
            val bed = PlacementFixtures.usage("U-BED", PlacementFixtures.pd("A"), PlacementFixtures.pd("B"))
            val mechanism =
                Mechanism(
                    PlacementFixtures.pd("ASM"),
                    "M",
                    listOf(Link("g", listOf(bed), true)),
                    emptyList(),
                    emptyList(),
                )
            refused("no joint") { Ap242Kinematics.check(listOf(mechanism), listOf(bed)) }
        }

        "refused: a range without width, also one that only loses its width in radians" {
            val flat = Axis(slideRange = 0.0..0.0).mechanism
            refused("without width") { Ap242Kinematics.check(listOf(flat), geometricUsages(flat)) }
            val tiny = Axis(spindleRange = -Double.MIN_VALUE..0.0).mechanism
            refused("without width") { Ap242Kinematics.check(listOf(tiny), geometricUsages(tiny)) }
        }

        "refused: a component of a link without geometry, named in the message" {
            val axis = Axis()
            refused("U-CAR") { Ap242Kinematics.check(listOf(axis.mechanism), listOf(axis.bedUsage, axis.rodUsage)) }
        }

        "refused: a joint too far away for a placement, without a number in the message" {
            val far = Axis(at = Vec3(2e9, 0.0, 0.0)).mechanism
            val e =
                shouldThrow<KinematicsException> {
                    Ap242Kinematics.check(listOf(far), geometricUsages(far))
                }
            e.code shouldBe KStepKinematicsCodes.NOT_EXPORTABLE
            e.message.orEmpty().any { it.isDigit() } shouldBe false
        }

        "refused: units other than one millimetre and one radian" {
            val mechanism = Axis().mechanism
            refused("millimetre") { build(mechanism, contextInstances(lengthPrefix = Part21Value.Unset)) }
            refused("radian") { build(mechanism, contextInstances(angle = enumeration("MILLI"))) }
        }

        "hostile names survive writing and reading unchanged" {
            val nasty = "a'b\\c');#1=X( ${'ä'} ${String(Character.toChars(0x1F600))}"
            val assembly = PlacementFixtures.pd("ASM")
            val bed = PlacementFixtures.usage(nasty, assembly, PlacementFixtures.pd("BED"))
            val car = PlacementFixtures.usage("U-CAR", assembly, PlacementFixtures.pd("CAR"))
            val ground = Link("g $nasty", listOf(bed), true)
            val moving = Link("c $nasty", listOf(car), false)
            val joint = Joint("j", JointKind.PRISMATIC, ground, moving, Vec3.ZERO, Vec3.X, null, null)
            val mechanism = Mechanism(assembly, "m $nasty", listOf(ground, moving), listOf(joint), emptyList())
            val built = build(mechanism)
            val read = Part21Reader.readRawDocument(Part21Document(header, built).render(), Part21ReadMode.TOLERANT)
            read.instances.size shouldBe built.size
            val block = Block(read.instances)
            block.named("KINEMATIC_LINK").map { block.text(it.args[0]) } shouldBe listOf("g $nasty", "c $nasty")
            block.text(block.named("MECHANISM_REPRESENTATION").single().args[0]) shouldBe "m $nasty"
            block.text(block.named("PRODUCT_DEFINITION_RELATIONSHIP_KINEMATICS").first().args[0]) shouldBe nasty
        }

        "a bidirectional control character in a name is refused by the writer" {
            val assembly = PlacementFixtures.pd("ASM")
            val bed = PlacementFixtures.usage("U-BED", assembly, PlacementFixtures.pd("BED"))
            val car = PlacementFixtures.usage("U-CAR", assembly, PlacementFixtures.pd("CAR"))
            val ground = Link("g\u202E", listOf(bed), true)
            val moving = Link("c", listOf(car), false)
            val joint = Joint("j", JointKind.PRISMATIC, ground, moving, Vec3.ZERO, Vec3.X, null, null)
            val mechanism = Mechanism(assembly, "m", listOf(ground, moving), listOf(joint), emptyList())
            shouldThrow<Part21EncodingException> { Part21Document(header, build(mechanism)).render() }
        }
    })
