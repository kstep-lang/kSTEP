package dev.kstep.shape.kinematics

import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.Vec3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun ranged(
    pitch: Double = 5.0,
    drives: (Joint, Joint, Joint) -> List<Joint> = { _, turn, _ -> listOf(turn) },
) = Axis(pitch = pitch, slideRange = 0.0..200.0, drives = drives)

/** A mechanism with one joint of [kind] and no coupling. */
private fun single(
    kind: JointKind,
    driven: Boolean,
): Mechanism {
    val assembly = PlacementFixtures.pd("ASM")
    val ground =
        Link("ground", listOf(PlacementFixtures.usage("U-BED", assembly, PlacementFixtures.pd("BED"))), true)
    val other =
        Link("other", listOf(PlacementFixtures.usage("U-CAR", assembly, PlacementFixtures.pd("CAR"))), false)
    val pitch = if (kind == JointKind.SCREW) 5.0 else null
    val joint = Joint("free", kind, ground, other, Vec3.ZERO, Vec3.X, pitch, 0.0..10.0)
    return Mechanism(assembly, "one", listOf(ground, other), listOf(joint), listOfNotNull(joint.takeIf { driven }))
}

/** The driven screw axes of mechanisms (ADR-0220), without geometry. */
class ScrewDrivesTest :
    StringSpec({
        fun refused(
            code: String,
            mechanisms: () -> List<Mechanism>,
        ): String {
            val problem = shouldThrow<ScrewDriveException> { ScrewDrives.of(mechanisms()) }
            problem.code shouldBe code
            return problem.message.orEmpty()
        }

        "a driven screw coupling is one axis, whatever the sign of the pitch" {
            for (pitch in listOf(5.0, -5.0)) {
                val axis =
                    ScrewDrives
                        .of(
                            listOf(
                                Axis(
                                    pitch = pitch,
                                    slideRange = -10.0..200.0,
                                ).mechanism,
                            ),
                        ).single()
                axis.slide.id shouldBe "slide"
                axis.spindle.id shouldBe "spin"
                axis.leadMm shouldBe 5.0
                axis.minMm shouldBe -10.0
                axis.maxMm shouldBe 200.0
            }
        }

        "reversed joints keep the lead and give the range of the slide" {
            for (flags in 0..7) {
                val mechanism =
                    Axis(
                        prismaticReversed = flags and 1 != 0,
                        revoluteReversed = flags and 2 != 0,
                        screwReversed = flags and 4 != 0,
                        slideRange = 0.0..200.0,
                    ).mechanism
                val axis = ScrewDrives.of(listOf(mechanism)).single()
                axis.leadMm shouldBe 5.0
                axis.minMm shouldBe (0.0 plusOrMinus 1e-9)
                axis.maxMm shouldBe (200.0 plusOrMinus 1e-9)
            }
        }

        "the range is the intersection of all declared ranges" {
            val mechanism = Axis(slideRange = -50.0..200.0, spindleRange = -720.0..0.0).mechanism
            val axis = ScrewDrives.of(listOf(mechanism)).single()
            axis.minMm shouldBe (0.0 plusOrMinus 1e-9)
            axis.maxMm shouldBe (10.0 plusOrMinus 1e-9)
        }

        "several mechanisms give their axes in the order of declaration" {
            val first = Axis(slideRange = 0.0..100.0).mechanism
            val second = renamed("cross")
            ScrewDrives.of(listOf(first, second)).map { it.slide.id } shouldBe listOf("slide", "cross")
            ScrewDrives.of(listOf(second, first)).map { it.slide.id } shouldBe listOf("cross", "slide")
            // The range is taken from the mechanism of the axis, not from the first one with that joint id.
            ScrewDrives.of(listOf(first, second)).map { it.maxMm } shouldBe listOf(100.0, 30.0)
        }

        "two axes with the same slide id are refused" {
            refused(KStepMachineCodes.NOT_MAPPABLE) {
                listOf(ranged().mechanism, ranged().mechanism)
            } shouldContain "'slide'"
        }

        "no mechanism or no joint" {
            shouldThrow<TravelException> { ScrewDrives.of(emptyList()) }.code shouldBe KStepTravelCodes.NO_MECHANISM
        }

        "a free sliding, turning or screwing joint is refused, driven or not" {
            for (kind in JointKind.entries) {
                for (driven in listOf(false, true)) {
                    refused(KStepMachineCodes.NOT_MAPPABLE) { listOf(single(kind, driven)) } shouldContain "'free'"
                }
            }
        }

        "one good axis does not hide a free joint" {
            refused(KStepMachineCodes.NOT_MAPPABLE) {
                listOf(ranged().mechanism, single(JointKind.PRISMATIC, false))
            }
        }

        "without drive on the revolute joint the coupling is refused" {
            refused(KStepMachineCodes.NOT_MAPPABLE) {
                listOf(ranged(drives = { _, _, _ -> emptyList() }).mechanism)
            } shouldContain "drive(<spin>)"
            refused(KStepMachineCodes.NOT_MAPPABLE) {
                listOf(ranged(drives = { slide, _, _ -> listOf(slide) }).mechanism)
            }
            refused(KStepMachineCodes.NOT_MAPPABLE) {
                listOf(ranged(drives = { _, _, nut -> listOf(nut) }).mechanism)
            }
        }

        "without a range or without travel there is no axis" {
            shouldThrow<TravelException> { ScrewDrives.of(listOf(Axis().mechanism)) }.code shouldBe
                KStepTravelCodes.NO_RANGE
            shouldThrow<TravelException> {
                ScrewDrives.of(listOf(Axis(slideRange = 0.0..10.0, spindleRange = 0.0..720.0).mechanism))
            }.code shouldBe KStepTravelCodes.NO_TRAVEL
        }
    })

/** A second linear axis whose sliding joint has [id] and a travel of 30 mm. */
private fun renamed(id: String): Mechanism {
    val axis = Axis()
    val slide =
        Joint(id, JointKind.PRISMATIC, axis.ground, axis.carriage, axis.at, Vec3.X, null, 0.0..30.0)
    return Mechanism(
        axis.assembly,
        "second",
        listOf(axis.ground, axis.spindle, axis.carriage),
        listOf(slide, axis.turn, axis.nut),
        listOf(axis.turn),
    )
}
