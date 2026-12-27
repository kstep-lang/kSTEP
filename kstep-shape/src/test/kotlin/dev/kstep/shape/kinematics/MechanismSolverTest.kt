package dev.kstep.shape.kinematics

import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Rotation
import dev.kstep.shape.Vec3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.random.Random

private fun distance(
    a: Vec3,
    b: Vec3,
): Double = (a - b).norm()

private fun samePlacement(
    a: RigidPlacement,
    b: RigidPlacement,
) {
    for (p in listOf(Vec3.ZERO, Vec3(100.0, 0.0, 0.0), Vec3(0.0, 100.0, 0.0), Vec3(0.0, 0.0, 100.0))) {
        distance(a.apply(p), b.apply(p)) shouldBeLessThan 1e-6
    }
}

private fun solve(
    mechanism: Mechanism,
    joint: String,
    value: Double,
) = MechanismSolver.solve(mechanism, JointPosition(joint, value))

/** The nut relative to the spindle as its own screw joint says, against the tree (an independent check). */
private fun loopCloses(
    axis: Axis,
    solved: SolvedPosition,
) {
    val nut = axis.nut
    val q = solved.values.getValue("nut")
    val rotation = Rotation.about(nut.axis, q)
    val screw =
        RigidPlacement(nut.at - rotation.apply(nut.at) + nut.axis * (nut.pitchMm!! * q / 360.0), rotation)
    samePlacement(solved.motionOf(nut.to), solved.motionOf(nut.from).then(screw))
}

/** Sign convention and positions of ADR-0218. */
class MechanismSolverTest :
    StringSpec({
        "the example of the ADR: a right-handed spindle turning +360 moves the nut by -5 mm" {
            val axis = Axis()
            val turned = solve(axis.mechanism, "spin", 360.0)
            turned.values.getValue("slide") shouldBe -5.0
            turned.motionOf(axis.carriage).translation shouldBe Vec3(-5.0, 0.0, 0.0)
            turned.motionOf(axis.spindle) shouldBe RigidPlacement.IDENTITY
            solve(axis.mechanism, "slide", 100.0).values.getValue("spin") shouldBe -7200.0
            val left = Axis(pitch = -5.0)
            solve(left.mechanism, "spin", 360.0).values.getValue("slide") shouldBe 5.0
            solve(left.mechanism, "slide", 100.0).values.getValue("spin") shouldBe 7200.0
        }

        "position 0 is exactly the identity, also for -0.0" {
            val axis = Axis()
            for (id in listOf("slide", "spin", "nut")) {
                val solved = solve(axis.mechanism, id, -0.0)
                solved.motionOf(axis.carriage) shouldBe RigidPlacement.IDENTITY
                solved.motionOf(axis.spindle) shouldBe RigidPlacement.IDENTITY
                solved.values.values.toSet() shouldBe setOf(0.0)
                solved.values.values.none { it.toString().startsWith("-") } shouldBe true
            }
        }

        "every reversal of from, to and axis keeps the handedness and closes the loop" {
            val directions = listOf(Vec3.X, Vec3(-1.0, 0.0, 0.0))
            for (bits in 0 until 64) {
                val axis =
                    Axis(
                        prismaticReversed = bits and 1 != 0,
                        prismaticAxis = directions[(bits shr 1) and 1],
                        revoluteReversed = bits and 4 != 0,
                        revoluteAxis = directions[(bits shr 3) and 1],
                        screwReversed = bits and 16 != 0,
                        screwAxis = directions[(bits shr 5) and 1],
                    )
                for ((joint, value) in listOf("slide" to 37.0, "spin" to 1234.0, "nut" to -77.0)) {
                    val solved = solve(axis.mechanism, joint, value)
                    solved.values.getValue(joint) shouldBe value
                    loopCloses(axis, solved)
                }
                // The physical movement depends on the direction of the revolute axis only through the sign of phi.
                val moved = solve(axis.mechanism, "slide", 100.0).motionOf(axis.carriage).translation
                val expected = axis.slide.axis * if (axis.slide.to === axis.carriage) 100.0 else -100.0
                distance(moved, expected) shouldBeLessThan 1e-9
            }
        }

        "skew axes in random directions close the loop" {
            val random = Random(20261227)
            repeat(100) {
                val direction =
                    Vec3(random.nextDouble(-1.0, 1.0), random.nextDouble(-1.0, 1.0), random.nextDouble(0.1, 1.0))
                val at = Vec3(random.nextDouble(-500.0, 500.0), random.nextDouble(-500.0, 500.0), 12.0)
                val pitch = if (random.nextBoolean()) 2.5 else -4.0
                val axis =
                    Axis(
                        prismaticAxis = direction,
                        revoluteAxis = direction * -1.0,
                        screwAxis = direction * 3.0,
                        pitch = pitch,
                        at = at,
                    )
                loopCloses(axis, solve(axis.mechanism, "slide", random.nextDouble(-300.0, 300.0)))
                loopCloses(axis, solve(axis.mechanism, "spin", random.nextDouble(-3000.0, 3000.0)))
            }
        }

        "each of the three joints gives the same position" {
            val axis = Axis()
            val bySlide = solve(axis.mechanism, "slide", 12.0)
            for (id in listOf("spin", "nut")) {
                val other = solve(axis.mechanism, id, bySlide.values.getValue(id))
                for ((joint, value) in other.values) abs(value - bySlide.values.getValue(joint)) shouldBeLessThan 1e-9
                samePlacement(other.motionOf(axis.carriage), bySlide.motionOf(axis.carriage))
                samePlacement(other.motionOf(axis.spindle), bySlide.motionOf(axis.spindle))
            }
        }

        "a revolute joint away from the origin, a backward edge and two axes in series" {
            val asm = PlacementFixtures.pd("ASM")
            val part = PlacementFixtures.pd("P")

            fun link(
                name: String,
                ground: Boolean = false,
            ) = Link(name, listOf(PlacementFixtures.usage(name, asm, part)), ground)
            val g = link("ground", true)
            val x = link("x")
            val y = link("y")
            val arm = link("arm")
            // Backward: from the moving link to ground.
            val jx = Joint("x", JointKind.PRISMATIC, x, g, Vec3.ZERO, Vec3.X, null, null)
            val jy = Joint("y", JointKind.PRISMATIC, x, y, Vec3.ZERO, Vec3.Y, null, null)
            val r = Joint("r", JointKind.REVOLUTE, y, arm, Vec3(10.0, 0.0, 0.0), Vec3.Z, null, null)
            val m = Mechanism(asm, "table", listOf(g, x, y, arm), listOf(jx, jy, r), emptyList())
            solve(m, "x", 7.0).motionOf(x).translation shouldBe Vec3(-7.0, 0.0, 0.0)
            solve(m, "x", 7.0).motionOf(arm).translation shouldBe Vec3(-7.0, 0.0, 0.0)
            solve(m, "y", 3.0).motionOf(arm).translation shouldBe Vec3(0.0, 3.0, 0.0)
            solve(m, "y", 3.0).motionOf(x) shouldBe RigidPlacement.IDENTITY
            val turned = solve(m, "r", 90.0).motionOf(arm)
            distance(turned.apply(Vec3(20.0, 0.0, 0.0)), Vec3(10.0, 10.0, 0.0)) shouldBeLessThan 1e-9
        }

        "a screw without a coupling is an ordinary tree joint" {
            val asm = PlacementFixtures.pd("ASM")
            val part = PlacementFixtures.pd("P")
            val g = Link("ground", listOf(PlacementFixtures.usage("g", asm, part)), true)
            val a = Link("a", listOf(PlacementFixtures.usage("a", asm, part)), false)
            val s = Joint("s", JointKind.SCREW, g, a, Vec3.ZERO, Vec3.Z, 4.0, null)
            val m = Mechanism(asm, "m", listOf(g, a), listOf(s), emptyList())
            val motion = solve(m, "s", 90.0).motionOf(a)
            motion.translation shouldBe Vec3(0.0, 0.0, 1.0)
            motion.rotation shouldBe Rotation.about(Vec3.Z, 90.0)
        }

        "K-009 and K-010, directly and over the coupled range" {
            val axis = Axis(slideRange = 0.0..250.0, spindleRange = -18000.0..0.0)
            shouldThrow<KinematicsException> { solve(axis.mechanism, "nope", 1.0) }.code shouldBe "KSTEP-K-009"
            for (value in listOf(250.1, -0.1, Double.NaN, Double.POSITIVE_INFINITY)) {
                shouldThrow<KinematicsException> { solve(axis.mechanism, "slide", value) }.code shouldBe "KSTEP-K-010"
            }
            val e = shouldThrow<KinematicsException> { solve(axis.mechanism, "spin", 360.0) }
            e.code shouldBe "KSTEP-K-010"
            e.message!!.contains("'slide'") shouldBe true
            e.message!!.contains("spin = 360.0") shouldBe true
            shouldThrow<KinematicsException> { solve(axis.mechanism, "nut", 1e8) }.code shouldBe "KSTEP-K-010"
            // Beyond the implicit limit without a range.
            shouldThrow<KinematicsException> { solve(Axis().mechanism, "slide", 1e7) }.code shouldBe "KSTEP-K-010"
        }

        "a converted value at the bound is accepted despite rounding" {
            val axis = Axis(pitch = 3.0, slideRange = 0.0..0.1)
            // -12.000000000000002 degrees convert to a slide just above 0.1.
            val solved = solve(axis.mechanism, "spin", Math.nextAfter(-12.0, -13.0))
            solved.values.getValue("slide") shouldBeLessThan 0.1 + 1e-9
        }
    })
