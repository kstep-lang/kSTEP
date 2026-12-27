package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.Vec3

/** A linear axis without geometry: bed (ground), spindle and carriage of one assembly. */
internal class Axis(
    prismaticReversed: Boolean = false,
    prismaticAxis: Vec3 = Vec3.X,
    revoluteReversed: Boolean = false,
    revoluteAxis: Vec3 = Vec3.X,
    screwReversed: Boolean = false,
    screwAxis: Vec3 = Vec3.X,
    pitch: Double = 5.0,
    val at: Vec3 = Vec3(10.0, 40.0, 40.0),
    slideRange: ClosedFloatingPointRange<Double>? = null,
    spindleRange: ClosedFloatingPointRange<Double>? = null,
    drives: (Joint, Joint, Joint) -> List<Joint> = { _, turn, _ -> listOf(turn) },
) {
    val assembly: ProductDefinition = PlacementFixtures.pd("ASM")
    val bed: ProductDefinition = PlacementFixtures.pd("BED")
    val rod: ProductDefinition = PlacementFixtures.pd("ROD")
    val car: ProductDefinition = PlacementFixtures.pd("CAR")
    val bedUsage: NextAssemblyUsageOccurrence = PlacementFixtures.usage("U-BED", assembly, bed)
    val rodUsage: NextAssemblyUsageOccurrence = PlacementFixtures.usage("U-ROD", assembly, rod)
    val carUsage: NextAssemblyUsageOccurrence = PlacementFixtures.usage("U-CAR", assembly, car)
    val ground = Link("ground", listOf(bedUsage), true)
    val spindle = Link("spindle", listOf(rodUsage), false)
    val carriage = Link("carriage", listOf(carUsage), false)

    private fun joint(
        id: String,
        kind: JointKind,
        from: Link,
        to: Link,
        reversed: Boolean,
        axis: Vec3,
        pitch: Double?,
        range: ClosedFloatingPointRange<Double>?,
    ) = Joint(id, kind, if (reversed) to else from, if (reversed) from else to, at, axis, pitch, range)

    val slide =
        joint("slide", JointKind.PRISMATIC, ground, carriage, prismaticReversed, prismaticAxis, null, slideRange)
    val turn =
        joint("spin", JointKind.REVOLUTE, ground, spindle, revoluteReversed, revoluteAxis, null, spindleRange)
    val nut = joint("nut", JointKind.SCREW, spindle, carriage, screwReversed, screwAxis, pitch, null)
    val mechanism =
        Mechanism(
            assembly,
            "X axis",
            listOf(ground, spindle, carriage),
            listOf(slide, turn, nut),
            drives(slide, turn, nut),
        )
    val roots: List<Any> = listOf(bedUsage, rodUsage, carUsage)
}
