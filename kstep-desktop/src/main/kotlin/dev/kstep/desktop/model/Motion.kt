package dev.kstep.desktop.model

// The precomputed motion of a preview (ADR-0225), as read from the render worker.

/** The freedoms that can be moved and the ones that cannot. */
class MotionModel(
    val freedoms: List<MotionFreedom>,
    val notDrivable: List<MotionNotDrivable>,
)

/** One freedom; [partGroup] gives per part its group of equally moving parts, `-1` for a part that does not move. */
class MotionFreedom(
    val joint: String,
    val unit: String,
    val joints: List<MotionJoint>,
    val held: List<String>,
    val limited: List<String>,
    val groups: Int,
    val partGroup: IntArray,
    val stops: List<MotionStop>,
) {
    /** The index of the start position (value 0); the parser guarantees exactly one. */
    val startIndex: Int = stops.indexOfFirst { it.v == 0.0 }.coerceAtLeast(0)
    val from: Double = stops.first().v
    val to: Double = stops.last().v

    /** The index of the stop closest to [value]. */
    fun nearestStop(value: Double): Int {
        var best = 0
        for (i in 1 until stops.size) {
            if (kotlin.math.abs(stops[i].v - value) < kotlin.math.abs(stops[best].v - value)) best = i
        }
        return best
    }
}

/** A joint that moves with a freedom: its value is [perUnit] times the value of the freedom. */
class MotionJoint(
    val id: String,
    val unit: String,
    val perUnit: Double,
)

/** One position; [matrices] hold 12 values per group, row-major 3x4, from the start position to this one. */
class MotionStop(
    val v: Double,
    val matrices: List<DoubleArray>,
)

/** A freedom that cannot be moved, with the fixed word of the worker. */
class MotionNotDrivable(
    val joint: String,
    val reason: String,
)
