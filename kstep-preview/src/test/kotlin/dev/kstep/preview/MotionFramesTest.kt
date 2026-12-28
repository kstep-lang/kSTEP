package dev.kstep.preview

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
import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Rotation
import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.Joint
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.JointPosition
import dev.kstep.shape.kinematics.Link
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.MechanismPlacements
import dev.kstep.shape.kinematics.MechanismSolver
import dev.kstep.shape.kinematics.Travel
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.math.abs

private class Parts {
    private val app = applicationContext { application = "config control" }.getOrThrow()
    private val prod =
        productContext {
            name = "engineering"
            frameOfReference = app
            disciplineType = "mechanical"
        }.getOrThrow()
    private val def =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = app
            lifeCycleStage = "design"
        }.getOrThrow()

    fun part(id: String): ProductDefinition {
        val p =
            product(id) {
                name = id
                frameOfReference = setOf(prod)
            }.getOrThrow()
        val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
        return productDefinition("$id-D") {
            formation = f
            frameOfReference = def
        }.getOrThrow()
    }

    fun usage(
        id: String,
        parent: ProductDefinition,
        child: ProductDefinition,
    ): NextAssemblyUsageOccurrence =
        nextAssemblyUsageOccurrence(id) {
            name = id
            relatingProductDefinition = parent
            relatedProductDefinition = child
        }.getOrThrow()
}

private class Scene(
    val roots: List<Any>,
    val shaped: List<ProductDefinition>,
    val placements: List<UsagePlacement>,
    val mechanisms: List<Mechanism>,
) {
    val instances: List<PlacedInstance> =
        AssemblyInstanceExpander.expand(roots, shaped, placements).instances
    val partOfInstance = IntArray(instances.size) { it }

    fun frames(
        withholds: Boolean = false,
        partOf: IntArray = partOfInstance,
        parts: Int = instances.size,
    ) = motionFrames(mechanisms, roots, shaped, placements, instances, partOf, parts, withholds)
}

/** Bed, spindle and carriage of a screw driven axis, inside a placed and rotated assembly. */
private fun screwAxis(
    slide: ClosedFloatingPointRange<Double>? = 0.0..10.0,
    nested: Boolean = false,
): Scene {
    val p = Parts()
    val machine = p.part("MACHINE")
    val axis = p.part("AXIS")
    val bed = p.part("BED")
    val spindle = p.part("SPINDLE")
    val carriage = p.part("CARRIAGE")
    val uAxis = p.usage("U-AXIS", machine, axis)
    val uBed = p.usage("U-BED", axis, bed)
    val uRod = p.usage("U-SPINDLE", axis, spindle)
    val uCar = p.usage("U-CARRIAGE", axis, carriage)
    val ground = Link("ground", listOf(uBed), true)
    val rod = Link("spindle", listOf(uRod), false)
    val sled = Link("carriage", listOf(uCar), false)
    val at = Vec3(10.0, 40.0, 40.0)
    val prismatic = Joint("slide", JointKind.PRISMATIC, ground, sled, at, Vec3.X, null, slide)
    val motor = Joint("spindle", JointKind.REVOLUTE, ground, rod, at, Vec3.X, null, -18000.0..18000.0)
    val nut = Joint("nut", JointKind.SCREW, rod, sled, at, Vec3.X, 5.0, null)
    val mechanism =
        Mechanism(axis, "x", listOf(ground, rod, sled), listOf(prismatic, motor, nut), listOf(motor))
    val roots: List<Any> =
        if (nested) listOf(uAxis, uBed, uRod, uCar) else listOf(uBed, uRod, uCar)
    val placements =
        listOfNotNull(
            UsagePlacement(uAxis, RigidPlacement(Vec3(100.0, 5.0, 0.0), Rotation.about(Vec3.Z, 90.0)))
                .takeIf { nested },
            UsagePlacement(uCar, RigidPlacement(Vec3(20.0, 10.0, 21.0), Rotation.about(Vec3.X, 30.0))),
        )
    return Scene(roots, listOf(bed, spindle, carriage), placements, listOf(mechanism))
}

/** A turning arm with its pivot [far] mm away, and a slide: two freedoms of one mechanism. */
private fun farArm(
    far: Double,
    slideRange: ClosedFloatingPointRange<Double>? = 0.0..10.0,
): Scene {
    val p = Parts()
    val axis = p.part("AXIS")
    val bed = p.part("BED")
    val arm = p.part("ARM")
    val car = p.part("CAR")
    val uBed = p.usage("U-BED", axis, bed)
    val uArm = p.usage("U-ARM", axis, arm)
    val uCar = p.usage("U-CAR", axis, car)
    val ground = Link("ground", listOf(uBed), true)
    val turning = Link("arm", listOf(uArm), false)
    val sled = Link("car", listOf(uCar), false)
    val turn = Joint("turn", JointKind.REVOLUTE, ground, turning, Vec3(far, 0.0, 0.0), Vec3.Z, null, 0.0..360.0)
    val slide = Joint("slide", JointKind.PRISMATIC, ground, sled, Vec3.ZERO, Vec3.X, null, slideRange)
    val mechanism = Mechanism(axis, "m", listOf(ground, turning, sled), listOf(turn, slide), emptyList())
    return Scene(listOf(uBed, uArm, uCar), listOf(bed, arm, car), emptyList(), listOf(mechanism))
}

private fun apply(
    m: DoubleArray,
    p: Vec3,
) = Vec3(
    m[0] * p.x + m[1] * p.y + m[2] * p.z + m[3],
    m[4] * p.x + m[5] * p.y + m[6] * p.z + m[7],
    m[8] * p.x + m[9] * p.y + m[10] * p.z + m[11],
)

private fun checkAgainstSolver(
    scene: Scene,
    freedom: PreviewFreedom,
    stop: PreviewStop,
) {
    val solved = MechanismSolver.solve(scene.mechanisms.single(), JointPosition(freedom.joint, stop.v))
    val moved = MechanismPlacements.at(solved, scene.roots, scene.shaped, scene.placements)
    val expected = AssemblyInstanceExpander.expand(scene.roots, scene.shaped, moved).instances
    scene.instances.forEachIndexed { i, instance ->
        val group = freedom.partGroup[i]
        for (local in listOf(Vec3.ZERO, Vec3(30.0, 0.0, 0.0), Vec3(0.0, 30.0, 0.0), Vec3(0.0, 0.0, 30.0))) {
            val start = instance.placement.apply(local)
            val shown = if (group < 0) start else apply(stop.matrices[group], start)
            (shown - expected[i].placement.apply(local)).norm() shouldBeLessThan 1e-6
        }
    }
}

class MotionFramesTest :
    StringSpec({
        "the stops of a screw pair agree with the solver at start, one step, middle and end" {
            for (nested in listOf(false, true)) {
                val scene = screwAxis(nested = nested)
                val freedom =
                    scene
                        .frames()
                        .shouldNotBeNull()
                        .freedoms
                        .single()
                freedom.partGroup[0] shouldBe -1
                freedom.stops.first().v shouldBe 0.0
                freedom.stops.last().v shouldBe freedom.stops.maxOf { it.v }
                for (i in listOf(0, 1, freedom.stops.size / 2, freedom.stops.lastIndex)) {
                    checkAgainstSolver(scene, freedom, freedom.stops[i])
                }
                freedom.joints.single { it.id == freedom.joint }.perUnit shouldBe 1.0
                freedom.joints.shouldHaveSize(3)
            }
        }

        "a range through zero has exactly one start stop with the identity" {
            val freedom =
                screwAxis(slide = -5.0..10.0)
                    .frames()
                    .shouldNotBeNull()
                    .freedoms
                    .single()
            val zero = freedom.stops.filter { abs(it.v) < 1e-6 }
            zero.shouldHaveSize(1)
            zero.single().matrices.forEach {
                it.toList() shouldBe listOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
            }
        }

        "withheld values, no mechanism and no part list give nothing" {
            val scene = screwAxis()
            scene.frames(withholds = true).shouldBeNull()
            scene.frames(parts = 0).shouldBeNull()
            scene.frames(parts = 4097).shouldBeNull()
            motionFrames(
                emptyList(),
                scene.roots,
                scene.shaped,
                scene.placements,
                scene.instances,
                scene.partOfInstance,
                3,
                false,
            ).shouldBeNull()
        }

        "a freedom without a moving part or without a range says why" {
            val scene = screwAxis()
            val vanished = scene.frames(partOf = intArrayOf(0, -1, -1), parts = 1).shouldNotBeNull()
            vanished.freedoms.shouldHaveSize(0)
            vanished.notDrivable.single().reason shouldBe MotionRefusal.NO_PARTS
            val motion = farArm(1e3, slideRange = null).frames().shouldNotBeNull()
            motion.freedoms.map { it.joint } shouldBe listOf("turn")
            motion.notDrivable.single().reason shouldBe MotionRefusal.NO_RANGE
        }

        "a failure at a middle position refuses only that freedom" {
            // 6e8 mm breaks the placement limit of 1e9, 6e6 mm the limit of 1e7 on the matrix; both ends are fine.
            for (far in listOf(6e8, 6e6)) {
                val motion = farArm(far).frames().shouldNotBeNull()
                motion.freedoms.map { it.joint } shouldBe listOf("slide")
                motion.notDrivable.single().joint shouldBe "turn"
                motion.notDrivable.single().reason shouldBe MotionRefusal.PLACEMENT_LIMIT
            }
            farArm(1e3)
                .frames()
                .shouldNotBeNull()
                .freedoms
                .shouldHaveSize(2)
        }

        "the step is 1, 2 or 5 times a power of ten and the values keep the ends and zero" {
            motionStops(0.0, 10.0, 361).let {
                it.first() shouldBe 0.0
                it.last() shouldBe 10.0
                it[1] shouldBe 0.05
                it.size shouldBe 201
            }
            motionStops(-7.3, 12.1, 9).toList() shouldBe listOf(-7.3, -5.0, 0.0, 5.0, 10.0, 12.1)
            motionStops(0.0, 360.0, 361).size shouldBe 361
            for ((from, to) in listOf(0.0 to 1e-12, -1e9 to 1e9, 0.0 to 1e-300, -1e-3 to 250.0)) {
                for (max in listOf(3, 9, 361)) {
                    val values = motionStops(from, to, max)
                    values.size shouldBeLessThanOrEqual max
                    values.toList().zipWithNext().all { (a, b) -> b > a } shouldBe true
                }
            }
            motionStops(1.0, 2.0, 100).size shouldBe 0
            motionStops(0.0, Double.POSITIVE_INFINITY, 100).size shouldBe 0
            motionStops(0.0, 0.0, 100).size shouldBe 0
        }

        "more than four freedoms: the rest is refused as too large" {
            val p = Parts()
            val axis = p.part("AXIS")
            val bed = p.part("BED")
            val uBed = p.usage("U-BED", axis, bed)
            val ground = Link("ground", listOf(uBed), true)
            val sleds =
                (1..5).map { i ->
                    val usage = p.usage("U-$i", axis, p.part("P$i"))
                    usage to Link("l$i", listOf(usage), false)
                }
            val joints =
                sleds.mapIndexed { i, (_, link) ->
                    Joint("j$i", JointKind.PRISMATIC, ground, link, Vec3.ZERO, Vec3.X, null, 0.0..10.0)
                }
            val mechanism =
                Mechanism(axis, "m", listOf(ground) + sleds.map { it.second }, joints, emptyList())
            val shaped = listOf(bed) + sleds.map { it.first.relatedProductDefinition as ProductDefinition }
            val scene = Scene(listOf(uBed) + sleds.map { it.first }, shaped, emptyList(), listOf(mechanism))
            val motion = scene.frames().shouldNotBeNull()
            motion.freedoms.shouldHaveSize(4)
            motion.notDrivable.single().reason shouldBe MotionRefusal.TOO_LARGE
        }

        "the joint lists stay within the 64 entries the desktop reads" {
            val p = Parts()
            val bed = p.part("BED")
            // One mechanism holds at most 64 links, so more than 64 other freedoms need two of them.
            val built =
                (1..2).map { m ->
                    val axis = p.part("AXIS$m")
                    val uBed = p.usage("U-BED$m", axis, bed)
                    val ground = Link("ground$m", listOf(uBed), true)
                    val sleds =
                        (1..40).map { i ->
                            val usage = p.usage("U-$m-$i", axis, p.part("P$m-$i"))
                            usage to Link("l$m-$i", listOf(usage), false)
                        }
                    val joints =
                        sleds.mapIndexed { i, (_, link) ->
                            Joint("j$m-$i", JointKind.PRISMATIC, ground, link, Vec3.ZERO, Vec3.X, null, 0.0..10.0)
                        }
                    val mechanism =
                        Mechanism(axis, "m$m", listOf(ground) + sleds.map { it.second }, joints, emptyList())
                    mechanism to (listOf(uBed) + sleds.map { it.first })
                }
            val usages = built.flatMap { it.second }
            val shaped =
                listOf(bed) + usages.map { it.relatedProductDefinition as ProductDefinition }.filter { it !== bed }
            val scene = Scene(usages, shaped, emptyList(), built.map { it.first })
            val freedoms = scene.frames().shouldNotBeNull().freedoms
            freedoms.shouldHaveSize(4)
            for (freedom in freedoms) freedom.held.shouldHaveSize(64)
        }

        "even values keep both ends exactly and grow strictly" {
            for ((from, to) in listOf(0.0 to 250.0, -18000.0 to 0.0, -7.3 to 12.1, 0.1 to 0.3)) {
                for (count in listOf(2, 3, 150, 600)) {
                    val values = evenValues(from, to, count)
                    values.size shouldBe count
                    values.first() shouldBe from
                    values.last() shouldBe to
                    values.toList().zipWithNext().all { (a, b) -> b > a } shouldBe true
                }
            }
            shouldThrow<IllegalArgumentException> { evenValues(0.0, 1.0, 1) }
            shouldThrow<IllegalArgumentException> { evenValues(1.0, 1.0, 3) }
        }

        "the even values give the matrices of the desktop stops with the same value" {
            val scene = screwAxis()
            val travel = Travel.of(scene.mechanisms, null)
            val video = motionAtEvenValues(travel, scene.roots, scene.shaped, scene.placements, scene.instances, 3)
            val desktop =
                scene
                    .frames()
                    .shouldNotBeNull()
                    .freedoms
                    .single()
            video.partGroup.toList() shouldBe desktop.partGroup.toList()
            video.stops.map { it.v } shouldBe listOf(0.0, 5.0, 10.0)
            for (stop in video.stops) {
                val same = desktop.stops.single { it.v == stop.v }
                stop.matrices.map { it.toList() } shouldBe same.matrices.map { it.toList() }
                checkAgainstSolver(scene, video, stop)
            }
        }
    })
