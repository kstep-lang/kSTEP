package dev.kstep.script

import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.kinematics.JointPosition
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.MechanismPlacements
import dev.kstep.shape.kinematics.MechanismSolver
import dev.kstep.shape.kinematics.SolvedPosition

/**
 * A [model] whose placements are moved to [position] (ADR-0218). It shares the shapes of the original model: the caller
 * closes them once, through either of the two.
 */
class PositionedModel(
    val model: KStepModel,
    val position: SolvedPosition,
)

/**
 * This model in the position [position]; every other independent joint is at 0. Experimental until 1.0.
 *
 * @throws KinematicsException for an unknown joint, a value out of range and a position that moves nothing.
 */
fun KStepModel.at(position: JointPosition): PositionedModel {
    val mechanism =
        mechanisms.firstOrNull { m -> m.joints.any { it.id == position.jointId } }
            ?: throw KinematicsException(
                KStepKinematicsCodes.UNKNOWN_JOINT,
                if (mechanisms.isEmpty()) {
                    "the model declares no mechanism"
                } else {
                    "no mechanism has the joint '${position.jointId.take(MAX_SHOWN_ID)}'"
                },
            )
    // ADR-0218 D14: once a value of a values file was delivered, no converted joint value is shown.
    val solved: SolvedPosition
    val moved: List<UsagePlacement>
    try {
        solved = MechanismSolver.solve(mechanism, position, withholdOthers = display.withholds)
        moved = MechanismPlacements.at(solved, roots, shapes.map { it.productDefinition }, placements)
    } catch (e: KinematicsException) {
        // The detail of a refused placement quotes computed coordinates.
        if (display.withholds && e.message.orEmpty().startsWith(PLACEMENT_REFUSED)) {
            throw KinematicsException(e.code, PLACEMENT_REFUSED)
        }
        throw e
    }
    // Parallel to the placements: appended entries have no script line.
    val lines =
        if (placementSourceLines.isEmpty()) {
            placementSourceLines
        } else {
            placementSourceLines + List<Int?>(moved.size - placementSourceLines.size) { null }
        }
    return PositionedModel(copy(placements = moved, placementSourceLines = lines), solved)
}

private const val MAX_SHOWN_ID = 64
private const val PLACEMENT_REFUSED = "the position leads to a placement outside the limits"
