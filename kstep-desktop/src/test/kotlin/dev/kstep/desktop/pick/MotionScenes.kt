package dev.kstep.desktop.pick

import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.MotionJoint
import dev.kstep.desktop.model.MotionModel
import dev.kstep.desktop.model.MotionNotDrivable
import dev.kstep.desktop.model.MotionStop

/** Synthetic motion data: a linear axis with a spindle, matching two-part scenes (part 0 fixed, part 1 moved). */
object MotionScenes {
    fun shift(x: Double) = doubleArrayOf(1.0, 0.0, 0.0, x, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)

    fun linearAxis(
        values: List<Double> = listOf(0.0, 50.0, 100.0, 150.0, 200.0, 250.0),
        joint: String = "slide",
        partGroup: IntArray = intArrayOf(-1, 0),
        unit: String = "mm",
    ) = MotionFreedom(
        joint = joint,
        unit = unit,
        joints = listOf(MotionJoint(joint, unit, 1.0), MotionJoint("spindle", "deg", -72.0)),
        held = emptyList(),
        limited = emptyList(),
        groups = 1,
        partGroup = partGroup,
        stops = values.map { MotionStop(it, listOf(shift(it))) },
    )

    fun model(vararg freedoms: MotionFreedom = arrayOf(linearAxis())) = MotionModel(freedoms.toList(), emptyList())

    fun withRefused() = MotionModel(listOf(linearAxis()), listOf(MotionNotDrivable("x", "no_range")))
}
