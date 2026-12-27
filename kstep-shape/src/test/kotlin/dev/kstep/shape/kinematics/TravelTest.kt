package dev.kstep.shape.kinematics

import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Vec3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.PI

private fun ids(joints: List<Joint>) = joints.map { it.id }

/** Two independent axes without geometry. */
private fun twoAxes(
    slideRange: ClosedFloatingPointRange<Double>? = 0.0..10.0,
    liftRange: ClosedFloatingPointRange<Double>? = 0.0..20.0,
): Mechanism {
    val asm = PlacementFixtures.pd("ASM")
    val links =
        listOf("bed", "car", "arm").map {
            Link(it, listOf(PlacementFixtures.usage("U-$it", asm, PlacementFixtures.pd(it))), it == "bed")
        }
    val slide = Joint("slide", JointKind.PRISMATIC, links[0], links[1], Vec3.ZERO, Vec3.X, null, slideRange)
    val lift = Joint("lift", JointKind.PRISMATIC, links[1], links[2], Vec3.ZERO, Vec3.Z, null, liftRange)
    return Mechanism(asm, "xz", links, listOf(slide, lift), emptyList())
}

/** The travel of one freedom (ADR-0219). */
class TravelTest :
    StringSpec({
        "a coupling is one freedom; the parameter is the slide" {
            val axis = Axis(slideRange = 0.0..250.0, spindleRange = -18000.0..0.0)
            val travel = Travel.of(listOf(axis.mechanism), null)
            travel.joint.id shouldBe "slide"
            travel.from shouldBe 0.0
            travel.to shouldBe 250.0
            travel.joints.map { it.joint.id to it.to } shouldBe
                listOf("slide" to 250.0, "spin" to -18000.0, "nut" to 18000.0)
            travel.limitedJoints shouldBe emptyList()
            travel.heldJoints shouldBe emptyList()
        }

        "the ranges are intersected, forwards and backwards" {
            val axis = Axis(slideRange = 0.0..230.0, spindleRange = -18000.0..0.0)
            val travel = Travel.of(listOf(axis.mechanism), "slide")
            travel.to shouldBe 230.0
            ids(travel.limitedJoints) shouldBe listOf("spin")

            val byTurn = Travel.of(listOf(axis.mechanism), "spin")
            byTurn.from shouldBe -16560.0
            byTurn.to shouldBe 0.0
            byTurn.joints.first { it.joint.id == "slide" }.from shouldBe (230.0 plusOrMinus 1e-9)
            ids(byTurn.limitedJoints) shouldBe listOf("spin")

            val tight = Axis(slideRange = 0.0..250.0, spindleRange = -720.0..0.0)
            Travel.of(listOf(tight.mechanism), null).to shouldBe 10.0
            ids(Travel.of(listOf(tight.mechanism), null).limitedJoints) shouldBe listOf("slide")
        }

        "without mechanism, with several freedoms, without range and without travel there is no travel" {
            shouldThrow<TravelException> { Travel.of(emptyList(), null) }.code shouldBe "KSTEP-T-001"
            val several = shouldThrow<TravelException> { Travel.of(listOf(twoAxes()), null) }
            several.code shouldBe "KSTEP-T-002"
            several.message!!.endsWith("slide, lift") shouldBe true
            shouldThrow<TravelException> { Travel.of(listOf(Axis().mechanism), null) }.code shouldBe "KSTEP-T-003"
            shouldThrow<TravelException> {
                Travel.of(listOf(Axis(slideRange = 0.0..0.0).mechanism), null)
            }.code shouldBe "KSTEP-T-004"
            shouldThrow<KinematicsException> { Travel.of(listOf(twoAxes()), "nope") }.code shouldBe "KSTEP-K-009"
        }

        "with a chosen joint the other freedoms are held" {
            val travel = Travel.of(listOf(twoAxes()), "lift")
            travel.to shouldBe 20.0
            ids(travel.heldJoints) shouldBe listOf("slide")
        }

        "the relative motion holds the joints on exactly one of the two paths" {
            val axis = Axis(slideRange = 0.0..250.0)
            val travel = Travel.of(listOf(axis.mechanism), null)
            travel.relative(axis.ground, axis.ground).isRest shouldBe true
            travel.relative(null, axis.ground).isRest shouldBe true

            val slide = travel.relative(axis.ground, axis.carriage)
            slide.mmPerUnit shouldBe 1.0
            slide.radPerUnit shouldBe 0.0

            val turn = travel.relative(null, axis.spindle)
            turn.mmPerUnit shouldBe 0.0
            turn.radPerUnit shouldBe (72.0 * PI / 180.0 plusOrMinus 1e-12)

            val both = travel.relative(axis.spindle, axis.carriage)
            both.mmPerUnit shouldBe 1.0
            both.radPerUnit shouldBe (72.0 * PI / 180.0 plusOrMinus 1e-12)
            both.axisPoint shouldBe axis.at
        }

        "a screw without coupling turns and advances" {
            val asm = PlacementFixtures.pd("ASM")
            val bed = Link("bed", listOf(PlacementFixtures.usage("U-B", asm, PlacementFixtures.pd("B"))), true)
            val pin = Link("pin", listOf(PlacementFixtures.usage("U-P", asm, PlacementFixtures.pd("P"))), false)
            val screw = Joint("s", JointKind.SCREW, bed, pin, Vec3.ZERO, Vec3.Z, 2.0, 0.0..360.0)
            val travel = Travel.of(listOf(Mechanism(asm, "m", listOf(bed, pin), listOf(screw), emptyList())), null)
            val motion = travel.relative(bed, pin)
            motion.mmPerUnit shouldBe 2.0 / 360.0
            motion.radPerUnit shouldBe (PI / 180.0 plusOrMinus 1e-15)
            travel
                .at(360.0)
                .motionOf(pin)
                .translation.z shouldBe (2.0 plusOrMinus 1e-12)
            travel.at(0.0).motionOf(pin) shouldBe RigidPlacement.IDENTITY
        }
    })
