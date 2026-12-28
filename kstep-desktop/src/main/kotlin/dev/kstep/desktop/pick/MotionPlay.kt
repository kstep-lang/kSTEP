package dev.kstep.desktop.pick

import dev.kstep.desktop.model.MotionFreedom

// The pure part of playing a motion back and forth (ADR-0227): no Compose, no clock.

/** The fixed times of playing. */
object MotionPlay {
    /** One way over the whole range. */
    const val TRAVEL_NANOS = 5_000_000_000L

    /** The rest at each end. */
    const val DWELL_NANOS = 400_000_000L

    /** The longest time one frame moves; a stalled window does not jump. */
    const val MAX_STEP_NANOS = 100_000_000L
}

/** Where playing is: [x] in the unit of the freedom, [dwellNanos] still to rest, [lastNanos] the last frame. */
data class MotionPlayPhase(
    val x: Double,
    val forward: Boolean,
    val dwellNanos: Long = 0,
    val lastNanos: Long? = null,
)

/** Starts at [value] without resting; at an end of the range the direction leads away from it. */
fun playStart(
    freedom: MotionFreedom,
    value: Double?,
    forward: Boolean,
): MotionPlayPhase {
    val x = (value ?: 0.0).coerceIn(freedom.from, freedom.to)
    val direction =
        when {
            x >= freedom.to -> false
            x <= freedom.from -> true
            else -> forward
        }
    return MotionPlayPhase(x, direction)
}

/** The phase at the frame time [nowNanos]; the first frame only sets the time base. */
fun playStep(
    freedom: MotionFreedom,
    phase: MotionPlayPhase,
    nowNanos: Long,
): MotionPlayPhase {
    val dt = phase.lastNanos?.let { (nowNanos - it).coerceIn(0L, MotionPlay.MAX_STEP_NANOS) } ?: 0L
    val span = freedom.to - freedom.from
    if (span <= 0.0) return phase.copy(lastNanos = nowNanos)
    val rested = minOf(phase.dwellNanos, dt)
    var dwell = phase.dwellNanos - rested
    val rest = dt - rested
    var x = phase.x
    var forward = phase.forward
    if (rest > 0L) {
        x += (if (forward) span else -span) * rest / MotionPlay.TRAVEL_NANOS
        val over = if (forward) x - freedom.to else freedom.from - x
        if (over >= 0.0) {
            x = if (forward) freedom.to else freedom.from
            forward = !forward
            // the time beyond the end counts as rest, so the position does not depend on the frame rate
            val overNanos = (over / span * MotionPlay.TRAVEL_NANOS).toLong()
            dwell = (MotionPlay.DWELL_NANOS - overNanos).coerceAtLeast(0L)
        }
    }
    return MotionPlayPhase(x, forward, dwell, nowNanos)
}

/** The value to select at [x]: the nearest stop, `null` for the start position. */
fun playValue(
    freedom: MotionFreedom,
    x: Double,
): Double? = freedom.stops[freedom.nearestStop(x)].v.takeIf { it != 0.0 }
