package dev.kstep.sketch

import dev.kstep.geometry.ProfilePoint

/** How an interactive drag ([SolvedSketch.drag], ADR-0115) ended. */
enum class DragStatus {
    /** The point sits at the target: it had two free directions and both coordinates were pinned. */
    REACHED,

    /** The point could only slide: one coordinate follows the target, the other follows the constraints. */
    CONSTRAINED,

    /** The target was not reachable; the point stopped at a feasible position on the path towards it. */
    LIMITED,

    /** The point has no freedom, or not even a first step was feasible; nothing moved. */
    BLOCKED,
}

/**
 * Result of [SolvedSketch.drag].
 *
 * @property solved the new solution; for [DragStatus.BLOCKED] the SAME instance the drag was called on.
 * @property requested the target as given.
 * @property achieved where the dragged point ended up.
 * @property shortfall distance between [requested] and [achieved].
 * @property reason a human sentence naming the point, `null` for [DragStatus.REACHED].
 */
class DragResult internal constructor(
    val solved: SolvedSketch,
    val status: DragStatus,
    val requested: ProfilePoint,
    val achieved: ProfilePoint,
    val shortfall: Double,
    val reason: String?,
)
